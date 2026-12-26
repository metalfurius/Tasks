package es.codeoverdose.taskify.client

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import es.codeoverdose.taskify.demo.TaskRecord
import es.codeoverdose.taskify.demo.TaskInstant
import es.codeoverdose.taskify.demo.MAX_DEMO_TASKS
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

data class TaskifyUiState(
    val uid: String? = null, val account: String? = null, val sessionLease: Long? = null, val tasks: List<TaskRecord> = emptyList(),
    val loaded: Boolean = false, val loading: Boolean = false, val saving: Boolean = false,
    val error: Int? = null, val confirmed: Boolean = false, val tasksStale: Boolean = false,
    val lastConfirmedAt: Instant? = null, val readInvalidationEpoch: Long = 0,
    val taskOverflowAtLeast: Int? = null,
    val authStatus: ClientAuthStatus = ClientAuthStatus(),
    val formReset: Long = 0, val deleteReset: Long = 0, val createRefusedReset: Long = 0,
    val feedback: TaskFeedback? = null,
    val history: List<HistoryRecord> = emptyList(), val historyLoaded: Boolean = false,
    val historyLoading: Boolean = false, val historyError: Boolean = false, val historyStale: Boolean = false,
    val historyCutoff: TaskInstant? = null, val historyLastConfirmedAt: Instant? = null,
    val historyOverflowAtLeast: Int? = null,
) {
    val taskCapacityFull: Boolean get() = uid != null && loaded && !loading && !saving && !tasksStale && tasks.size == MAX_DEMO_TASKS
    val canCreate: Boolean get() = uid != null && loaded && !loading && !saving && !tasksStale && tasks.size < MAX_DEMO_TASKS
    val historyCapacityFull: Boolean get() = historyLoaded && !historyLoading && !historyError && !historyStale && history.size == MAX_HISTORY_ITEMS
}

internal data class FeedbackMarker(val lease: Long, val operationId: Long, val freshnessEpoch: Long)

