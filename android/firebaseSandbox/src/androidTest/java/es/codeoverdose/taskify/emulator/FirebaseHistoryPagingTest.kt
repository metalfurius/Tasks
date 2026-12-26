package es.codeoverdose.taskify.emulator

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.firebase.Timestamp
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.Source
import es.codeoverdose.taskify.client.*
import es.codeoverdose.taskify.demo.TaskInstant
import es.codeoverdose.taskify.firebase.ConfirmationDeadlineException
import es.codeoverdose.taskify.firebase.confirmed
import java.io.File
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

/** Real SDK paging against the isolated D-owner emulator dataset, never a production account.
 * Local rules keep history append-only; D's synthetic data survives only until emulator teardown. */
class FirebaseHistoryPagingTest {
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val cutoff = TaskInstant(1_600_000_000L, 123_456_000)
    private val window = HistoryWindow(cutoff, "history-paging-d")
    private fun timestamp(i: Int) = Timestamp(cutoff.seconds + (i / 5), cutoff.nanoseconds)
    private fun seedId(i: Int) = "paging-d-" + i.toString().padStart(4, '0')
    private fun fields(uid: String, i: Int, timestamp: Timestamp): Map<String, Any> = mapOf(
        "userId" to uid, "taskText" to "Synthetic paging record $i", "action" to "Task created",
        "timestamp" to timestamp,
    )
    private suspend fun raw(db: FirebaseFirestore, uid: String) =
        db.collection("history").whereEqualTo("userId", uid)
            .whereGreaterThanOrEqualTo("timestamp", Timestamp(cutoff.seconds, cutoff.nanoseconds))
            .orderBy("timestamp", Query.Direction.DESCENDING).get(Source.SERVER).confirmed().also {
                assertFalse(it.metadata.isFromCache)
                assertFalse(it.metadata.hasPendingWrites())
            }.documents

    private suspend fun traverse(repo: ClientTaskRepository, ticket: SessionTicket, expectedCount: Int, limit: Int = HISTORY_SEGMENT_MAX): List<String> {
        val rows = mutableListOf<String>()
        val seen = mutableSetOf<String>()
        val maximumReads = maxOf(1, (expectedCount + limit - 1) / limit)
        var reads = 0
        var after: HistoryCursor? = null
        do {
            assertTrue("Synthetic history cursor repeated beyond $maximumReads expected pages", ++reads <= maximumReads)
            val segment = repo.readHistorySegment(ticket, window, after, limit)
            assertTrue(segment.rows.size <= limit)
            assertTrue(segment.rows.all { it.userId == ticket.uid })
            assertEquals(segment.hasMore, segment.next != null)
            if (segment.hasMore) assertEquals(limit, segment.rows.size)
            for (row in segment.rows) {
                assertTrue("Duplicate synthetic history key at page $reads: ${row.id}", seen.add(row.id))
                rows += row.id
            }
            assertTrue("Synthetic history exceeded $expectedCount confirmed rows", rows.size <= expectedCount)
            after = segment.next
        } while (after != null)
        assertEquals(expectedCount, rows.size)
        assertEquals(rows.size, rows.toSet().size)
        return rows
    }

    private data class Observation(val segment: HistorySegment?, val error: Exception?, val stale: Boolean)
    private fun watch(repo: ClientTaskRepository, ticket: SessionTicket, after: HistoryCursor?, limit: Int,
        events: Channel<Observation>) = repo.watchHistorySegment(ticket, window, after, limit) { segment, error, stale ->
        events.trySend(Observation(segment, error, stale))
    }
    private suspend fun confirmed(events: Channel<Observation>, predicate: (HistorySegment) -> Boolean): HistorySegment =
        withTimeout(20_000) {
            var accepted: HistorySegment? = null
            while (accepted == null) {
                val event = events.receive()
                assertNull(event.error)
                if (event.stale) assertNull(event.segment)
                else if (event.segment != null && predicate(event.segment)) accepted = event.segment
            }
            checkNotNull(accepted)
        }
    private suspend fun stale(events: Channel<Observation>) = withTimeout(20_000) {
        while (true) {
            val event = events.receive()
            assertNull(event.error)
            if (event.stale) {
                assertNull(event.segment)
                return@withTimeout
            }
        }
    }

