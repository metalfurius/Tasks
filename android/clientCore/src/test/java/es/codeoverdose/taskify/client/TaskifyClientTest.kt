package es.codeoverdose.taskify.client

import es.codeoverdose.taskify.demo.TaskInstant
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

@OptIn(ExperimentalCoroutinesApi::class)
class TaskifyClientTest {
    private val accountA = ClientIdentity("synthetic-a", "A")
    private val accountB = ClientIdentity("synthetic-b", "B")
    private class FakeSession : ClientSession {
        private var selected: ClientIdentity? = null
        private var observer: ((ClientIdentity?) -> Unit)? = null
        val attempts = mutableListOf<Pair<String, CompletableDeferred<ClientIdentity>>>()
        var signouts = 0
        override fun current() = selected
        override fun observe(changed: (ClientIdentity?) -> Unit): ClientSubscription {
            observer = changed
            changed(selected)
            return ClientSubscription { observer = null }
        }
        fun emit(identity: ClientIdentity?) { selected = identity; observer?.invoke(identity) }
        fun emitQueued(identity: ClientIdentity?) { observer?.invoke(identity) }
        override suspend fun login(key: String): ClientIdentity {
            val outcome = CompletableDeferred<ClientIdentity>()
            attempts += key to outcome
            return outcome.await()
        }
        override fun signOut() { signouts += 1; emit(null) }
    }
    private class FakeRepository(private val gate: SessionGate, private val session: FakeSession) : ClientTaskRepository {
        val reads = mutableListOf<String>()
        val watchers = mutableListOf<(List<TaskRecord>?, Exception?, Boolean) -> Unit>()
        val historyWatchers = mutableListOf<(List<HistoryRecord>?, Exception?, Boolean) -> Unit>()
        val records = mutableMapOf<String, List<TaskRecord>>()
        var creates = 0
        var closed = 0
        private fun check(ticket: SessionTicket) { check(gate.accepts(ticket, session.current()?.uid)) }
        fun rows(owner: String) = records[owner] ?: listOf(TaskRecord("task-" + owner, "Task for " + owner, false, owner, 0.0, TaskInstant(1, 0), null))
        fun history(owner: String) = listOf(HistoryRecord("history-" + owner, owner, "Task created", "Activity for " + owner, TaskInstant(1, 0)))
        override fun hasRecovery(ticket: SessionTicket) = false
        override fun recover(ticket: SessionTicket): Boolean { check(ticket); return false }
        override suspend fun list(ticket: SessionTicket): List<TaskRecord> {
            check(ticket); reads += ticket.uid
            return rows(ticket.uid)
        }
        override fun watch(ticket: SessionTicket, changed: (List<TaskRecord>?, Exception?, Boolean) -> Unit): ClientSubscription {
            check(ticket); watchers += changed
            return ClientSubscription { closed += 1 }
        }
        override suspend fun listHistory(ticket: SessionTicket, cutoff: TaskInstant): List<HistoryRecord> {
            check(ticket); return history(ticket.uid)
        }
        override fun watchHistory(ticket: SessionTicket, cutoff: TaskInstant, changed: (List<HistoryRecord>?, Exception?, Boolean) -> Unit): ClientSubscription {
            check(ticket); historyWatchers += changed
            return ClientSubscription { closed += 1 }
        }
        override suspend fun create(ticket: SessionTicket, text: String, due: TaskInstant?): String {
            check(ticket); creates += 1
            records[ticket.uid] = rows(ticket.uid) + TaskRecord("new-" + creates, text, false, ticket.uid, 1000.0, TaskInstant(2, 0), due)
            return "new-" + creates
        }
        override suspend fun edit(ticket: SessionTicket, id: String, text: String, due: TaskInstant?, changeDue: Boolean) = error("Not used by this fake")
        override suspend fun setCompleted(ticket: SessionTicket, id: String, completed: Boolean) = error("Not used by this fake")
        override suspend fun reorder(ticket: SessionTicket, plan: PendingOrderPlan) = error("Not used by this fake")
        override suspend fun delete(ticket: SessionTicket, id: String) = error("Not used by this fake")
    }

    @Test fun unconfiguredProfileDoesNotEvenEvaluateConnectionFactory() = runTest {
        var constructed = false
        val model = TaskifyViewModel(ClientProfile.CANDIDATE_UNCONFIGURED) {
            constructed = true
            error("Unconfigured transport must not be instantiated")
        }
        model.login("A"); model.login("google"); model.create("No real mutation", "")
        model.openHistory(); model.reload(); model.signOut()
        assertFalse(constructed)
        assertNull(model.state.value.uid)
        assertFalse(model.state.value.loading)
        assertFalse(model.state.value.loaded)
        assertTrue(model.state.value.tasks.isEmpty())
        assertTrue(model.state.value.history.isEmpty())
    }

