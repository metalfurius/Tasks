package es.codeoverdose.taskify.client

import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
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
    private val accountA = ClientIdentity("synthetic-a", "A", 1)
    private val accountB = ClientIdentity("synthetic-b", "B", 2)
    private class FakeSession : ClientSession {
        private var selected: ClientIdentity? = null
        private val observers = mutableSetOf<(ClientIdentity?) -> Unit>()
        val attempts = mutableListOf<Pair<String, CompletableDeferred<ClientIdentity>>>()
        var signouts = 0
        override fun current() = selected
        override fun claim(): ClientIdentity? = selected?.let { it.copy(lease = it.lease + 100L) }?.also(::emit)
        fun setWithoutNotify(identity: ClientIdentity?) { selected = identity }
        override fun observe(changed: (ClientIdentity?) -> Unit): ClientSubscription {
            observers.add(changed)
            changed(selected)
            return ClientSubscription { observers.remove(changed) }
        }
        fun emit(identity: ClientIdentity?) { selected = identity; observers.toList().forEach { it(identity) } }
        fun emitQueued(identity: ClientIdentity?) { observers.toList().forEach { it(identity) } }
        override suspend fun login(key: String): ClientIdentity {
            val outcome = CompletableDeferred<ClientIdentity>()
            attempts += key to outcome
            return outcome.await()
        }
        override fun signOut(expected: ClientIdentity) {
            if (selected != expected) return
            signouts += 1; emit(null)
        }
    }
    private class FakeRepository(private val gate: SessionGate, private val session: FakeSession) : ClientTaskRepository {
        val reads = mutableListOf<String>()
        val watchers = mutableListOf<(List<TaskRecord>?, Exception?, Boolean) -> Unit>()
        val historyWatchers = mutableListOf<(List<HistoryRecord>?, Exception?, Boolean) -> Unit>()
        val records = mutableMapOf<String, List<TaskRecord>>()
        var creates = 0
        var closed = 0
        var suppressCreatedRow = false
        var failReadAfterCreate = false
        var failBeforeCreateIdReturn = false
        private var failNextRead = false
        private var retainedSuccess = false
        private fun check(ticket: SessionTicket) { check(gate.accepts(ticket, session.current())) }
        fun rows(owner: String) = records[owner] ?: listOf(TaskRecord("task-" + owner, "Task for " + owner, false, owner, 0.0, TaskInstant(1, 0), null))
        private val historyStamp = TaskInstant.now()
        fun history(owner: String) = listOf(HistoryRecord("history-" + owner, owner, "Task created", "Activity for " + owner, historyStamp))
        override fun hasRecovery(ticket: SessionTicket): Boolean { check(ticket); return retainedSuccess }
        override fun recover(ticket: SessionTicket): Boolean {
            check(ticket)
            return retainedSuccess.also { retainedSuccess = false }
        }
        override suspend fun list(ticket: SessionTicket): List<TaskRecord> {
            check(ticket); reads += ticket.uid
            if (failNextRead) { failNextRead = false; error("Synthetic server read failure") }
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
        override suspend fun readHistorySegment(ticket: SessionTicket, window: HistoryWindow, after: HistoryCursor?, limit: Int): HistorySegment {
            check(ticket); require(after == null && validHistorySegmentLimit(limit)); return HistorySegment(history(ticket.uid), false, null)
        }
        override fun watchHistorySegment(ticket: SessionTicket, window: HistoryWindow, after: HistoryCursor?, limit: Int,
            changed: (HistorySegment?, Exception?, Boolean) -> Unit): ClientSubscription {
            check(ticket); require(after == null && validHistorySegmentLimit(limit))
            val watch: (List<HistoryRecord>?, Exception?, Boolean) -> Unit = { rows, error, stale -> changed(rows?.let { HistorySegment(it, false, null) }, error, stale) }
            historyWatchers += watch; watch(history(ticket.uid), null, false)
            return ClientSubscription { closed += 1 }
        }
        override suspend fun create(ticket: SessionTicket, text: String, due: TaskInstant?): String {
            check(ticket); creates += 1
            if (!suppressCreatedRow) records[ticket.uid] = rows(ticket.uid) + TaskRecord("new-" + creates, text.trim(), false, ticket.uid, 1000.0, TaskInstant(2, 0), due)
            if (failReadAfterCreate) { failNextRead = true; retainedSuccess = true }
            if (failBeforeCreateIdReturn) { retainedSuccess = true; error("Synthetic SDK deadline before ID returned") }
            return "new-" + creates
        }
        override suspend fun edit(ticket: SessionTicket, id: String, text: String, due: TaskInstant?, changeDue: Boolean) = error("Not used by this fake")
        override suspend fun setCompleted(ticket: SessionTicket, id: String, completed: Boolean) = error("Not used by this fake")
        override suspend fun reorder(ticket: SessionTicket, plan: PendingOrderPlan) = error("Not used by this fake")
        override suspend fun delete(ticket: SessionTicket, id: String) = error("Not used by this fake")
    }

    @Test fun destructiveAndConfirmedCopyCannotCrossRealAndSyntheticProfiles() {
        val live = ClientProfile.PERSONAL_CONFIGURED.taskCopy()
        val fixture = ClientProfile.PERSONAL_FIXTURE.taskCopy()
        val emulator = ClientProfile.EMULATOR.taskCopy()
        assertEquals(R.string.personal_delete_title, live.deleteTitle)
        assertEquals(R.string.personal_delete_detail, live.deleteDetail)
        assertEquals(R.string.personal_tasks_loading, live.loading)
        assertEquals(R.string.personal_tasks_saving, live.saving)
        assertEquals(R.string.personal_tasks_confirmed, live.confirmed)
        assertEquals(R.string.personal_history_error, live.historyError)
        assertEquals(R.string.fixture_delete_detail, fixture.deleteDetail)
        assertEquals(R.string.fixture_tasks_confirmed, fixture.confirmed)
        assertEquals(R.string.delete_detail, emulator.deleteDetail)
        assertTrue(setOf(live.deleteDetail, fixture.deleteDetail, emulator.deleteDetail).size == 3)
    }

    @Test fun personalProfileColdFactoryWaitsForExplicitGoogleAndNeverAdoptsRawCallback() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val session = FakeSession()
            var opens = 0
            lateinit var repository: FakeRepository
            val authorized = ClientIdentity("synthetic-personal", PERSONAL_GOOGLE_KEY, 1)
            val model = TaskifyViewModel(ClientProfile.PERSONAL_CONFIGURED, existingBackendFactory = { null }) { gate ->
                opens++
                repository = FakeRepository(gate, session)
                ClientBackend(session, repository)
            }
            model.login("A"); model.create("not authorized", ""); model.reload(); model.openHistory()
            runCurrent()
            assertEquals(0, opens)
            model.login(PERSONAL_GOOGLE_KEY); runCurrent()
            assertEquals(1, opens)
            assertEquals(PERSONAL_GOOGLE_KEY, session.attempts.single().first)
            session.emit(authorized); runCurrent()
            assertNull(model.state.value.uid)
            assertTrue(repository.reads.isEmpty())
            session.attempts.single().second.complete(authorized); runCurrent()
            assertEquals(authorized.uid, model.state.value.uid)
            assertEquals(repository.rows(authorized.uid), model.state.value.tasks)
            model.signOut()
            assertTrue(model.state.value.tasks.isEmpty())
        } finally { Dispatchers.resetMain() }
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
            assertNull(model.state.value.uid)
            model.signOut()
            // Unaccepted raw notifications do not authorize the model to sign out a process lease.
            assertEquals(accountA, session.current())
            assertEquals(0, session.signouts)
            session.emit(null) // emulate provider cleanup of an unaccepted late SDK result
            assertTrue(repository.reads.isEmpty())
            model.login("A"); runCurrent()
            session.emit(accountB)
            session.attempts.last().second.complete(accountB); runCurrent()
            assertNull(model.state.value.uid)
            assertTrue(repository.reads.isEmpty())
            assertFalse(model.state.value.loading)
            model.signOut()
            assertEquals(accountB, session.current())
            assertEquals(0, session.signouts)
            session.emit(null)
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
            val freshIdentity = accountA.copy(lease = 3)
            session.emit(freshIdentity)
            fresh.complete(freshIdentity); runCurrent()
            assertEquals(accountA.uid, model.state.value.uid)
            assertEquals(3L, model.state.value.sessionLease)
            assertEquals(listOf(accountA.uid), repository.reads)
            model.signOut()
        } finally { Dispatchers.resetMain() }
    }

    @Test fun anotherLiveModelCannotReuseOldSameUidLeaseOrRevokeNewAcceptedLogin() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val session = FakeSession()
            lateinit var firstGate: SessionGate
            lateinit var secondGate: SessionGate
            val first = TaskifyViewModel(ClientProfile.EMULATOR) { gate ->
                firstGate = gate; ClientBackend(session, FakeRepository(gate, session))
            }
            val second = TaskifyViewModel(ClientProfile.EMULATOR) { gate ->
                secondGate = gate; ClientBackend(session, FakeRepository(gate, session))
            }
            first.login("A"); runCurrent()
            session.emit(accountA); session.attempts.single().second.complete(accountA); runCurrent()
            val old = checkNotNull(firstGate.current())
            assertEquals(accountA.uid, first.state.value.uid)
            assertNull(second.state.value.uid)
            assertEquals(0, session.signouts)
            // Simulate a coalesced same-UID re-login from a second live window, without a null callback.
            second.login("A"); runCurrent()
            val replacement = accountA.copy(lease = 3)
            session.emit(replacement)
            session.attempts.last().second.complete(replacement); runCurrent()
            assertFalse(firstGate.accepts(old, replacement))
            assertNull(first.state.value.uid)
            assertTrue(first.state.value.tasks.isEmpty())
            assertEquals(replacement.uid, second.state.value.uid)
            assertEquals(replacement.lease, second.state.value.sessionLease)
            assertTrue(secondGate.accepts(checkNotNull(secondGate.current()), replacement))
            assertEquals(replacement, session.current())
            assertEquals(0, session.signouts)
            second.signOut()
            assertNull(session.current())
        } finally { Dispatchers.resetMain() }
    }

    @Test fun newModelClaimsSingleWritableLeaseAndOldSignoutCannotRevokeIt() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val session = FakeSession()
            lateinit var oldGate: SessionGate
            lateinit var oldRepository: FakeRepository
            val first = TaskifyViewModel(ClientProfile.EMULATOR) { gate ->
                oldGate = gate
                oldRepository = FakeRepository(gate, session)
                ClientBackend(session, oldRepository)
            }
            first.login("A"); runCurrent()
            session.emit(accountA); session.attempts.single().second.complete(accountA); runCurrent()
            val original = checkNotNull(oldGate.current())
            // A native gateway can queue a notification; the old button may still look signed in.
            val newer = accountA.copy(lease = 10)
            session.setWithoutNotify(newer)
            first.create("Stale write must not run", ""); first.signOut(); runCurrent()
            assertEquals(0, oldRepository.creates)
            assertEquals(0, session.signouts)
            assertEquals(newer, session.current())
            assertNull(first.state.value.uid)
            assertFalse(oldGate.accepts(original, newer))

            lateinit var secondGate: SessionGate
            val second = TaskifyViewModel(ClientProfile.EMULATOR) { gate ->
                secondGate = gate; ClientBackend(session, FakeRepository(gate, session))
            }
            runCurrent()
            val claimed = checkNotNull(session.current())
            assertEquals(newer.uid, claimed.uid)
            assertNotEquals(newer.lease, claimed.lease)
            assertEquals(claimed.lease, second.state.value.sessionLease)
            val secondTicket = checkNotNull(secondGate.current())
            // Attach another model while the second one remains alive; only the new lease can write.
            lateinit var latestGate: SessionGate
            val latest = TaskifyViewModel(ClientProfile.EMULATOR) { gate ->
                latestGate = gate; ClientBackend(session, FakeRepository(gate, session))
            }
            runCurrent()
            val finalLease = checkNotNull(session.current())
            assertNotEquals(claimed, finalLease)
            assertFalse(secondGate.accepts(secondTicket, finalLease))
            assertNull(second.state.value.uid)
            assertTrue(latestGate.accepts(checkNotNull(latestGate.current()), finalLease))
            latest.signOut()
            assertNull(session.current())
            assertEquals(1, session.signouts)
        } finally { Dispatchers.resetMain() }
    }

    @Test fun clearingViewModelInvalidatesOriginalGateButNotEstablishedProcessIdentity() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val store = ViewModelStore()
        try {
            val session = FakeSession()
            lateinit var originalGate: SessionGate
            val provider = ViewModelProvider.create(store, viewModelFactory {
                initializer { TaskifyViewModel(ClientProfile.EMULATOR) { gate ->
                    originalGate = gate
                    ClientBackend(session, FakeRepository(gate, session))
                } }
            })
            val model = provider[TaskifyViewModel::class]
            model.login("A"); runCurrent()
            session.emit(accountA); session.attempts.single().second.complete(accountA); runCurrent()
            val old = checkNotNull(originalGate.current())
            assertTrue(originalGate.accepts(old, accountA))
            store.clear()
            assertFalse(originalGate.accepts(old, accountA))
            assertEquals(accountA, session.current())
            assertNull(model.state.value.uid)
            assertTrue(model.state.value.tasks.isEmpty())
        } finally { store.clear(); Dispatchers.resetMain() }
    }

    @Test fun personalityRequiresMatchingConfirmedReadbackAndNeverReplaysOnReload() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val session = FakeSession()
            lateinit var repository: FakeRepository
            val model = TaskifyViewModel(ClientProfile.EMULATOR) { gate ->
                repository = FakeRepository(gate, session); ClientBackend(session, repository)
            }
            model.login("A"); runCurrent()
            session.emit(accountA); session.attempts.single().second.complete(accountA); runCurrent()
            assertNull(model.state.value.feedback)
            repository.suppressCreatedRow = true
            model.create("Changed remotely before readback", ""); runCurrent()
            assertNull(model.state.value.feedback)
            assertFalse(model.state.value.confirmed)
            assertEquals(R.string.operation_superseded, model.state.value.error)
            assertEquals(1L, model.state.value.formReset) // acknowledged write must not invite replay
            repository.watchers.last()(repository.rows(accountA.uid), null, false)
            assertEquals(R.string.operation_superseded, model.state.value.error)
            repository.suppressCreatedRow = false
            repository.failReadAfterCreate = true
            model.create("Acknowledged but read failed", ""); runCurrent()
            assertNull(model.state.value.feedback)
            assertNotNull(model.state.value.error)
            model.reload(); runCurrent()
            assertNull(model.state.value.feedback)
            assertTrue(model.state.value.confirmed)
            assertEquals(2L, model.state.value.formReset)
            // A successful retained write can also have been superseded before the recovery read.
            repository.suppressCreatedRow = true
            model.create("Acknowledged then superseded", ""); runCurrent()
            assertNotNull(model.state.value.error)
            model.reload(); runCurrent()
            assertFalse(model.state.value.confirmed)
            assertEquals(R.string.operation_superseded, model.state.value.error)
            assertNull(model.state.value.feedback)
            assertEquals(3L, model.state.value.formReset)
            repository.suppressCreatedRow = false
            repository.failReadAfterCreate = false
            repository.failBeforeCreateIdReturn = true
            model.create("Late create with unknown generated ID", ""); runCurrent()
            assertNotNull(model.state.value.error)
            model.reload(); runCurrent()
            assertNull(model.state.value.feedback)
            assertFalse(model.state.value.confirmed)
            assertEquals(R.string.operation_unverified, model.state.value.error)
            assertEquals(4L, model.state.value.formReset)
            repository.failBeforeCreateIdReturn = false
            model.create("One confirmed matching task", ""); runCurrent()
            val event = checkNotNull(model.state.value.feedback)
            assertEquals(TaskFeedbackKind.CREATED, event.kind)
            assertEquals(accountA.lease, event.lease)
            repository.watchers.last()(null, null, true)
            assertTrue(model.state.value.tasksStale)
            assertEquals(event, model.state.value.feedback) // historical receipt, not eligible UI feedback
            repository.watchers.last()(repository.rows(accountA.uid), null, false)
            assertFalse(model.state.value.tasksStale)
            assertEquals(event, model.state.value.feedback) // same operation, never a new receipt
            repository.watchers.last()(repository.rows(accountA.uid).filterNot { it.text == "One confirmed matching task" }, null, false)
            assertNull(model.state.value.feedback)
            assertFalse(model.state.value.confirmed)
            assertEquals(R.string.operation_superseded, model.state.value.error)
            model.create("Dismissed receipt", ""); runCurrent()
            val dismissed = checkNotNull(model.state.value.feedback)
            model.retireFeedback(accountB.lease, dismissed.operationId)
            model.retireFeedback(accountA.lease, dismissed.operationId - 1)
            assertEquals(dismissed, model.state.value.feedback)
            model.retireFeedback(dismissed.lease, dismissed.operationId)
            assertNull(model.state.value.feedback)
            assertFalse(model.state.value.confirmed)
            repository.watchers.last()(repository.rows(accountA.uid).filterNot { it.text == "Dismissed receipt" }, null, false)
            assertNull(model.state.value.error)
            assertNull(model.state.value.feedback)
            model.signOut()
            assertNull(model.state.value.feedback)
        } finally { Dispatchers.resetMain() }
    }

    @Test fun workloadPersonalityUsesConfirmedCountThresholds() {
        assertEquals(R.string.personality_empty, TaskPersonality.workload(0))
        assertEquals(R.string.personality_few, TaskPersonality.workload(1))
        assertEquals(R.string.personality_few, TaskPersonality.workload(3))
        assertEquals(R.string.personality_moderate, TaskPersonality.workload(4))
        assertEquals(R.string.personality_moderate, TaskPersonality.workload(7))
        assertEquals(R.string.personality_many, TaskPersonality.workload(8))
        assertThrows(IllegalArgumentException::class.java) { TaskPersonality.workload(-1) }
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
            val event = checkNotNull(model.state.value.feedback)
            assertEquals(TaskFeedbackKind.CREATED, event.kind)
            assertEquals(accountA.lease, event.lease)
            // A subsequent confirmed watch is not another operation or presentation receipt.
            watch(repository.rows(accountA.uid), null, false)
            assertEquals(event, model.state.value.feedback)
            model.reload(); runCurrent()
            assertNull(model.state.value.feedback)
            model.signOut()
            assertNull(model.state.value.feedback)
        } finally { Dispatchers.resetMain() }
    }
}