    private suspend fun reject(operation: suspend () -> Unit) {
        try {
            operation()
            throw AssertionError("Incompatible history cursor or lease accepted")
        } catch (_: IllegalArgumentException) {
        } catch (_: IllegalStateException) {
        }
    }

    @Test fun actualSdkPagesRawOrderAndLiveSegments(): Unit = runBlocking {
        val clients = EmulatorBackend.get(context)
        clients.session.current()?.let(clients.session::signOut)
        val owner = clients.session.login("D")
        assertEquals("D", owner.loginKey)
        var identity = owner
        val uid = owner.uid
        val gate = SessionGate()
        var ticket = checkNotNull(gate.change(identity))
        val repo = clients.client(gate).tasks
        val db = clients.db
        val subscriptions = mutableListOf<ClientSubscription>()
        val boundaries = listOf(0, 1, 49, 50, 51, 100, 101, 500, 501, 563)
        lateinit var finalIds: List<String>
        lateinit var finalRawRecords: JSONArray
        try {
            assertTrue(raw(db, uid).isEmpty())
            val old = db.collection("history").document("paging-d-before-cutoff")
            old.set(fields(uid, 0, Timestamp(cutoff.seconds, cutoff.nanoseconds - 1000))).confirmed()
            var previous = 0
            for (size in boundaries) {
                if (size > previous) db.batch().apply {
                    for (i in previous + 1..size) {
                        set(db.collection("history").document(seedId(i)), fields(uid, i, timestamp(i)))
                    }
                }.commit().confirmed()
                previous = size
                val expected = raw(db, uid)
                assertEquals(size, expected.size)
                val first = repo.readHistorySegment(ticket, window, null, HISTORY_PAGE_SIZE)
                assertEquals(expected.take(50).map { it.id }, first.rows.map { it.id })
                assertEquals(size > 50, first.hasMore)
                assertEquals(size > 50, first.next != null)
                assertEquals(expected.map { it.id }, traverse(repo, ticket, size))
            }
            val expected = raw(db, uid)
            val rawIds = expected.map { it.id }
            assertEquals(563, rawIds.size)
            assertFalse(rawIds.contains(old.id))
            assertTrue(expected.any { it.id == seedId(1) && it.getTimestamp("timestamp") == Timestamp(cutoff.seconds, cutoff.nanoseconds) })
            assertTrue(expected.zipWithNext().any { (a, b) -> a.getTimestamp("timestamp") == b.getTimestamp("timestamp") })
            for (limit in listOf(50, 100, 150, 200, 250)) {
                val segment = repo.readHistorySegment(ticket, window, null, limit)
                assertEquals(rawIds.take(limit), segment.rows.map { it.id })
                assertTrue(segment.hasMore)
                assertNotNull(segment.next)
                val following = repo.readHistorySegment(ticket, window, segment.next, 50)
                assertEquals(rawIds.drop(limit).take(50), following.rows.map { it.id })
            }
            val first = repo.readHistorySegment(ticket, window, null, 250)
            val middleAnchor = checkNotNull(first.next)
            val second = repo.readHistorySegment(ticket, window, middleAnchor, 250)
            val tailAnchor = checkNotNull(second.next)
            val tail = repo.readHistorySegment(ticket, window, tailAnchor, 250)
            assertEquals(63, tail.rows.size)
            assertFalse(tail.hasMore)
            assertNull(tail.next)
            assertEquals(rawIds, (first.rows + second.rows + tail.rows).map { it.id })
            assertEquals(cutoff, tail.rows.single { it.id == seedId(1) }.timestamp)
            assertEquals(564, db.collection("history").whereEqualTo("userId", uid).get(Source.SERVER).confirmed().size())
            assertFalse(repo.hasRecovery(ticket))

            // Cursor cannot be supplied by a different adapter, a different
            // accepted lease, a different window ID/cutoff, or invented locally.
            reject { repo.readHistorySegment(ticket, window.copy(id = "other"), middleAnchor, 50) }
            reject { repo.readHistorySegment(ticket, window.copy(cutoff = TaskInstant(cutoff.seconds + 1, cutoff.nanoseconds)), middleAnchor, 50) }
            reject { clients.client(gate).tasks.readHistorySegment(ticket, window, middleAnchor, 50) }
            reject { repo.readHistorySegment(ticket, window, object : HistoryCursor {}, 50) }
            reject { repo.watchHistorySegment(ticket, window.copy(id = "wrong-watch"), middleAnchor, 50) { _, _, _ -> }.close() }
            reject { repo.readHistorySegment(ticket, window, null, 251) }
            reject { repo.readHistorySegment(ticket, window, null, 49) }

            val headEvents = Channel<Observation>(Channel.UNLIMITED)
            val middleEvents = Channel<Observation>(Channel.UNLIMITED)
            val tailEvents = Channel<Observation>(Channel.UNLIMITED)
            subscriptions += watch(repo, ticket, null, 50, headEvents)
            subscriptions += watch(repo, ticket, middleAnchor, 250, middleEvents)
            subscriptions += watch(repo, ticket, tailAnchor, 250, tailEvents)
            confirmed(headEvents) { it.rows.map { row -> row.id } == rawIds.take(50) }
            confirmed(middleEvents) { it.rows.map { row -> row.id } == rawIds.drop(250).take(250) }
            confirmed(tailEvents) { it.rows.map { row -> row.id } == rawIds.drop(500) }

            val headId = "paging-d-live-head"
            val middleId = "paging-d-live-middle"
            val tailId = "paging-d-live-tail"
            db.collection("history").document(headId).set(fields(uid, 564, timestamp(1000))).confirmed()
            val head = confirmed(headEvents) { it.rows.firstOrNull()?.id == headId }
            assertEquals(50, head.rows.size)
            assertTrue(head.hasMore)
            // This backdated middle insertion lies strictly inside current
            // anchored segment bounds. Confirm SDK replacement, not local merge.
            val middleTime = checkNotNull(expected[330].getTimestamp("timestamp"))
            db.collection("history").document(middleId).set(fields(uid, 565, middleTime)).confirmed()
            val middle = confirmed(middleEvents) { it.rows.any { row -> row.id == middleId } }
            assertEquals(250, middle.rows.size)
            assertTrue(middle.hasMore)
            db.collection("history").document(tailId).set(fields(uid, 566, Timestamp(cutoff.seconds, cutoff.nanoseconds))).confirmed()
            val updatedTail = confirmed(tailEvents) { it.rows.any { row -> row.id == tailId } }
            assertEquals(64, updatedTail.rows.size)
            assertFalse(updatedTail.hasMore)
            assertNull(updatedTail.next)

            db.disableNetwork().confirmed()
            stale(headEvents)
            val offlineId = "paging-d-live-offline"
            val pending = db.collection("history").document(offlineId).set(fields(uid, 567, timestamp(1001)))
            // A listener installed after the offline write must never publish
            // that locally pending (or cached) row as a confirmed projection.
            val offlineEvents = Channel<Observation>(Channel.UNLIMITED)
            subscriptions += watch(repo, ticket, null, 50, offlineEvents)
            stale(offlineEvents)
            try {
                repo.readHistorySegment(ticket, window, null, 50)
                throw AssertionError("Offline server query was accepted")
            } catch (_: FirebaseFirestoreException) {
            } catch (_: ConfirmationDeadlineException) {
            }
            assertFalse(pending.isComplete)
            db.enableNetwork().confirmed()
            pending.confirmed()
            confirmed(offlineEvents) { it.rows.firstOrNull()?.id == offlineId }
            subscriptions.forEach { it.close() }
            subscriptions.clear()

            // The real SDK supplies tie order even for doc IDs whose UTF-16
            // and UTF-8 order differ. Do not impose a local string comparator.
            val bmp = "paging-d-0316\uE000"
            val supplementary = "paging-d-0316\uD83E\uDDEA"
            val lowNanos = "paging-d-nano-low"
            val highNanos = "paging-d-nano-high"
            val tieTime = timestamp(316)
            val lowTime = Timestamp(cutoff.seconds, cutoff.nanoseconds + 1000)
            val highTime = Timestamp(cutoff.seconds, cutoff.nanoseconds + 2000)
            db.batch().apply {
                set(db.collection("history").document(bmp), fields(uid, 568, tieTime))
                set(db.collection("history").document(supplementary), fields(uid, 569, tieTime))
                set(db.collection("history").document(lowNanos), fields(uid, 570, lowTime))
                set(db.collection("history").document(highNanos), fields(uid, 571, highTime))
            }.commit().confirmed()
            finalIds = traverse(repo, ticket, 571)
            val finalRaw = raw(db, uid)
            finalRawRecords = JSONArray(finalRaw.map { doc ->
                val stamp = checkNotNull(doc.getTimestamp("timestamp"))
                JSONObject().put("id", doc.id).put("seconds", stamp.seconds).put("nanoseconds", stamp.nanoseconds)
            })
            assertEquals(571, finalIds.size)
            assertEquals(finalRaw.map { it.id }, finalIds)
            // The two Unicode keys must actually straddle cursor boundaries of both 50 and 250 rows,
            // not just appear in the same unlimited raw result.
            assertEquals(setOf(249, 250), setOf(finalIds.indexOf(bmp), finalIds.indexOf(supplementary)))
            assertEquals(finalIds, traverse(repo, ticket, 571, HISTORY_PAGE_SIZE))
            val finalById = finalRaw.associateBy { it.id }
            assertEquals(tieTime, finalById.getValue(bmp).getTimestamp("timestamp"))
            assertEquals(tieTime, finalById.getValue(supplementary).getTimestamp("timestamp"))
            assertEquals(1, finalIds.count { it == bmp })
            assertEquals(1, finalIds.count { it == supplementary })
            assertEquals(lowTime, finalById.getValue(lowNanos).getTimestamp("timestamp"))
            assertEquals(highTime, finalById.getValue(highNanos).getTimestamp("timestamp"))
            assertTrue(finalIds.indexOf(highNanos) < finalIds.indexOf(lowNanos))
            assertEquals(572, db.collection("history").whereEqualTo("userId", uid).get(Source.SERVER).confirmed().size())
            assertFalse(repo.hasRecovery(ticket))
            assertTrue(old.get(Source.SERVER).confirmed().exists())
            try {
                db.collection("history").document("view-history-b").get(Source.SERVER).confirmed()
                throw AssertionError("D read another owner's history")
            } catch (denied: FirebaseFirestoreException) {
                assertEquals(FirebaseFirestoreException.Code.PERMISSION_DENIED, denied.code)
            }

            val obsolete = ticket
            identity = checkNotNull(clients.session.claim())
            ticket = checkNotNull(gate.change(identity))
            reject { repo.readHistorySegment(obsolete, window, middleAnchor, 50) }
            reject { repo.readHistorySegment(ticket, window, middleAnchor, 50) }
            clients.session.signOut(identity)
            identity = clients.session.login("B")
            ticket = checkNotNull(gate.change(identity))
            reject { repo.readHistorySegment(ticket, window, middleAnchor, 50) }
            val own = repo.readHistorySegment(ticket, window, null, 50)
            assertTrue(own.rows.all { it.userId == identity.uid && it.id !in finalIds })
        } finally {
            subscriptions.forEach { it.close() }
            try { db.enableNetwork().confirmed() } finally {
                clients.session.current()?.let(clients.session::signOut)
            }
        }
        val evidence = JSONObject()
            .put("actualSdk", true).put("isolatedSyntheticOwner", true)
            .put("boundaryCounts", JSONArray(boundaries))
            .put("progressiveLimits", JSONArray(listOf(50, 100, 150, 200, 250)))
            .put("rawSdkOrder", true).put("tiesAndInclusiveCutoff", true)
            .put("unicodeTieOrderVerified", true).put("unicodeCursorBoundaryVerified", true)
            .put("subMillisecondNanosOrderVerified", true)
            .put("wrongCursorRejected", true).put("headMiddleTailLive", true)
            .put("cachePendingNotConfirmed", true).put("offlineServerReadRejected", true)
            .put("foreignReadDenied", true).put("readQueriesNoWrites", true)
            .put("finalIds", JSONArray(finalIds)).put("finalRawRecords", finalRawRecords)
            .put("beforeCutoffRetained", true).put("productionData", false)
        File(File(context.getExternalFilesDir(null), "evidence").apply { mkdirs() },
            "firebase-history-paging-contract.json").writeText(evidence.toString())
    }
}
