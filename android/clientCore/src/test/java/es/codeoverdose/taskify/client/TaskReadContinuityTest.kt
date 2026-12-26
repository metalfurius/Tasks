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
import java.time.Instant

/** No new persistence: only successful server projections from this exact model ticket. */
@OptIn(ExperimentalCoroutinesApi::class)
class TaskReadContinuityTest {
    private class Session : ClientSession {
        var selected: ClientIdentity? = null
        private val observers = mutableListOf<(ClientIdentity?) -> Unit>()
        override fun current() = selected
        override fun claim() = selected?.copy(lease = selected!!.lease + 100)?.also(::emit)
        override fun observe(changed: (ClientIdentity?) -> Unit): ClientSubscription {
            observers += changed; changed(selected)
            return ClientSubscription { observers.remove(changed) }
        }
        fun emit(value: ClientIdentity?) { selected = value; observers.toList().forEach { it(value) } }
        override suspend fun login(key: String) = ClientIdentity("synthetic-" + key, key, 1).also(::emit)
        override fun signOut(expected: ClientIdentity) { if (selected == expected) emit(null) }
    }
    private class Rows : ClientTaskRepository {
        var rows = listOf(task("first", "synthetic-A"))
        var failure = false
        var held: CompletableDeferred<Unit>? = null
        var heldCreate: CompletableDeferred<Unit>? = null
        var postCommitFailure = false
        var recovering = false
        var writes = 0
        var reads = 0
        val observers = mutableListOf<(List<TaskRecord>?, Exception?, Boolean) -> Unit>()
        override fun hasRecovery(ticket: SessionTicket) = recovering
        override fun recover(ticket: SessionTicket) = recovering.also { recovering = false }
        override suspend fun list(ticket: SessionTicket): List<TaskRecord> {
            reads++; held?.await(); if (failure) error("Synthetic server unavailable")
            return rows.filter { it.userId == ticket.uid }
        }
        override fun watch(ticket: SessionTicket, changed: (List<TaskRecord>?, Exception?, Boolean) -> Unit): ClientSubscription {
            observers += changed; return ClientSubscription {}
        }
        override suspend fun listHistory(ticket: SessionTicket, cutoff: TaskInstant) = emptyList<HistoryRecord>()
        override fun watchHistory(ticket: SessionTicket, cutoff: TaskInstant, changed: (List<HistoryRecord>?, Exception?, Boolean) -> Unit) = ClientSubscription {}
        override suspend fun create(ticket: SessionTicket, text: String, due: TaskInstant?): String {
            writes++; heldCreate?.await(); rows = rows + task("new", ticket.uid).copy(text = text.trim(), dueDate = due)
            if (postCommitFailure) { recovering = true; failure = true }
            return "new"
        }
        override suspend fun edit(ticket: SessionTicket, id: String, text: String, due: TaskInstant?, changeDue: Boolean) { writes++ }
        override suspend fun setCompleted(ticket: SessionTicket, id: String, completed: Boolean) { writes++ }
        override suspend fun reorder(ticket: SessionTicket, plan: PendingOrderPlan) { writes++ }
        override suspend fun delete(ticket: SessionTicket, id: String) { writes++; rows = rows.filterNot { it.id == id } }
    }
    private class Reminders : ClientReminderHooks {
        var confirmations = 0; var invalidations = 0
        override fun loginStarted() = Unit
        override fun accepted(identity: ClientIdentity) = Unit
        override fun invalidate(identity: ClientIdentity) { invalidations++ }
        override fun confirmed(identity: ClientIdentity, dueDates: List<TaskInstant>) { confirmations++ }
        override fun revoked(identity: ClientIdentity?) = Unit
    }
    private data class Fixture(val model: TaskifyViewModel, val session: Session, val rows: Rows, val reminders: Reminders)
    private fun fixture(clock: () -> Instant = { Instant.parse("2026-12-26T12:00:00Z") }): Fixture {
        val session = Session(); val rows = Rows(); val reminders = Reminders()
        val model = TaskifyViewModel(ClientProfile.EMULATOR, reminderHooks = reminders, confirmationTime = clock) {
            ClientBackend(session, rows)
        }
        return Fixture(model, session, rows, reminders)
    }
    private fun assertRetained(model: TaskifyViewModel, old: List<TaskRecord>, stamp: Instant) {
        val value = model.state.value
        assertEquals(old, value.tasks); assertEquals(stamp, value.lastConfirmedAt)
        assertFalse(value.loaded); assertTrue(value.tasksStale); assertFalse(value.confirmed); assertNull(value.feedback)
    }
    private fun refuseAllWrites(model: TaskifyViewModel, rows: Rows) {
        val old = model.state.value.tasks
        model.create("Blocked new task", "")
        model.edit("first", "Blocked edit", "", "")
        model.setCompleted("first", true); model.setCompleted("first", false)
        model.delete("first"); model.movePending("first", 1, old, old.map { it.id }, "")
        assertEquals(0, rows.writes)
    }

