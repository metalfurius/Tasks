package es.codeoverdose.taskify.emulator

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Source
import es.codeoverdose.taskify.client.CapacityKind
import es.codeoverdose.taskify.client.ConfirmedCapacityExceeded
import es.codeoverdose.taskify.client.CreateCapacityReached
import es.codeoverdose.taskify.client.MAX_HISTORY_ITEMS
import es.codeoverdose.taskify.client.SessionGate
import es.codeoverdose.taskify.demo.MAX_DEMO_TASKS
import es.codeoverdose.taskify.demo.TaskInstant
import es.codeoverdose.taskify.firebase.confirmed
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Exercise the real bounded SDK adapter with a separate synthetic emulator identity.
 * C has no UI entry and never shares A/B's Web/Android journey records. */
class FirebaseCapacityTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private suspend fun owned(db: FirebaseFirestore, path: String, uid: String) =
        db.collection(path).whereEqualTo("userId", uid).get(Source.SERVER).confirmed().also {
            assertFalse(it.metadata.isFromCache)
            assertFalse(it.metadata.hasPendingWrites())
        }.documents

    private fun taskFields(uid: String, i: Int): Map<String, Any?> = mapOf(
        "userId" to uid, "text" to "Capacity synthetic task $i", "completed" to false,
        "order" to i.toDouble(), "timestamp" to Timestamp.now(), "dueDate" to null, "priority" to "none",
    )

    private fun historyFields(uid: String, i: Int, time: Timestamp): Map<String, Any> = mapOf(
        "userId" to uid, "taskText" to "Capacity synthetic history $i", "action" to "Task created", "timestamp" to time,
    )

    private suspend fun assertOverflow(kind: CapacityKind, lowerBound: Int, operation: suspend () -> Unit) {
        val overflow = try {
            operation()
            throw AssertionError("A partial capacity projection was accepted")
        } catch (expected: ConfirmedCapacityExceeded) { expected }
        assertEquals(kind, overflow.kind)
        assertEquals(lowerBound, overflow.atLeast)
    }

    @Test fun confirmedOwnerTaskAndHistoryBoundaries(): Unit = runBlocking {
        val clients = EmulatorBackend.get(context)
        clients.session.current()?.let(clients.session::signOut)
        val identity = clients.session.login("C")
        assertEquals("C", identity.loginKey)
        val uid = identity.uid
        val gate = SessionGate()
        val ticket = checkNotNull(gate.change(identity))
        val db = clients.db
        val repo = clients.client(gate).tasks
        val taskIds = (1 until MAX_DEMO_TASKS).map { "capacity-c-task-$it" }.toMutableSet()
        val excessId = "capacity-c-excess"
        taskIds.add(excessId)
        var failure: Throwable? = null
        try {
            assertTrue(owned(db, "tasks", uid).isEmpty())
            assertTrue(owned(db, "history", uid).isEmpty())
            // Owner-authenticated SDK fixture seed, not an admin/rule bypass.
            db.batch().apply {
                for (i in 1 until MAX_DEMO_TASKS) {
                    set(db.collection("tasks").document("capacity-c-task-$i"), taskFields(uid, i))
                }
            }.commit().confirmed()
            assertEquals(199, repo.list(ticket).size)
            val created = repo.create(ticket, "Actual SDK capacity creation", null)
            taskIds.add(created)
            val full = repo.list(ticket)
            assertEquals(200, full.size)
            assertEquals(taskIds.minus(excessId), full.map { it.id }.toSet())
            assertTrue(repo.recover(ticket))
            assertFalse(repo.hasRecovery(ticket))
            val priorTaskData = owned(db, "tasks", uid).associate { it.id to it.data }
            val priorHistoryData = owned(db, "history", uid).associate { it.id to it.data }
            assertEquals(1, priorHistoryData.size)
            assertEquals("Task created", priorHistoryData.values.single()?.get("action"))

            val rejected = try {
                repo.create(ticket, "Must never be committed", null)
                throw AssertionError("Create should fail before SDK write at 200")
            } catch (expected: CreateCapacityReached) { expected }
            assertEquals(full, rejected.confirmedTasks)
            assertFalse(repo.hasRecovery(ticket))
            assertEquals(priorTaskData, owned(db, "tasks", uid).associate { it.id to it.data })
            assertEquals(priorHistoryData, owned(db, "history", uid).associate { it.id to it.data })

            // Exact full, still complete: existing record operations remain supported.
            repo.edit(ticket, created, "Edited at full capacity", null, changeDue = false)
            assertEquals("Edited at full capacity", repo.list(ticket).single { it.id == created }.text)
            assertTrue(repo.recover(ticket))
            repo.setCompleted(ticket, created, true)
            assertTrue(repo.list(ticket).single { it.id == created }.completed)
            assertTrue(repo.recover(ticket))

            // A second owned SDK writer exceeds the projection; both explicit
            // reads and confirmed listener notifications reject, never truncate.
            val excess = db.collection("tasks").document(excessId)
            val overflow = CompletableDeferred<Triple<Int?, Exception?, Boolean>>()
            val watch = repo.watch(ticket) { rows, error, uncertain ->
                if (error is ConfirmedCapacityExceeded) overflow.complete(Triple(rows?.size, error, uncertain))
            }
            try {
                excess.set(taskFields(uid, 201)).confirmed()
                assertEquals(201, owned(db, "tasks", uid).size)
                assertOverflow(CapacityKind.TASKS, 201) { repo.list(ticket) }
                assertOverflow(CapacityKind.TASKS, 201) { repo.create(ticket, "Overfull must not create", null) }
                val observed = withTimeout(20_000) { overflow.await() }
                assertNull(observed.first)
                assertFalse(observed.third)
                val typed = observed.second as ConfirmedCapacityExceeded
                assertEquals(CapacityKind.TASKS, typed.kind)
                assertEquals(201, typed.atLeast)
                assertFalse(repo.hasRecovery(ticket))
                assertEquals(201, owned(db, "tasks", uid).size)
                assertEquals(3, owned(db, "history", uid).size)
                excess.delete().confirmed()
            } finally { watch.close() }

            assertEquals(200, repo.list(ticket).size)
            repo.delete(ticket, created)
            val reduced = repo.list(ticket)
            assertEquals(199, reduced.size)
            assertFalse(reduced.any { it.id == created })
            assertTrue(repo.recover(ticket))
            assertFalse(repo.hasRecovery(ticket))

            // Fixed cutoff well before these real operations. Seed one item
            // just outside cutoff and one exactly at cutoff, not deleted by policy.
            val cutoff = TaskInstant(1_600_000_000, 0)
            val cutoffStamp = Timestamp(cutoff.seconds, cutoff.nanoseconds)
            assertEquals(4, repo.listHistory(ticket, cutoff).size)
            val historySeedCount = MAX_HISTORY_ITEMS - 4
            db.batch().apply {
                set(db.collection("history").document("capacity-c-history-old"),
                    historyFields(uid, 0, Timestamp(cutoff.seconds - 1, 999_999_000)))
                for (i in 1..historySeedCount) {
                    set(db.collection("history").document("capacity-c-history-$i"),
                        historyFields(uid, i, cutoffStamp))
                }
            }.commit().confirmed()
            val history = repo.listHistory(ticket, cutoff)
            assertEquals(500, history.size)
            assertTrue(history.any { it.id == "capacity-c-history-1" && it.timestamp == cutoff })
            assertFalse(history.any { it.id == "capacity-c-history-old" })
            assertEquals(501, owned(db, "history", uid).size)

            val historyOverflow = CompletableDeferred<Triple<Int?, Exception?, Boolean>>()
            val historyWatch = repo.watchHistory(ticket, cutoff) { rows, error, uncertain ->
                if (error is ConfirmedCapacityExceeded) historyOverflow.complete(Triple(rows?.size, error, uncertain))
            }
            try {
                db.collection("history").document("capacity-c-history-overflow")
                    .set(historyFields(uid, 501, cutoffStamp)).confirmed()
                assertEquals(502, owned(db, "history", uid).size)
                assertOverflow(CapacityKind.HISTORY, 501) { repo.listHistory(ticket, cutoff) }
                val observed = withTimeout(20_000) { historyOverflow.await() }
                assertNull(observed.first)
                assertFalse(observed.third)
                val typed = observed.second as ConfirmedCapacityExceeded
                assertEquals(CapacityKind.HISTORY, typed.kind)
                assertEquals(501, typed.atLeast)
                // Capacity is a read projection outcome; histories are not purged.
                assertEquals(502, owned(db, "history", uid).size)
                assertEquals(199, repo.list(ticket).size)
            } finally { historyWatch.close() }
        } catch (error: Throwable) {
            failure = error
            throw error
        } finally {
            try {
                // Cleanup only exact C task IDs seeded or created by this test.
                // Owner-C append-only history stays local until emulator teardown.
                val remaining = owned(db, "tasks", uid)
                assertTrue(remaining.all { it.id in taskIds })
                if (remaining.isNotEmpty()) db.batch().apply {
                    remaining.forEach { delete(it.reference) }
                }.commit().confirmed()
                assertTrue(owned(db, "tasks", uid).isEmpty())
            } catch (cleanup: Throwable) {
                val original = failure
                if (original != null) original.addSuppressed(cleanup) else throw cleanup
            } finally {
                clients.session.signOut(identity)
            }
        }
        val evidence = JSONObject()
            .put("actualSdk", true).put("isolatedSyntheticOwner", true)
            .put("tasksBeforeCreate", 199).put("tasksFull", 200)
            .put("fullCreateNoWrite", true).put("existingMutationsAtFull", true)
            .put("taskOverflowAtLeast", 201).put("taskWatchNoPartial", true)
            .put("historyFull", 500).put("historyOverflowAtLeast", 501)
            .put("historyWatchNoPartial", true).put("historyCutoffInclusive", true)
            .put("taskFixturesCleaned", true).put("productionData", false)
        File(File(context.getExternalFilesDir(null), "evidence").apply { mkdirs() },
            "firebase-capacity-contract.json").writeText(evidence.toString())
    }
}