    @Test fun explicitConfirmedIdentityRequiredAndOldTaskHistoryCallbacksAreFenced() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val session = FakeSession()
            lateinit var repository: FakeRepository
            val model = TaskifyViewModel(ClientProfile.EMULATOR) { gate ->
                repository = FakeRepository(gate, session)
                ClientBackend(session, repository)
            }
            model.login("A"); runCurrent()
            session.emit(accountA); runCurrent()
            assertNull(model.state.value.uid)
            assertTrue(model.state.value.loading)
            assertTrue(repository.reads.isEmpty())
            session.attempts.single().second.complete(accountA); runCurrent()
            assertEquals(accountA.uid, model.state.value.uid)
            assertEquals(repository.rows(accountA.uid), model.state.value.tasks)
            model.openHistory(); runCurrent()
            assertEquals(repository.history(accountA.uid), model.state.value.history)
            val oldTasks = repository.watchers.single()
            val oldHistory = repository.historyWatchers.single()
            model.signOut()
            assertNull(model.state.value.uid)
            assertTrue(model.state.value.tasks.isEmpty())
            assertTrue(model.state.value.history.isEmpty())
            assertEquals(1, session.signouts)
            model.login("B"); runCurrent()
            session.emit(accountB); session.attempts.last().second.complete(accountB); runCurrent()
            model.openHistory(); runCurrent()
            oldTasks(repository.rows(accountA.uid), null, false)
            oldHistory(repository.history(accountA.uid), null, false)
            session.emitQueued(accountA)
            runCurrent()
            assertEquals(accountB.uid, model.state.value.uid)
            assertEquals(repository.rows(accountB.uid), model.state.value.tasks)
            assertEquals(repository.history(accountB.uid), model.state.value.history)
            assertTrue(repository.closed >= 2)
            model.signOut()
        } finally { Dispatchers.resetMain() }
    }

    @Test fun cancellationMismatchAndLateSdkIdentityNeverSelectAnUnconfirmedAccount() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val session = FakeSession()
            lateinit var repository: FakeRepository
            val model = TaskifyViewModel(ClientProfile.EMULATOR) { gate ->
                repository = FakeRepository(gate, session); ClientBackend(session, repository)
            }
            model.login("A"); runCurrent()
            session.attempts.last().second.completeExceptionally(IllegalStateException("synthetic provider cancellation"))
            runCurrent()
            assertFalse(model.state.value.loading)
            assertNotNull(model.state.value.error)
            session.emit(accountA); runCurrent()
            assertNull(session.current())
            assertNull(model.state.value.uid)
            assertTrue(repository.reads.isEmpty())
            model.login("A"); runCurrent()
            session.emit(accountB)
            session.attempts.last().second.complete(accountB); runCurrent()
            assertNull(model.state.value.uid)
            assertNull(session.current())
            assertTrue(repository.reads.isEmpty())
            assertFalse(model.state.value.loading)
            model.signOut()
        } finally { Dispatchers.resetMain() }
    }

    @Test fun sameKeyLateAttemptAfterLogoutCannotPublishDuringFreshRequest() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val session = FakeSession()
            lateinit var repository: FakeRepository
            val model = TaskifyViewModel(ClientProfile.EMULATOR) { gate ->
                repository = FakeRepository(gate, session); ClientBackend(session, repository)
            }
            model.login("A"); runCurrent()
            val obsolete = session.attempts.single().second
            model.signOut()
            model.login("A"); runCurrent()
            val fresh = session.attempts.last().second
            session.emit(accountA)
            obsolete.complete(accountA); runCurrent()
            assertTrue(model.state.value.loading)
            assertNull(model.state.value.uid)
            assertTrue(repository.reads.isEmpty())
            fresh.complete(accountA); runCurrent()
            assertEquals(accountA.uid, model.state.value.uid)
            assertEquals(listOf(accountA.uid), repository.reads)
            model.signOut()
        } finally { Dispatchers.resetMain() }
    }

    @Test fun sharedModelOperatesThroughInjectedRepositoryAndRefusesCachedWrites() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val session = FakeSession()
            lateinit var repository: FakeRepository
            val model = TaskifyViewModel(ClientProfile.EMULATOR) { gate ->
                repository = FakeRepository(gate, session); ClientBackend(session, repository)
            }
            model.login("A"); runCurrent()
            session.emit(accountA); session.attempts.single().second.complete(accountA); runCurrent()
            assertTrue(model.state.value.loaded)
            val watch = repository.watchers.single()
            watch(null, null, true)
            model.create("No cached writes", ""); runCurrent()
            assertEquals(0, repository.creates)
            watch(repository.rows(accountA.uid), null, false)
            model.create("Confirmed new task", ""); runCurrent()
            assertEquals(1, repository.creates)
            assertTrue(model.state.value.confirmed)
            assertEquals(1L, model.state.value.formReset)
            assertTrue(model.state.value.tasks.any { it.text == "Confirmed new task" })
            model.signOut()
        } finally { Dispatchers.resetMain() }
    }
}
