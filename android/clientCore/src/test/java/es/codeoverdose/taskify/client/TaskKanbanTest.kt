package es.codeoverdose.taskify.client

import es.codeoverdose.taskify.demo.MAX_DEMO_TASKS
import es.codeoverdose.taskify.demo.TaskInstant
import es.codeoverdose.taskify.demo.TaskOperations
import es.codeoverdose.taskify.demo.TaskRecord
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant

/** The board never manufactures a task or a persisted status. Its accepted
 * movements enter the existing exact server read-back/recovery contract. */
@OptIn(ExperimentalCoroutinesApi::class)
class TaskKanbanTest {
    private val ownerA = "synthetic-A"
    private val ownerB = "synthetic-B"
    private val due = TaskInstant(1577836800L, 123456789)
    private fun task(id: String, owner: String = ownerA, completed: Boolean = false,
        order: Double = 1.0, text: String = "A+B 🐙 <b>literal</b> $id") =
        TaskRecord(id, text, completed, owner, order, TaskInstant(7, 123456789), due)

    @Test fun bothLanesAreExactCanonicalLiteralOwnerProjectionWithoutMutation() {
        val records = listOf(
            task("z-pending", order = 2.0),
            task("a-pending", order = 2.0),
            task("first-pending", order = -4.0),
            task("z-completed", completed = true, order = 6.0),
            task("a-completed", completed = true, order = 6.0),
            task("foreign", ownerB, order = -9.0),
            task("wrong-text", text = "AAAB does not use the literal plus", order = 0.0),
        ).toMutableList()
        val original = records.toList()
        val board = TaskifyViews.kanban(records, ownerA, "  a+b 🐙  ")
        assertEquals(listOf("first-pending", "a-pending", "z-pending"), board.pending.map { it.id })
        assertEquals(listOf("a-completed", "z-completed"), board.completed.map { it.id })
        assertEquals(TaskifyViews.tasks(records, ownerA, false, "  a+b 🐙  "), board.pending)
        assertEquals(TaskifyViews.tasks(records, ownerA, true, "  a+b 🐙  "), board.completed)
        assertEquals(5, board.matchingTotal)
        assertEquals(5, (board.pending + board.completed).map { it.id }.toSet().size)
        assertTrue((board.pending + board.completed).all { it.userId == ownerA && it.dueDate == due })
        assertEquals(original, records)
        assertEquals(TaskKanbanProjection(emptyList(), emptyList()), TaskifyViews.kanban(records, ownerA, "no matches"))
    }

    @Test fun fullSupportedBoardIsCompleteAndDoesNotSilentlyTruncateOverflow() {
        val tasks = (0 until MAX_DEMO_TASKS).map { task("row-$it", completed = it % 2 == 0, order = it.toDouble()) }
        val board = TaskifyViews.kanban(tasks.reversed(), ownerA, "")
        assertEquals(MAX_DEMO_TASKS, board.matchingTotal)
        assertEquals(MAX_DEMO_TASKS / 2, board.pending.size)
        assertEquals(MAX_DEMO_TASKS / 2, board.completed.size)
        assertEquals(tasks.map { it.id }.toSet(), (board.pending + board.completed).map { it.id }.toSet())
        try {
            TaskifyViews.kanban(tasks + task("excess"), ownerA, "")
            fail("Overflow is not a partial board")
        } catch (_: IllegalArgumentException) { }
    }

