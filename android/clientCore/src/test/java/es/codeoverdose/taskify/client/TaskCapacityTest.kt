package es.codeoverdose.taskify.client

import es.codeoverdose.taskify.demo.MAX_DEMO_TASKS
import es.codeoverdose.taskify.demo.TaskInstant
import es.codeoverdose.taskify.demo.TaskRecord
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

@OptIn(ExperimentalCoroutinesApi::class)
class TaskCapacityTest {
    private val identity = ClientIdentity("capacity-owner", PERSONAL_GOOGLE_KEY, 1)
    private fun tasks(size: Int, identity: ClientIdentity = this.identity) = List(size) { i ->
        TaskRecord("task-$i", "Synthetic capacity task $i", false, identity.uid, i.toDouble(), TaskInstant(1, 0), null)
    }
    private class Session(private var identity: ClientIdentity?) : ClientSession {
        private var observer: ((ClientIdentity?) -> Unit)? = null
        override fun current() = identity
        override fun claim() = identity
        override fun observe(changed: (ClientIdentity?) -> Unit): ClientSubscription {
            observer = changed; changed(identity); return ClientSubscription { observer = null }
        }
        override suspend fun login(key: String): ClientIdentity = error("Established fixture only")
        override fun signOut(expected: ClientIdentity) { if (identity == expected) lose() }
        fun lose() { identity = null; observer?.invoke(null) }
    }
    private class Rows(val owner: ClientIdentity, var records: List<TaskRecord>) : ClientTaskRepository {
        var writes = 0; var createCalls = 0; var retained = false; var recoveries = 0
        var failCreate: Exception? = null; var afterCreate: List<TaskRecord>? = null
        var history = emptyList<HistoryRecord>(); var historyFailure: Exception? = null
        var taskWatcher: ((List<TaskRecord>?, Exception?, Boolean) -> Unit)? = null
        var historyWatcher: ((List<HistoryRecord>?, Exception?, Boolean) -> Unit)? = null
        val cutoffs = mutableListOf<TaskInstant>()
        override fun hasRecovery(ticket: SessionTicket) = retained
        override fun recover(ticket: SessionTicket) = retained.also { if (it) recoveries++; retained = false }
        override suspend fun list(ticket: SessionTicket) = records
        override fun watch(ticket: SessionTicket, changed: (List<TaskRecord>?, Exception?, Boolean) -> Unit): ClientSubscription {
            taskWatcher = changed; return ClientSubscription {}
        }
        override suspend fun listHistory(ticket: SessionTicket, cutoff: TaskInstant): List<HistoryRecord> {
            cutoffs += cutoff; historyFailure?.let { throw it }; return history
        }
        override fun watchHistory(ticket: SessionTicket, cutoff: TaskInstant, changed: (List<HistoryRecord>?, Exception?, Boolean) -> Unit): ClientSubscription {
            historyWatcher = changed; return ClientSubscription {}
        }
        override suspend fun create(ticket: SessionTicket, text: String, due: TaskInstant?): String {
            createCalls++; failCreate?.let { throw it }
            writes++; retained = true
            records = afterCreate ?: (records + TaskRecord("created", text.trim(), false, owner.uid, 1000.0, TaskInstant(2, 0), due))
            return "created"
        }
        override suspend fun edit(ticket: SessionTicket, id: String, text: String, due: TaskInstant?, changeDue: Boolean) {
            writes++; records = records.map { if (it.id == id) it.copy(text = text) else it }
        }
        override suspend fun setCompleted(ticket: SessionTicket, id: String, completed: Boolean) {
            writes++; records = records.map { if (it.id == id) it.copy(completed = completed) else it }
        }
        override suspend fun reorder(ticket: SessionTicket, plan: PendingOrderPlan) { error("No order in these cases") }
        override suspend fun delete(ticket: SessionTicket, id: String) { writes++; records = records.filterNot { it.id == id } }
    }
    private fun model(session: Session, rows: Rows) = TaskifyViewModel(ClientProfile.PERSONAL_FIXTURE,
        existingBackendFactory = { ClientBackend(session, rows) }, confirmationTime = { Instant.parse("2026-12-26T12:00:00Z") }) { error("No cold backend") }