class TaskifyViewModel(
    val profile: ClientProfile,
    private val existingBackendFactory: ((SessionGate) -> ClientBackend?)? = null,
    private val reminderHooks: ClientReminderHooks? = null,
    private val confirmationTime: () -> Instant = Instant::now,
    private val backendFactory: (SessionGate) -> ClientBackend,
) : ViewModel() {
    // A UID and numeric SDK lease can repeat after process death. A retained VM
    // preserves this namespace across rotation, but a different VM/cold process
    // cannot consume an earlier owner's saved editor/delete/ACK composition.
    internal val saveableSessionNamespace = UUID.randomUUID().toString()
    private val mutableState = MutableStateFlow(TaskifyUiState())
    val state = mutableState.asStateFlow()
    private val gate = SessionGate()
    private var backend: ClientBackend? = null
    private var adapter: ClientTaskRepository? = null
    private var listener: ClientSubscription? = null
    private var authListener: ClientSubscription? = null
    private var authStatusListener: ClientSubscription? = null
    private var accountStatus = ClientAuthStatus()
    private var historyListener: ClientSubscription? = null
    private var historyJob: Job? = null
    private var historyEpoch = 0L
    private var loadingJob: Job? = null
    private var subscriptionEpoch = 0L
    private var operationEpoch = 0L
    // Accepted stale metadata invalidates a tactile arm even if StateFlow
    // conflates stale→fresh before Compose sees an intermediate frame.
    private var feedbackFreshnessEpoch = 0L
    private var feedbackIssuedAtFreshness: Long? = null
    // Same-model presentation only, never disk/SDK cache or a restored identity.
    // A successful SERVER projection is retained against its exact local ticket.
    private data class ConfirmedSnapshot(val ticket: SessionTicket, val tasks: List<TaskRecord>, val at: Instant)
    private var lastConfirmed: ConfirmedSnapshot? = null
    private var acceptedIdentity: ClientIdentity? = null
    private var loginEpoch = 0L
    private var loginPending = false
    private var loginJob: Job? = null
    private data class MutationRecovery(
        val ticket: SessionTicket,
        val onSaved: () -> Unit,
        val verifyAfter: ((List<TaskRecord>) -> Boolean?)?,
        val supersededMessage: Int,
    )
    private var recovery: MutationRecovery? = null
    private data class FeedbackVerification(
        val operationId: Long, val verify: (List<TaskRecord>) -> Boolean?, val supersededMessage: Int,
    )
    private var feedbackVerification: FeedbackVerification? = null
    init {
        if (profile.configured) {
            try {
                // The real emulator retains its existing eager fixture backend. Personal
                // cold startup may only attach to an ALREADY INITIALIZED process backend;
                // the creation factory is never evaluated before explicit Google sign-in.
                val clients = if (profile.personal) existingBackendFactory?.invoke(gate) else backendFactory(gate)
                if (clients != null) attachBackend(clients)
            } catch (_: Exception) {
                discardBackend()
            }
        }
        // Unconfigured candidate / invalid deployment never evaluate either factory.
    }

    private fun attachBackend(clients: ClientBackend) {
        backend = clients
        adapter = clients.tasks
        authListener?.close()
        authStatusListener?.close()
        if (profile.personal) {
            accountStatus = clients.session.authStatus()
            authStatusListener = clients.session.observeAuthStatus { status ->
                if (backend !== clients) return@observeAuthStatus
                accountStatus = status
                mutableState.value = mutableState.value.copy(authStatus = status)
            }
        }
        // Only a gateway-provided, already established process identity may survive reopening.
        acceptedIdentity = clients.session.claim()
        publishIdentity(acceptedIdentity)
        authListener = clients.session.observe { identity ->
            if (backend !== clients || identity != clients.session.current()) return@observe
            if (identity == acceptedIdentity) return@observe
            // Raw provider/Auth notifications are not proof of a newly accepted login.
            if (loginPending) return@observe
            // Another valid window may own a newly accepted lease. Clear local view/ticket,
            // never globally sign out in response to somebody else's callback.
            val previous = acceptedIdentity
            acceptedIdentity = null
            if (identity == null && previous != null) reminder { revoked(previous) }
            publishIdentity(null)
        }
    }

    private fun validateTasks(ticket: SessionTicket, tasks: List<TaskRecord>) {
        check(gate.accepts(ticket, backend?.session?.current()))
        require(tasks.all { it.userId == ticket.uid } && tasks.map { it.id }.toSet().size == tasks.size)
        if (tasks.size > MAX_DEMO_TASKS) throw ConfirmedCapacityExceeded(CapacityKind.TASKS, tasks.size)
    }
    private fun rememberConfirmed(ticket: SessionTicket, tasks: List<TaskRecord>): ConfirmedSnapshot {
        validateTasks(ticket, tasks)
        return ConfirmedSnapshot(ticket, tasks.toList(), confirmationTime()).also { lastConfirmed = it }
    }
    private fun overflow(failure: Exception?, kind: CapacityKind): Int? =
        (failure as? ConfirmedCapacityExceeded)?.takeIf { it.kind == kind }?.atLeast

    private fun sameSessionSnapshot(ticket: SessionTicket): ConfirmedSnapshot? =
        lastConfirmed?.takeIf { it.ticket == ticket && gate.accepts(ticket, backend?.session?.current()) }

    /** Preserve only the last successful server view; loaded stays false so
     * recovery/editor/write gates are NOT unlocked by having read-only content. */
    private fun unavailableTasks(ticket: SessionTicket, loading: Boolean, error: Int?, overflowAtLeast: Int? = null) {
        val known = sameSessionSnapshot(ticket)
        feedbackFreshnessEpoch++
        mutableState.value = mutableState.value.copy(tasks = known?.tasks.orEmpty(),
            loaded = false, loading = loading, saving = false, error = error,
            confirmed = false, tasksStale = known != null, lastConfirmedAt = known?.at,
            readInvalidationEpoch = feedbackFreshnessEpoch, feedback = null,
            taskOverflowAtLeast = if (loading) mutableState.value.taskOverflowAtLeast else overflowAtLeast)
    }

    private fun discardBackend() {
        lastConfirmed = null
        acceptedIdentity?.let { identity -> reminder { revoked(identity) } }
        authListener?.close()
        authStatusListener?.close()
        listener?.close()
        loadingJob?.cancel()
        clearHistory()
        backend = null
        adapter = null
        acceptedIdentity = null
        gate.change(null)
        accountStatus = ClientAuthStatus()
        mutableState.value = TaskifyUiState(error =
            if (profile.personal) R.string.personal_connection_error else R.string.auth_error)
    }

    private fun publishIdentity(identity: ClientIdentity?) {
        lastConfirmed = null
        val ticket = gate.change(identity)
        if (identity != null) reminder { accepted(identity) }
        subscriptionEpoch += 1
        operationEpoch += 1
        recovery = null
        feedbackVerification = null
        clearHistory()
        listener?.close()
        listener = null
        loadingJob?.cancel()
        mutableState.value = TaskifyUiState(uid = ticket?.uid, account = identity?.loginKey,
            sessionLease = identity?.lease, loading = ticket != null || (profile.personal && loginPending),
            authStatus = accountStatus)
        if (ticket != null) reload(ticket)
    }
    fun login(account: String) {
        val before = mutableState.value
        if (!profile.configured || before.loading || before.saving || before.uid != null || loginPending) return
        if (profile.personal && (account != PERSONAL_GOOGLE_KEY || !before.authStatus.canChoose)) return
        if (!profile.personal && backend == null) return
        reminder { loginStarted() }
        val attempt = ++loginEpoch
        loginPending = true
        mutableState.value = TaskifyUiState(loading = true, authStatus = accountStatus)
        loginJob = viewModelScope.launch {
            try {
                // This is the only path that may create a cold personal SDK backend.
                // Validation/configuration exceptions leave no configured task view.
                if (backend == null && profile.personal) {
                    try { attachBackend(backendFactory(gate)) }
                    catch (failure: Exception) { discardBackend(); throw failure }
                }
                if (attempt != loginEpoch || !loginPending) return@launch
                val auth = checkNotNull(backend).session
                // A process may already have established an exact lease in another model
                // before this explicit request. Claiming it does NOT open the provider.
                if (acceptedIdentity != null) {
                    loginPending = false
                    return@launch
                }
                val identity = auth.login(account)
                if (attempt != loginEpoch || !loginPending) {
                    // Process gateway owns cleanup for its exact request, not an old model.
                    return@launch
                }
                check(identity.loginKey == account && identity == auth.current()) { "Unconfirmed identity" }
                loginPending = false
                acceptedIdentity = identity
                publishIdentity(identity)
            } catch (cancelled: CancellationException) {
                if (attempt == loginEpoch) {
                    loginPending = false
                    acceptedIdentity = null
                    publishIdentity(null)
                }
                throw cancelled
            } catch (_: Exception) {
                if (attempt == loginEpoch) {
                    loginPending = false
                    acceptedIdentity = null
                    if (profile.personal && backend == null) {
                        discardBackend()
                    } else {
                        if (profile.personal) accountStatus = backend?.session?.authStatus() ?: accountStatus
                        if (backend?.session?.current() == null && (accountStatus.issue == ClientAuthIssue.WRONG_ACCOUNT || accountStatus.issue == ClientAuthIssue.SESSION_MISMATCH)) reminder { revoked(null) }
                        publishIdentity(null)
                        // Specific provider/cancellation/cleanup status has truthful copy in
                        // the personal UI; the emulator's test-account error must not leak.
                        if (!profile.personal || accountStatus.issue == null && accountStatus.phase == ClientAuthPhase.READY) {
                            mutableState.value = mutableState.value.copy(error =
                                if (profile.personal) R.string.personal_auth_error else R.string.auth_error)
                        }
                    }
                }
            }
        }
    }

    fun retryAuthCleanup() {
        if (!profile.personal || mutableState.value.uid != null || loginPending || !accountStatus.canRetryCleanup) return
        val auth = backend?.session ?: return
        auth.retryAuthCleanup()
        accountStatus = auth.authStatus()
        mutableState.value = mutableState.value.copy(authStatus = accountStatus, error = null)
    }

    fun signOut() {
        val lease = acceptedIdentity
        if (lease != null && lease == backend?.session?.current()) reminder { revoked(lease) }
        loginEpoch += 1
        loginPending = false
        loginJob?.cancel()
        loginJob = null
        acceptedIdentity = null
        publishIdentity(null)
        // A queued callback can leave a stale sign-out button visible. Never revoke a newer lease.
        if (lease != null) backend?.session?.signOut(lease)
        if (profile.personal) {
            accountStatus = backend?.session?.authStatus() ?: accountStatus
            mutableState.value = mutableState.value.copy(authStatus = accountStatus)
        }
    }
    private fun endHistoryRequest() {
        historyEpoch += 1
        historyJob?.cancel()
        historyJob = null
        historyListener?.close()
        historyListener = null
    }
    private fun clearHistory() {
        endHistoryRequest()
        mutableState.value = mutableState.value.copy(history = emptyList(), historyLoaded = false,
            historyLoading = false, historyError = false, historyStale = false, historyCutoff = null,
            historyLastConfirmedAt = null, historyOverflowAtLeast = null)
    }
    fun closeHistory() = clearHistory()

    private fun historyConfirmed(ticket: SessionTicket, cutoff: TaskInstant, rows: List<HistoryRecord>): TaskifyUiState {
        require(rows.all { it.userId == ticket.uid && (it.timestamp.seconds > cutoff.seconds ||
            it.timestamp.seconds == cutoff.seconds && it.timestamp.nanoseconds >= cutoff.nanoseconds) })
        require(rows.map { it.id }.toSet().size == rows.size)
        if (rows.size > MAX_HISTORY_ITEMS) throw ConfirmedCapacityExceeded(CapacityKind.HISTORY, rows.size)
        return mutableState.value.copy(history = rows.toList(), historyLoaded = true, historyLoading = false,
            historyError = false, historyStale = false, historyLastConfirmedAt = confirmationTime(), historyOverflowAtLeast = null)
    }
    private fun historyUnavailable(failure: Exception?): TaskifyUiState {
        val before = mutableState.value
        val known = before.historyLastConfirmedAt != null
        return before.copy(history = if (known) before.history else emptyList(), historyLoaded = false,
            historyLoading = false, historyError = true, historyStale = known,
            historyOverflowAtLeast = overflow(failure, CapacityKind.HISTORY))
    }
    fun openHistory() {
        val ticket = gate.current() ?: return
        val clients = backend ?: return
        val repository = adapter ?: return
        if (!gate.accepts(ticket, clients.session.current()) || mutableState.value.historyLoading || mutableState.value.saving) return
        // The selected history browsing window belongs to this exact accepted model/ticket.
        // Retry keeps its original cutoff; leaving History, mutation or identity loss clears it.
        val before = mutableState.value
        val cutoff = before.historyCutoff ?: TaskifyViews.cutoff()
        endHistoryRequest()
        val request = historyEpoch
        mutableState.value = before.copy(historyCutoff = cutoff, historyLoading = true, historyLoaded = false,
            historyError = false, historyStale = before.historyLastConfirmedAt != null)
        historyJob = viewModelScope.launch {
            try {
                val rows = repository.listHistory(ticket, cutoff)
                if (!gate.accepts(ticket, clients.session.current()) || request != historyEpoch) return@launch
                mutableState.value = historyConfirmed(ticket, cutoff, rows)
                historyListener = repository.watchHistory(ticket, cutoff) { rows, error, stale ->
                    if (!gate.accepts(ticket, clients.session.current()) || request != historyEpoch) return@watchHistory
                    mutableState.value = if (stale) {
                        mutableState.value.copy(historyStale = true)
                    } else if (error != null || rows == null) {
                        historyUnavailable(error)
                    } else try {
                        historyConfirmed(ticket, cutoff, rows)
                    } catch (failure: Exception) {
                        historyUnavailable(failure)
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: Exception) {
                if (gate.accepts(ticket, clients.session.current()) && request == historyEpoch) {
                    mutableState.value = historyUnavailable(failure)
                }
            }
        }
    }

    fun reload() {
        // A queued Retry cannot cancel/preempt a mutation or discard its recovery
        // intent before the SDK Task has even been established.
        if (mutableState.value.saving || mutableState.value.loading) return
        gate.current()?.let(::reload)
    }
    private fun reminder(action: ClientReminderHooks.() -> Unit) {
        // Failure of local scheduling must not alter a confirmed account/task operation.
        reminderHooks?.let { runCatching { it.action() } }
    }
    private fun reminderInvalidate(ticket: SessionTicket) {
        acceptedIdentity?.takeIf { it.uid == ticket.uid && it.lease == ticket.lease }?.let {
            reminder { invalidate(it) }
        }
    }
    private fun reminderConfirmed(ticket: SessionTicket, tasks: List<TaskRecord>) {
        val identity = acceptedIdentity?.takeIf { it.uid == ticket.uid && it.lease == ticket.lease } ?: return
        if (!gate.accepts(ticket, backend?.session?.current()) || tasks.any { it.userId != identity.uid }) {
            reminder { invalidate(identity) }; return
        }
        reminder { confirmed(identity, tasks.filterNot { it.completed }.mapNotNull { it.dueDate }) }
    }
    private fun reload(ticket: SessionTicket) {
        val clients = backend ?: return
        val repository = adapter ?: return
        if (!gate.accepts(ticket, clients.session.current())) return
        reminderInvalidate(ticket)
        listener?.close()
        loadingJob?.cancel()
        subscriptionEpoch += 1
        operationEpoch += 1
        val watching = subscriptionEpoch
        val loading = operationEpoch
        feedbackVerification = null
        unavailableTasks(ticket, loading = true, error = null)
        loadingJob = viewModelScope.launch {
            try {
                val tasks = repository.list(ticket)
                if (gate.accepts(ticket, clients.session.current()) && loading == operationEpoch) {
                    validateTasks(ticket, tasks) // Do not consume a retained write on rejected capacity data.
                    val savedAfterDeadline = repository.recover(ticket)
                    val prior = recovery?.takeIf { it.ticket == ticket }
                    val matches = if (savedAfterDeadline) prior?.verifyAfter?.invoke(tasks) else null
                    // A create whose SDK deadline expired before returning its generated ID cannot
                    // verify the exact intent, even when its retained Task later succeeds.
                    val knownIntent = prior != null && (prior.verifyAfter == null || matches != null)
                    val presentation = RecoveryPresentation.choose(savedAfterDeadline, knownIntent, matches)
                    val snapshot = rememberConfirmed(ticket, tasks)
                    mutableState.value = mutableState.value.copy(tasks = snapshot.tasks, loaded = true, loading = false,
                        error = when (presentation) {
                            RecoveryPresentation.SUPERSEDED -> prior?.supersededMessage ?: R.string.operation_superseded
                            RecoveryPresentation.UNKNOWN_INTENT -> if (prior != null) R.string.operation_unverified else R.string.recovered_unknown
                            else -> null
                        },
                        confirmed = presentation == RecoveryPresentation.CONFIRMED, tasksStale = false, lastConfirmedAt = snapshot.at, taskOverflowAtLeast = null)
                    if (savedAfterDeadline) prior?.onSaved?.invoke()
                    recovery = null
                    reminderConfirmed(ticket, tasks)
                    listener = repository.watch(ticket) { tasks, error, stale ->
                        if (!gate.accepts(ticket, clients.session.current()) || watching != subscriptionEpoch || mutableState.value.saving) return@watch
                        val before = mutableState.value
                        if (stale || error != null || tasks == null) reminderInvalidate(ticket)
                        mutableState.value = if (stale) {
                            feedbackFreshnessEpoch += 1
                            // Keep an undisplayed exact ACK receipt through a transient metadata
                            // notification, but the UI must hide it while stale. Reverify on server data.
                            val known = sameSessionSnapshot(ticket)
                            before.copy(tasks = known?.tasks.orEmpty(), tasksStale = known != null,
                                lastConfirmedAt = known?.at, readInvalidationEpoch = feedbackFreshnessEpoch)
                        } else if (error != null || tasks == null) {
                            feedbackVerification = null
                            unavailableTasks(ticket, loading = false, error = R.string.load_error, overflowAtLeast = overflow(error, CapacityKind.TASKS))
                            mutableState.value
                        } else {
                            val snapshot = try { rememberConfirmed(ticket, tasks) } catch (failure: Exception) {
                                reminderInvalidate(ticket)
                                feedbackVerification = null
                                unavailableTasks(ticket, loading = false, error = R.string.load_error, overflowAtLeast = overflow(failure, CapacityKind.TASKS))
                                return@watch
                            }
                            reminderConfirmed(ticket, snapshot.tasks)
                            val guard = feedbackVerification?.takeIf { it.operationId == before.feedback?.operationId }
                            val matches = guard?.verify?.invoke(tasks)
                            val changed = guard != null && matches != true
                            if (changed) feedbackVerification = null
                            before.copy(tasks = snapshot.tasks, loaded = true, loading = false,
                                error = if (changed) {
                                    if (matches == false) guard?.supersededMessage ?: R.string.operation_superseded else R.string.operation_unverified
                                } else before.error?.takeIf { it == R.string.order_changed_after || it == R.string.recovered_unknown ||
                                    it == R.string.operation_superseded || it == R.string.operation_unverified },
                                confirmed = before.confirmed && !changed, tasksStale = false,
                                lastConfirmedAt = snapshot.at, taskOverflowAtLeast = null, feedback = if (changed) null else before.feedback)
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (gate.accepts(ticket, clients.session.current()) && loading == operationEpoch) {
                    reminderInvalidate(ticket)
                    unavailableTasks(ticket, loading = false, error = R.string.load_error, overflowAtLeast = overflow(failure, CapacityKind.TASKS))
                }
            }
        }
    }
    private fun resetForm() { mutableState.value = mutableState.value.copy(formReset = mutableState.value.formReset + 1) }
    fun create(text: String, date: String, zone: ZoneId = ZoneId.systemDefault()): Boolean {
        if (!mutableState.value.canCreate) return false
        return try {
            require(text.trim().length in 3..500)
            val due = TaskDatePolicy.parseDue(date, zone)
            var createdId: String? = null
            mutate({ ticket, repository -> createdId = repository.create(ticket, text, due) }, ::resetForm,
                feedbackKind = TaskFeedbackKind.CREATED, verifyAfter = { tasks ->
                    createdId?.let { id -> tasks.any { it.id == id && it.text == text.trim() && !it.completed && it.dueDate == due } }
                })
        } catch (_: Exception) { invalid(); false }
    }
    fun edit(id: String, text: String, date: String, originalDate: String, zone: ZoneId = ZoneId.systemDefault()): Boolean {
        return try {
            require(text.trim().length in 3..500)
            val changeDue = date != originalDate
            val due = if (changeDue) TaskDatePolicy.parseDue(date, zone) else null
            mutate({ ticket, repository -> repository.edit(ticket, id, text, due, changeDue) }, ::resetForm,
                feedbackKind = TaskFeedbackKind.EDITED, verifyAfter = { tasks ->
                    tasks.any { it.id == id && it.text == text.trim() && (!changeDue || it.dueDate == due) }
                })
        } catch (_: Exception) { invalid(); false }
    }
    fun movePending(id: String, direction: Int, visibleRecords: List<TaskRecord>, visibleIds: List<String>, search: String) {
        val before = mutableState.value
        val owner = before.uid ?: return
        if (!before.loaded || before.loading || before.saving || before.tasksStale) return
        val plan = try {
            // The user's click is bound to the displayed ordering, not a newer invisible snapshot.
            val visible = OrderSnapshot.capture(visibleRecords, owner)
            visible.verify(before.tasks)
            PendingOrderPlan.move(visible, visibleIds, id, direction, search)
        } catch (_: Exception) {
            mutableState.value = mutableState.value.copy(error = R.string.order_conflict, confirmed = false, feedback = null)
            return
        }
        mutate({ ticket, repository -> repository.reorder(ticket, plan) }, verifyAfter = plan::matchesApplied,
            feedbackKind = TaskFeedbackKind.REORDERED, supersededMessage = R.string.order_changed_after)
    }
    fun setCompleted(id: String, completed: Boolean) = mutate({ ticket, repository -> repository.setCompleted(ticket, id, completed) },
        feedbackKind = if (completed) TaskFeedbackKind.COMPLETED else TaskFeedbackKind.REOPENED,
        verifyAfter = { tasks -> tasks.any { it.id == id && it.completed == completed } })
    fun delete(id: String, expectedReadEpoch: Long? = null) {
        // An old dialog callback must not become valid again if stale→fresh is
        // conflated before Compose renders the intermediate unavailable state.
        if (expectedReadEpoch != null && expectedReadEpoch != mutableState.value.readInvalidationEpoch) return
        mutate({ ticket, repository -> repository.delete(ticket, id) }, onSaved = {
            mutableState.value = mutableState.value.copy(deleteReset = mutableState.value.deleteReset + 1)
        }, feedbackKind = TaskFeedbackKind.DELETED, verifyAfter = { tasks -> tasks.none { it.id == id } })
    }

    fun clearEditorValidation() {
        if (mutableState.value.error == R.string.validation_error) mutableState.value = mutableState.value.copy(error = null)
    }

    /** Read-only identifier of a currently accepted normal UI operation or its live receipt.
     * Used only to arm one tactile acknowledgment from a deliberate foreground action. */
    internal fun feedbackMarker(): FeedbackMarker? {
        val ticket = gate.current() ?: return null
        val clients = backend ?: return null
        val current = mutableState.value
        val operation = operationEpoch
        val freshness = feedbackFreshnessEpoch
        if (current.uid != ticket.uid || current.sessionLease != ticket.lease ||
            !gate.accepts(ticket, clients.session.current()) || mutableState.value != current ||
            operationEpoch != operation || feedbackFreshnessEpoch != freshness) return null
        val receipt = current.feedback
        val matchingReceipt = receipt != null && receipt.lease == ticket.lease && receipt.operationId == operation &&
            feedbackIssuedAtFreshness == freshness && current.loaded && current.confirmed && !current.loading && !current.saving && !current.tasksStale && current.error == null
        return if (current.saving || matchingReceipt) FeedbackMarker(ticket.lease, operation, freshness) else null
    }

    /** Check the exact live receipt and gateway lease again at the applied visual effect,
     * not an earlier Compose snapshot. No haptic, write or acknowledgment state here. */
    internal fun currentFeedback(receipt: TaskFeedback, armed: FeedbackMarker): Boolean =
        mutableState.value.feedback == receipt && !mutableState.value.saving &&
            armed.lease == receipt.lease && armed.operationId == receipt.operationId && feedbackMarker() == armed

    /** Retire only a receipt actually presented/dismissed by its still-accepted model lease. */
    fun retireFeedback(lease: Long, operationId: Long) {
        val ticket = gate.current() ?: return
        val clients = backend ?: return
        val before = mutableState.value
        val receipt = before.feedback ?: return
        if (ticket.lease != lease || before.sessionLease != lease || receipt.lease != lease ||
            receipt.operationId != operationId || !gate.accepts(ticket, clients.session.current())) return
        if (feedbackVerification?.operationId == operationId) feedbackVerification = null
        mutableState.value = before.copy(feedback = null, confirmed = false)
    }
    private fun invalid() {
        mutableState.value = mutableState.value.copy(error = R.string.validation_error, confirmed = false, feedback = null)
    }
    private fun mutate(
        operation: suspend (SessionTicket, ClientTaskRepository) -> Unit,
        onSaved: () -> Unit = {},
        verifyAfter: ((List<TaskRecord>) -> Boolean?)? = null,
        feedbackKind: TaskFeedbackKind? = null,
        supersededMessage: Int = R.string.operation_superseded,
    ): Boolean {
        val ticket = gate.current() ?: return false
        val clients = backend ?: return false
        val repository = adapter ?: return false
        val before = mutableState.value
        if (!before.loaded || before.loading || before.saving || before.tasksStale || !gate.accepts(ticket, clients.session.current())) return false
        if (feedbackKind == TaskFeedbackKind.CREATED && !before.canCreate) return false
        reminderInvalidate(ticket)
        clearHistory()
        loadingJob?.cancel()
        operationEpoch += 1
        val operationId = operationEpoch
        feedbackVerification = null
        feedbackIssuedAtFreshness = null
        mutableState.value = mutableState.value.copy(saving = true, error = null, confirmed = false, feedback = null)
        viewModelScope.launch {
            try {
                operation(ticket, repository)
                val tasks = repository.list(ticket)
                if (gate.accepts(ticket, clients.session.current()) && operationId == operationEpoch) {
                    validateTasks(ticket, tasks)
                    repository.recover(ticket)
                    val matches = verifyAfter?.invoke(tasks)
                    val confirmedCurrent = verifyAfter == null || matches == true
                    // A confirmed SDK write is consumed even if its result has since been superseded.
                    // Only a matching *current* read-back can claim success or present personality.
                    val snapshot = rememberConfirmed(ticket, tasks)
                    val event = feedbackKind?.takeIf { confirmedCurrent }?.let { TaskFeedback(operationId, ticket.lease, it) }
                    feedbackIssuedAtFreshness = event?.let { feedbackFreshnessEpoch }
                    feedbackVerification = if (event != null && verifyAfter != null) FeedbackVerification(operationId, verifyAfter, supersededMessage) else null
                    mutableState.value = mutableState.value.copy(tasks = snapshot.tasks, loaded = true, loading = false, saving = false,
                        error = if (confirmedCurrent) null else if (matches == false) supersededMessage else R.string.operation_unverified,
                        confirmed = confirmedCurrent, tasksStale = false, lastConfirmedAt = snapshot.at, taskOverflowAtLeast = null, feedback = event)
                    reminderConfirmed(ticket, tasks)
                    onSaved()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (gate.accepts(ticket, clients.session.current()) && operationId == operationEpoch) {
                    val pendingResult = repository.hasRecovery(ticket)
                    // CreateCapacityReached is issued only by the pre-write verified full owner
                    // read. A postcommit/ambiguous error must never be converted into a fresh denial.
                    if (!pendingResult && feedbackKind == TaskFeedbackKind.CREATED && failure is CreateCapacityReached) {
                        val snapshot = runCatching { rememberConfirmed(ticket, failure.confirmedTasks) }.getOrNull()
                        if (snapshot != null) {
                            recovery = null
                            mutableState.value = mutableState.value.copy(tasks = snapshot.tasks, loaded = true, loading = false,
                                saving = false, error = null, confirmed = false, tasksStale = false, lastConfirmedAt = snapshot.at,
                                taskOverflowAtLeast = null, feedback = null, createRefusedReset = mutableState.value.createRefusedReset + 1)
                            reminderConfirmed(ticket, snapshot.tasks)
                            return@launch
                        }
                    }
                    if (!pendingResult && feedbackKind == TaskFeedbackKind.CREATED && overflow(failure, CapacityKind.TASKS) != null) {
                        // A pre-write overflow definitively refused this create. Keep the unsent
                        // draft editable/cancellable, but never enable saves from historical rows.
                        mutableState.value = mutableState.value.copy(createRefusedReset = mutableState.value.createRefusedReset + 1)
                    }
                    recovery = if (pendingResult) MutationRecovery(ticket, onSaved, verifyAfter, supersededMessage) else null
                    // No retry/replay: a timed-out write may have committed. Explicit reload is required.
                    subscriptionEpoch += 1
                    listener?.close()
                    listener = null
                    unavailableTasks(ticket, loading = false,
                        error = if (failure is OrderConflictException && !pendingResult) R.string.order_conflict else R.string.save_error,
                        overflowAtLeast = overflow(failure, CapacityKind.TASKS))
                }
            }
        }
        return true
    }
    override fun onCleared() {
        lastConfirmed = null
        loginEpoch += 1
        loginPending = false
        loginJob?.cancel()
        loginJob = null
        acceptedIdentity = null
        gate.change(null)
        subscriptionEpoch += 1
        operationEpoch += 1
        recovery = null
        feedbackVerification = null
        loadingJob?.cancel()
        clearHistory()
        listener?.close()
        authListener?.close()
        authStatusListener?.close()
        mutableState.value = TaskifyUiState()
        // Scope cancellation is propagated to the gateway's own attempt. Never revoke an
        // established lease owned by another live model merely because this model was cleared.
    }
}