    private class Session : ClientSession {
        private var selected: ClientIdentity? = null
        private val listeners = mutableListOf<(ClientIdentity?) -> Unit>()
        private var lease = 0L
        override fun current() = selected
        override fun claim() = selected
        override fun observe(changed: (ClientIdentity?) -> Unit): ClientSubscription {
            listeners += changed; changed(selected)
            return ClientSubscription { listeners.remove(changed) }
        }
        override suspend fun login(key: String) = ClientIdentity("synthetic-$key", key, ++lease).also(::emit)
        override fun signOut(expected: ClientIdentity) { if (selected == expected) emit(null) }
        private fun emit(value: ClientIdentity?) { selected = value; listeners.toList().forEach { it(value) } }
    }
    private class Rows(initial: List<TaskRecord>) : ClientTaskRepository {
        var records = initial
        var writes = 0
        var reads = 0
        var pending: CompletableDeferred<Unit>? = null
        var failRead = false
        var failAfterCommit = false
        var recovering = false
        var watcher: ((List<TaskRecord>?, Exception?, Boolean) -> Unit)? = null
        override fun hasRecovery(ticket: SessionTicket) = recovering
        override fun recover(ticket: SessionTicket) = recovering.also { recovering = false }
        override suspend fun list(ticket: SessionTicket): List<TaskRecord> {
            reads++
            if (failRead) error("Synthetic server read failed")
            return TaskOperations.owned(records, ticket.uid)
        }
        override fun watch(ticket: SessionTicket, changed: (List<TaskRecord>?, Exception?, Boolean) -> Unit): ClientSubscription {
            watcher = changed
            return ClientSubscription { if (watcher === changed) watcher = null }
        }
        override suspend fun setCompleted(ticket: SessionTicket, id: String, completed: Boolean) {
            check(!recovering)
            writes++; pending?.await()
            records = records.filter { it.userId != ticket.uid } +
                TaskOperations.setCompleted(TaskOperations.owned(records, ticket.uid), ticket.uid, id, completed)
            if (failAfterCommit) { recovering = true; failRead = true }
        }
        override suspend fun listHistory(ticket: SessionTicket, cutoff: TaskInstant) = emptyList<HistoryRecord>()
        override fun watchHistory(ticket: SessionTicket, cutoff: TaskInstant, changed: (List<HistoryRecord>?, Exception?, Boolean) -> Unit) = ClientSubscription {}
        override suspend fun create(ticket: SessionTicket, text: String, due: TaskInstant?): String = error("No board create")
        override suspend fun edit(ticket: SessionTicket, id: String, text: String, due: TaskInstant?, changeDue: Boolean) = error("No board edit")
        override suspend fun reorder(ticket: SessionTicket, plan: PendingOrderPlan) = error("No board reorder")
        override suspend fun delete(ticket: SessionTicket, id: String) = error("No board delete")
    }
    private data class Fixture(val model: TaskifyViewModel, val session: Session, val rows: Rows)
    private fun fixture(): Fixture {
        val session = Session()
        val rows = Rows(listOf(task("move", order = 10.0), task("stay", order = 20.0),
            task("done", completed = true, order = 30.0), task("move", ownerB, order = 40.0)))
        val model = TaskifyViewModel(ClientProfile.EMULATOR, confirmationTime = { Instant.EPOCH }) { ClientBackend(session, rows) }
        return Fixture(model, session, rows)
    }