    @Test fun reloadKeepsExactLastConfirmedRowsReadOnlyAcrossFailureAndFreshRetry() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            var clock = Instant.parse("2026-12-26T12:00:00Z")
            val f = fixture { clock }; f.model.login("A"); runCurrent()
            val prior = f.model.state.value.tasks; val stamp = checkNotNull(f.model.state.value.lastConfirmedAt)
            val held = CompletableDeferred<Unit>(); f.rows.held = held; f.rows.failure = true
            f.model.reload(); runCurrent()
            assertRetained(f.model, prior, stamp); assertTrue(f.model.state.value.loading)
            refuseAllWrites(f.model, f.rows); assertEquals(1, f.reminders.confirmations)
            held.complete(Unit); runCurrent()
            assertRetained(f.model, prior, stamp); assertFalse(f.model.state.value.loading)
            assertEquals(R.string.load_error, f.model.state.value.error)
            refuseAllWrites(f.model, f.rows); assertEquals(1, f.reminders.confirmations)
            f.rows.failure = false; f.rows.held = null
            f.rows.rows = listOf(task("replacement", "synthetic-A")); clock = clock.plusSeconds(30)
            f.model.reload(); runCurrent()
            assertTrue(f.model.state.value.loaded); assertFalse(f.model.state.value.tasksStale)
            assertEquals(f.rows.rows, f.model.state.value.tasks); assertEquals(clock, f.model.state.value.lastConfirmedAt)
            assertNull(f.model.state.value.feedback); assertEquals(0, f.rows.writes)
            f.model.signOut()
        } finally { Dispatchers.resetMain() }
    }

    @Test fun firstFailureHasNoSnapshotButConfirmedEmptyRemainsExplicitlyLastKnown() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val f = fixture(); f.rows.failure = true; f.model.login("A"); runCurrent()
            assertNull(f.model.state.value.lastConfirmedAt); assertFalse(f.model.state.value.loaded)
            assertFalse(f.model.state.value.tasksStale); assertTrue(f.model.state.value.tasks.isEmpty())
            f.rows.failure = false; f.rows.rows = emptyList(); f.model.reload(); runCurrent()
            assertTrue(f.model.state.value.loaded); val stamp = checkNotNull(f.model.state.value.lastConfirmedAt)
            f.rows.failure = true; f.model.reload(); runCurrent()
            assertRetained(f.model, emptyList(), stamp); assertEquals(R.string.load_error, f.model.state.value.error)
            f.model.signOut()
        } finally { Dispatchers.resetMain() }
    }

    @Test fun watchErrorAndCachedMetadataNeverReplaceLastServerRowsAndFreshWatchRecovers() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            var now = Instant.parse("2026-12-26T12:00:00Z")
            val f = fixture { now }; f.model.login("A"); runCurrent()
            val prior = f.model.state.value.tasks; val stamp = checkNotNull(f.model.state.value.lastConfirmedAt)
            val watch = f.rows.observers.last()
            watch(listOf(task("cached-optimistic", "synthetic-A")), null, true)
            assertEquals(prior, f.model.state.value.tasks); assertEquals(stamp, f.model.state.value.lastConfirmedAt)
            watch(null, IllegalStateException("Synthetic listener error"), false)
            assertRetained(f.model, prior, stamp); refuseAllWrites(f.model, f.rows)
            assertEquals(1, f.reminders.confirmations)
            watch(listOf(task("foreign", "synthetic-B")), null, false)
            assertRetained(f.model, prior, stamp)
            now = now.plusSeconds(5)
            val fresh = listOf(task("server", "synthetic-A")); watch(fresh, null, false)
            assertEquals(fresh, f.model.state.value.tasks); assertTrue(f.model.state.value.loaded)
            assertFalse(f.model.state.value.tasksStale); assertEquals(now, f.model.state.value.lastConfirmedAt)
            assertNull(f.model.state.value.feedback); f.model.signOut()
        } finally { Dispatchers.resetMain() }
    }

    @Test fun acknowledgedWriteReadFailureKeepsOldRowsAndBlocksReplayUntilExactRecovery() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val f = fixture(); f.model.login("A"); runCurrent()
            val old = f.model.state.value.tasks; val stamp = checkNotNull(f.model.state.value.lastConfirmedAt)
            f.rows.postCommitFailure = true; f.model.create("Acknowledged synthetic task", ""); runCurrent()
            assertEquals(1, f.rows.writes); assertRetained(f.model, old, stamp)
            assertEquals(R.string.save_error, f.model.state.value.error)
            assertEquals(0L, f.model.state.value.formReset)
            f.model.create("Do not replay", ""); f.model.reload(); runCurrent()
            assertEquals(1, f.rows.writes); assertEquals(0L, f.model.state.value.formReset)
            assertRetained(f.model, old, stamp)
            f.rows.failure = false; f.model.reload(); runCurrent()
            assertEquals(1, f.rows.writes); assertEquals(1L, f.model.state.value.formReset)
            assertEquals(1, f.model.state.value.tasks.count { it.id == "new" })
            assertTrue(f.model.state.value.loaded); assertFalse(f.model.state.value.tasksStale)
            assertNull(f.model.state.value.feedback)
            f.model.signOut()
        } finally { Dispatchers.resetMain() }
    }

    @Test fun snapshotDoesNotCrossSameUidNewLeaseLogoutOrColdModelAndLateCallbacks() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val store = ViewModelStore()
        try {
            val f = fixture(); f.model.login("A"); runCurrent()
            val stale = f.rows.observers.last(); val prior = f.model.state.value.tasks
            val replacement = checkNotNull(f.session.current()).copy(lease = 2)
            f.session.emit(replacement); runCurrent()
            assertNull(f.model.state.value.uid); assertTrue(f.model.state.value.tasks.isEmpty())
            assertNull(f.model.state.value.lastConfirmedAt)
            stale(prior, null, false)
            assertTrue(f.model.state.value.tasks.isEmpty()); assertNull(f.model.state.value.lastConfirmedAt)
            f.session.emit(null); f.rows.failure = true; f.model.login("A"); runCurrent()
            assertNull(f.model.state.value.lastConfirmedAt); assertTrue(f.model.state.value.tasks.isEmpty())
            f.model.signOut()
            val provider = ViewModelProvider.create(store, viewModelFactory { initializer {
                TaskifyViewModel(ClientProfile.EMULATOR) { ClientBackend(f.session, f.rows) }
            } })
            val cold = provider[TaskifyViewModel::class]
            assertNotEquals(f.model.saveableSessionNamespace, cold.saveableSessionNamespace)
            cold.login("A"); runCurrent(); assertNull(cold.state.value.lastConfirmedAt)
            f.rows.failure = false; cold.reload(); runCurrent(); assertNotNull(cold.state.value.lastConfirmedAt)
            store.clear(); assertNull(cold.state.value.lastConfirmedAt); assertTrue(cold.state.value.tasks.isEmpty())
        } finally { store.clear(); Dispatchers.resetMain() }
    }

    @Test fun oneTurnStaleThenFreshInvalidatesOldDestructiveConfirmationAtAdmission() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val f = fixture(); f.model.login("A"); runCurrent()
            val oldEpoch = f.model.state.value.readInvalidationEpoch
            val watch = f.rows.observers.last(); val fresh = f.model.state.value.tasks
            watch(fresh, null, true); watch(fresh, null, false) // No intermediate UI frame.
            assertTrue(f.model.state.value.loaded); assertFalse(f.model.state.value.tasksStale)
            assertTrue(f.model.state.value.readInvalidationEpoch > oldEpoch)
            f.model.delete("first", oldEpoch); runCurrent()
            assertEquals(0, f.rows.writes); assertEquals(fresh, f.model.state.value.tasks)
            f.model.delete("first", f.model.state.value.readInvalidationEpoch); runCurrent()
            assertEquals(1, f.rows.writes); assertTrue(f.model.state.value.tasks.isEmpty())
            f.model.signOut()
        } finally { Dispatchers.resetMain() }
    }

    @Test fun queuedRetryCannotPreemptAnActiveMutationOrItsExactAcknowledgment() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val f = fixture(); f.model.login("A"); runCurrent()
            val latch = CompletableDeferred<Unit>(); f.rows.heldCreate = latch
            f.model.create("One uninterrupted write", ""); runCurrent()
            assertTrue(f.model.state.value.saving); val reads = f.rows.reads
            f.model.reload(); runCurrent()
            assertTrue(f.model.state.value.saving); assertEquals(reads, f.rows.reads)
            assertEquals(1, f.rows.writes); assertEquals(0L, f.model.state.value.formReset)
            latch.complete(Unit); runCurrent()
            assertTrue(f.model.state.value.loaded); assertFalse(f.model.state.value.saving)
            assertEquals(1L, f.model.state.value.formReset); assertEquals(1, f.rows.writes)
            assertEquals(TaskFeedbackKind.CREATED, f.model.state.value.feedback?.kind)
            f.model.signOut()
        } finally { Dispatchers.resetMain() }
    }

    @Test fun confirmedSnapshotCopiesRowsAndWallTimeIsDisplayOnly() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            var now = Instant.parse("2026-12-26T12:00:00Z")
            val f = fixture { now }; val original = mutableListOf(task("literal", "synthetic-A"))
            f.rows.rows = original; f.model.login("A"); runCurrent()
            val saved = f.model.state.value.tasks.toList(); original.clear()
            now = now.minusSeconds(3600); f.rows.failure = true; f.model.reload(); runCurrent()
            assertRetained(f.model, saved, Instant.parse("2026-12-26T12:00:00Z"))
            assertFalse(f.model.state.value.loaded); f.model.signOut()
        } finally { Dispatchers.resetMain() }
    }

    companion object {
        private fun task(id: String, owner: String) = TaskRecord(id, "Literal <b> " + id, false, owner, 1.0,
            TaskInstant(1, 17), TaskInstant(1_900_000_000, 123456789))
    }
}