    @Test fun fullConfirmedTotalDisablesOnlyCreateAndDeleteFreesSlot() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val rows = Rows(identity, tasks(200)); val model = model(Session(identity), rows); runCurrent()
            assertTrue(model.state.value.taskCapacityFull); assertFalse(model.state.value.canCreate)
            assertFalse(model.create("Blocked at full", "")); runCurrent(); assertEquals(0, rows.createCalls)
            model.edit("task-0", "Edited at full", "", ""); runCurrent()
            assertEquals("Edited at full", model.state.value.tasks.first().text)
            model.setCompleted("task-0", true); runCurrent()
            assertTrue(model.state.value.taskCapacityFull); assertFalse(model.state.value.canCreate)
            assertEquals(2, rows.writes); assertEquals(200, model.state.value.tasks.size)
            model.delete("task-1", model.state.value.readInvalidationEpoch); runCurrent()
            assertEquals(199, model.state.value.tasks.size); assertTrue(model.state.value.canCreate)
            assertTrue(model.create("One freed slot", "")); runCurrent()
            assertEquals(200, model.state.value.tasks.size); assertEquals(1, rows.createCalls)
            assertTrue(model.state.value.taskCapacityFull); assertNull(model.state.value.taskOverflowAtLeast)
            model.signOut()
        } finally { Dispatchers.resetMain() }
    }

    @Test fun exactPrewriteFullRacePublishesFreshCompleteProjectionWithoutAckOrReset() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val rows = Rows(identity, tasks(199)); val model = model(Session(identity), rows); runCurrent()
            rows.records = tasks(200); rows.failCreate = CreateCapacityReached(rows.records)
            assertTrue(model.create("Keep this unsent", "")); runCurrent()
            val state = model.state.value
            assertTrue(state.loaded); assertTrue(state.taskCapacityFull); assertFalse(state.tasksStale)
            assertEquals(rows.records, state.tasks); assertEquals(1L, state.createRefusedReset)
            assertEquals(0L, state.formReset); assertNull(state.feedback); assertFalse(state.confirmed)
            assertEquals(0, rows.writes); assertEquals(1, rows.createCalls)
            assertFalse(model.create("Do not replay", "")); runCurrent(); assertEquals(1, rows.createCalls)
            model.signOut()
        } finally { Dispatchers.resetMain() }
    }

    @Test fun prewriteOverflowIsHistoricalButDefiniteNoWriteAndOwnerLossClearsLowerBound() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val session = Session(identity); val rows = Rows(identity, tasks(199)); val model = model(session, rows); runCurrent()
            val before = model.state.value.tasks; val stamp = model.state.value.lastConfirmedAt
            rows.failCreate = ConfirmedCapacityExceeded(CapacityKind.TASKS, 201)
            model.create("Unsent draft", ""); runCurrent()
            assertEquals(before, model.state.value.tasks); assertEquals(stamp, model.state.value.lastConfirmedAt)
            assertEquals(201, model.state.value.taskOverflowAtLeast); assertEquals(1L, model.state.value.createRefusedReset)
            assertTrue(model.state.value.tasksStale); assertFalse(model.state.value.loaded); assertEquals(0, rows.writes)
            val late = rows.taskWatcher!!; session.lose(); runCurrent(); late(tasks(201), null, false)
            assertNull(model.state.value.taskOverflowAtLeast); assertTrue(model.state.value.tasks.isEmpty())
        } finally { Dispatchers.resetMain() }
    }

    @Test fun postcommitOverflowCannotConsumeRecoveryUntilWholeFreshProjection() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val rows = Rows(identity, tasks(199)); val model = model(Session(identity), rows); runCurrent()
            val before = model.state.value.tasks; val new = TaskRecord("created", "One ambiguous write", false, identity.uid, 1000.0, TaskInstant(2, 0), null)
            rows.afterCreate = tasks(200) + new
            assertTrue(model.create(new.text, "")); runCurrent()
            assertTrue(rows.retained); assertEquals(0, rows.recoveries); assertEquals(1, rows.writes)
            assertEquals(before, model.state.value.tasks); assertEquals(201, model.state.value.taskOverflowAtLeast)
            assertEquals(0L, model.state.value.createRefusedReset); assertEquals(0L, model.state.value.formReset)
            model.reload(); runCurrent(); assertTrue(rows.retained); assertEquals(0, rows.recoveries)
            assertFalse(model.create(new.text, "")); rows.records = tasks(199) + new
            model.reload(); runCurrent()
            assertFalse(rows.retained); assertEquals(1, rows.recoveries); assertEquals(1, rows.writes)
            assertEquals(1L, model.state.value.formReset); assertTrue(model.state.value.taskCapacityFull)
            assertNull(model.state.value.taskOverflowAtLeast); assertNull(model.state.value.feedback)
            model.signOut()
        } finally { Dispatchers.resetMain() }
    }

    @Test fun historyOverflowRetainsOnlyExactWindowAndNeverChangesTaskAdmission() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val session = Session(identity); val rows = Rows(identity, tasks(199)); val model = model(session, rows); runCurrent()
            val stamp = TaskInstant.now()
            rows.history = List(500) { i -> HistoryRecord("history-$i", identity.uid, "Task created", "Synthetic history $i", stamp) }
            model.openHistory(); runCurrent()
            val known = model.state.value.history; val cutoff = model.state.value.historyCutoff; val lastRead = model.state.value.historyLastConfirmedAt
            assertTrue(model.state.value.historyCapacityFull); assertTrue(model.state.value.canCreate)
            val oldWatch = rows.historyWatcher!!
            oldWatch(null, ConfirmedCapacityExceeded(CapacityKind.HISTORY, 501), false)
            assertEquals(501, model.state.value.historyOverflowAtLeast); assertEquals(known, model.state.value.history)
            assertEquals(lastRead, model.state.value.historyLastConfirmedAt); assertFalse(model.state.value.historyLoaded)
            assertTrue(model.state.value.historyStale); assertTrue(model.state.value.canCreate)
            rows.historyFailure = ConfirmedCapacityExceeded(CapacityKind.HISTORY, 501)
            model.openHistory(); runCurrent(); assertEquals(cutoff, rows.cutoffs.last())
            assertEquals(known, model.state.value.history); assertEquals(501, model.state.value.historyOverflowAtLeast)
            rows.historyFailure = null; rows.history = emptyList(); model.openHistory(); runCurrent()
            assertEquals(cutoff, rows.cutoffs.last()); assertTrue(model.state.value.historyLoaded)
            assertTrue(model.state.value.history.isEmpty()); assertNull(model.state.value.historyOverflowAtLeast)
            model.closeHistory(); assertNull(model.state.value.historyCutoff); assertNull(model.state.value.historyLastConfirmedAt)
            oldWatch(known, null, false); assertTrue(model.state.value.history.isEmpty())
            rows.historyFailure = ConfirmedCapacityExceeded(CapacityKind.HISTORY, 501)
            model.openHistory(); runCurrent()
            assertEquals(501, model.state.value.historyOverflowAtLeast); assertNull(model.state.value.historyLastConfirmedAt)
            assertFalse(model.state.value.historyStale); assertFalse(model.state.value.historyLoaded)
            model.signOut(); assertNull(model.state.value.historyOverflowAtLeast)
        } finally { Dispatchers.resetMain() }
    }
}