    @Test fun movementRejectsDuplicateInputAndWaitsForActualReadback() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val f = fixture(); f.model.login("A"); runCurrent()
            val before = f.model.state.value
            val visible = before.tasks.single { it.id == "move" }
            assertFalse(f.model.moveBoardTask(visible, false, before.sessionLease, before.readInvalidationEpoch))
            val hold = CompletableDeferred<Unit>(); f.rows.pending = hold
            assertTrue(f.model.moveBoardTask(visible, true, before.sessionLease, before.readInvalidationEpoch)); runCurrent()
            assertTrue(f.model.state.value.saving)
            assertEquals(before.tasks, f.model.state.value.tasks)
            assertNull(f.model.state.value.feedback)
            assertFalse(f.model.moveBoardTask(visible, true, before.sessionLease, before.readInvalidationEpoch))
            assertEquals(1, f.rows.writes)
            hold.complete(Unit); runCurrent()
            val after = f.model.state.value
            assertTrue(after.confirmed); assertFalse(after.saving)
            assertEquals(TaskOperations.setCompleted(before.tasks, ownerA, visible.id, true), after.tasks)
            assertEquals(TaskFeedbackKind.COMPLETED, after.feedback?.kind)
            assertEquals(visible.copy(completed = true, order = 29.0), after.tasks.single { it.id == visible.id })
            assertFalse(f.model.moveBoardTask(visible, true, before.sessionLease, before.readInvalidationEpoch))
            assertEquals(1, f.rows.writes)
            f.rows.pending = null
            assertTrue(f.model.moveBoardTask(after.tasks.single { it.id == visible.id }, false, after.sessionLease, after.readInvalidationEpoch))
            runCurrent()
            assertEquals(2, f.rows.writes)
            assertEquals(TaskFeedbackKind.REOPENED, f.model.state.value.feedback?.kind)
            assertEquals(visible.copy(order = 19.0), f.model.state.value.tasks.single { it.id == visible.id })
            f.model.signOut()
        } finally { Dispatchers.resetMain() }
    }

    @Test fun staleFreshConflationChangedRecordAndReplacementLeaseRejectOldCard() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val f = fixture(); f.model.login("A"); runCurrent()
            val before = f.model.state.value
            val visible = before.tasks.single { it.id == "move" }
            val watch = checkNotNull(f.rows.watcher)
            watch(before.tasks, null, true)
            assertFalse(f.model.moveBoardTask(visible, true, before.sessionLease, before.readInvalidationEpoch))
            watch(before.tasks, null, false)
            assertTrue(f.model.state.value.loaded); assertFalse(f.model.state.value.tasksStale)
            assertFalse(f.model.moveBoardTask(visible, true, before.sessionLease, before.readInvalidationEpoch))
            val fresh = f.model.state.value
            val edited = visible.copy(text = "Remote edited")
            f.rows.records = f.rows.records.map { if (it == visible) edited else it }
            watch(TaskOperations.owned(f.rows.records, ownerA), null, false)
            assertFalse(f.model.moveBoardTask(visible, true, fresh.sessionLease, fresh.readInvalidationEpoch))
            f.model.signOut(); f.model.login("B"); runCurrent()
            assertEquals(ownerB, f.model.state.value.uid)
            assertFalse(f.model.moveBoardTask(edited, true, fresh.sessionLease, fresh.readInvalidationEpoch))
            assertEquals(0, f.rows.writes)
            assertFalse(f.model.state.value.tasks.single().completed)
            f.model.signOut()
        } finally { Dispatchers.resetMain() }
    }

    @Test fun sameUidReloginWithIdenticalCardRejectsOldLeaseAtActualModelBoundary() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val f = fixture(); f.model.login("A"); runCurrent()
            val before = f.model.state.value
            val oldCard = before.tasks.single { it.id == "move" }
            f.model.signOut(); f.model.login("A"); runCurrent()
            val replacement = f.model.state.value
            assertTrue(replacement.loaded); assertEquals(ownerA, replacement.uid)
            assertNotEquals(before.sessionLease, replacement.sessionLease)
            assertEquals(oldCard, replacement.tasks.single { it.id == oldCard.id })
            // Reject the exact old input and isolate the lease guard even if a
            // numeric read epoch were to repeat across an accepted identity.
            assertFalse(f.model.moveBoardTask(oldCard, true, before.sessionLease, before.readInvalidationEpoch))
            assertFalse(f.model.moveBoardTask(oldCard, true, before.sessionLease, replacement.readInvalidationEpoch))
            assertEquals(0, f.rows.writes)
            assertEquals(replacement.tasks, f.model.state.value.tasks); assertNull(f.model.state.value.feedback)
            f.model.signOut()
        } finally { Dispatchers.resetMain() }
    }

    @Test fun postCommitReadFailureNeverOptimisticallyMovesOrReplaysBoardCard() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val f = fixture(); f.model.login("A"); runCurrent()
            val before = f.model.state.value
            val visible = before.tasks.single { it.id == "move" }
            f.rows.failAfterCommit = true
            assertTrue(f.model.moveBoardTask(visible, true, before.sessionLease, before.readInvalidationEpoch)); runCurrent()
            val stale = f.model.state.value
            assertTrue(stale.tasksStale); assertFalse(stale.loaded); assertFalse(stale.confirmed); assertNull(stale.feedback)
            assertEquals(before.tasks, stale.tasks)
            assertEquals(before.lastConfirmedAt, stale.lastConfirmedAt)
            assertFalse(f.model.moveBoardTask(visible, true, before.sessionLease, before.readInvalidationEpoch))
            f.rows.failRead = false; f.rows.failAfterCommit = false
            f.model.reload(); runCurrent()
            val recovered = f.model.state.value
            assertTrue(recovered.loaded); assertFalse(recovered.tasksStale)
            assertEquals(TaskOperations.setCompleted(before.tasks, ownerA, visible.id, true), recovered.tasks)
            assertNull(recovered.feedback)
            assertEquals(1, f.rows.writes); assertFalse(f.rows.recovering)
            assertFalse(f.model.moveBoardTask(visible, true, before.sessionLease, before.readInvalidationEpoch))
            f.model.signOut()
        } finally { Dispatchers.resetMain() }
    }
}
