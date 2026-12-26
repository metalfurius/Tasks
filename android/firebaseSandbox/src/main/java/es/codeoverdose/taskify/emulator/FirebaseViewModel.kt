package es.codeoverdose.taskify.emulator

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.ListenerRegistration
import es.codeoverdose.taskify.demo.TaskRecord
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class FirebaseUiState(
    val uid: String? = null, val account: String? = null, val tasks: List<TaskRecord> = emptyList(),
    val loaded: Boolean = false, val loading: Boolean = false, val saving: Boolean = false,
    val error: Int? = null, val confirmed: Boolean = false, val tasksStale: Boolean = false,
    val formReset: Long = 0, val deleteReset: Long = 0,
    val history: List<HistoryRecord> = emptyList(), val historyLoaded: Boolean = false,
    val historyLoading: Boolean = false, val historyError: Boolean = false, val historyStale: Boolean = false,
)

class FirebaseViewModel(application: Application) : AndroidViewModel(application) {
    private val mutableState = MutableStateFlow(FirebaseUiState())
    val state = mutableState.asStateFlow()
    private val gate = SessionGate()
    private var backend: EmulatorBackend? = null
    private var adapter: FirebaseTaskAdapter? = null
    private var listener: ListenerRegistration? = null
    private var authListener: FirebaseAuth.AuthStateListener? = null
    private var historyListener: ListenerRegistration? = null
    private var historyJob: Job? = null
    private var historyEpoch = 0L
    private var loadingJob: Job? = null
    private var subscriptionEpoch = 0L
    private var operationEpoch = 0L
    private var requestedEmail: String? = null
    private data class MutationRecovery(
        val ticket: SessionTicket,
        val onSaved: () -> Unit,
        val verifyAfter: ((List<TaskRecord>) -> Boolean)?,
    )
    private var recovery: MutationRecovery? = null
    init {
        try {
            val clients = EmulatorBackend.get(application)
            backend = clients
            adapter = FirebaseTaskAdapter(clients.auth, clients.db, gate, clients.writes)
            requestedEmail = clients.auth.currentUser?.email
            authListener = FirebaseAuth.AuthStateListener { auth ->
                val emailNow = auth.currentUser?.email
                if (emailNow != null && emailNow != requestedEmail) {
                    // A timed-out/cancelled sign-in must not select an unintended account later.
                    auth.signOut()
                    return@AuthStateListener
                }
                val ticket = gate.change(auth.currentUser?.uid)
                subscriptionEpoch += 1
                operationEpoch += 1
                recovery = null
                clearHistory()
                listener?.remove()
                listener = null
                loadingJob?.cancel()
                val email = auth.currentUser?.email
                val account = when (email) {
                    EmulatorBackend.email("A") -> "A"
                    EmulatorBackend.email("B") -> "B"
                    else -> null
                }
                mutableState.value = FirebaseUiState(uid = ticket?.uid, account = account, loading = ticket != null)
                if (ticket != null) reload(ticket)
            }.also { clients.auth.addAuthStateListener(it) }
        } catch (_: Exception) {
            mutableState.value = FirebaseUiState(error = R.string.auth_error)
        }
    }
    fun login(account: String) {
        val auth = backend?.auth ?: return
        val before = mutableState.value
        if (before.loading || before.saving || before.uid != null) return
        requestedEmail = EmulatorBackend.email(account)
        mutableState.value = FirebaseUiState(loading = true)
        viewModelScope.launch {
            try {
                auth.signInWithEmailAndPassword(EmulatorBackend.email(account), EmulatorBackend.TEST_PASSWORD).confirmed()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (auth.currentUser == null && requestedEmail == EmulatorBackend.email(account)) {
                    requestedEmail = null
                    mutableState.value = FirebaseUiState(error = R.string.auth_error)
                }
            }
        }
    }
    fun signOut() {
        requestedEmail = null
        recovery = null
        clearHistory()
        subscriptionEpoch += 1
        operationEpoch += 1
        gate.change(null)
        listener?.remove()
        listener = null
        loadingJob?.cancel()
        mutableState.value = FirebaseUiState()
        backend?.auth?.signOut()
    }
    private fun clearHistory() {
        historyEpoch += 1
        historyJob?.cancel()
        historyJob = null
        historyListener?.remove()
        historyListener = null
        mutableState.value = mutableState.value.copy(history = emptyList(), historyLoaded = false, historyLoading = false, historyError = false, historyStale = false)
    }
    fun closeHistory() = clearHistory()

    fun openHistory() {
        val ticket = gate.current() ?: return
        val clients = backend ?: return
        val repository = adapter ?: return
        if (!gate.accepts(ticket, clients.auth.currentUser?.uid)) return
        clearHistory()
        val request = historyEpoch
        val cutoff = TaskifyViews.cutoff()
        mutableState.value = mutableState.value.copy(historyLoading = true)
        historyJob = viewModelScope.launch {
            try {
                val rows = repository.listHistory(ticket, cutoff)
                if (!gate.accepts(ticket, clients.auth.currentUser?.uid) || request != historyEpoch) return@launch
                mutableState.value = mutableState.value.copy(history = rows, historyLoaded = true, historyLoading = false, historyError = false, historyStale = false)
                historyListener = repository.watchHistory(ticket, cutoff) { rows, error, stale ->
                    if (!gate.accepts(ticket, clients.auth.currentUser?.uid) || request != historyEpoch) return@watchHistory
                    mutableState.value = if (stale) {
                        mutableState.value.copy(historyStale = true)
                    } else if (error != null || rows == null) {
                        mutableState.value.copy(history = emptyList(), historyLoaded = false, historyLoading = false, historyError = true, historyStale = false)
                    } else {
                        mutableState.value.copy(history = rows, historyLoaded = true, historyLoading = false, historyError = false, historyStale = false)
                    }
                }
            } catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) {
                if (gate.accepts(ticket, clients.auth.currentUser?.uid) && request == historyEpoch) {
                    mutableState.value = mutableState.value.copy(history = emptyList(), historyLoaded = false, historyLoading = false, historyError = true, historyStale = false)
                }
            }
        }
    }

    fun reload() { gate.current()?.let(::reload) }
    private fun reload(ticket: SessionTicket) {
        val clients = backend ?: return
        val repository = adapter ?: return
        if (!gate.accepts(ticket, clients.auth.currentUser?.uid)) return
        listener?.remove()
        loadingJob?.cancel()
        subscriptionEpoch += 1
        operationEpoch += 1
        val watching = subscriptionEpoch
        val loading = operationEpoch
        mutableState.value = mutableState.value.copy(tasks = emptyList(), loaded = false, loading = true, error = null, confirmed = false, tasksStale = false)
        loadingJob = viewModelScope.launch {
            try {
                val tasks = repository.list(ticket)
                if (gate.accepts(ticket, clients.auth.currentUser?.uid) && loading == operationEpoch) {
                    val savedAfterDeadline = repository.recover(ticket)
                    val prior = recovery?.takeIf { it.ticket == ticket }
                    val presentation = RecoveryPresentation.choose(savedAfterDeadline, prior != null,
                        if (savedAfterDeadline) prior?.verifyAfter?.invoke(tasks) else null)
                    mutableState.value = mutableState.value.copy(tasks = tasks, loaded = true, loading = false,
                        error = when (presentation) {
                            RecoveryPresentation.SUPERSEDED -> R.string.order_changed_after
                            RecoveryPresentation.UNKNOWN_INTENT -> R.string.recovered_unknown
                            else -> null
                        },
                        confirmed = presentation == RecoveryPresentation.CONFIRMED, tasksStale = false)
                    if (savedAfterDeadline) prior?.onSaved?.invoke()
                    recovery = null
                    listener = repository.watch(ticket) { tasks, error, stale ->
                        if (!gate.accepts(ticket, clients.auth.currentUser?.uid) || watching != subscriptionEpoch || mutableState.value.saving) return@watch
                        mutableState.value = if (stale) {
                            mutableState.value.copy(tasksStale = true)
                        } else if (error != null || tasks == null) {
                            mutableState.value.copy(tasks = emptyList(), loaded = false, loading = false, error = R.string.load_error, confirmed = false, tasksStale = false)
                        } else {
                            mutableState.value.copy(tasks = tasks, loaded = true, loading = false,
                                error = mutableState.value.error?.takeIf { it == R.string.order_changed_after || it == R.string.recovered_unknown }, tasksStale = false)
                        }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                if (gate.accepts(ticket, clients.auth.currentUser?.uid) && loading == operationEpoch) {
                    mutableState.value = mutableState.value.copy(tasks = emptyList(), loaded = false, loading = false, error = R.string.load_error)
                }
            }
        }
    }
    private fun resetForm() { mutableState.value = mutableState.value.copy(formReset = mutableState.value.formReset + 1) }
    fun create(text: String, date: String) {
        try {
            require(text.trim().length in 3..500)
            val due = FirebaseTaskProjection.parseDue(date)
            mutate({ ticket, repository -> repository.create(ticket, text, due) }, ::resetForm)
        } catch (_: Exception) { invalid() }
    }
    fun edit(id: String, text: String, date: String, originalDate: String) {
        try {
            require(text.trim().length in 3..500)
            val changeDue = date != originalDate
            val due = if (changeDue) FirebaseTaskProjection.parseDue(date) else null
            mutate({ ticket, repository -> repository.edit(ticket, id, text, due, changeDue) }, ::resetForm)
        } catch (_: Exception) { invalid() }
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
            mutableState.value = mutableState.value.copy(error = R.string.order_conflict, confirmed = false)
            return
        }
        mutate({ ticket, repository -> repository.reorder(ticket, plan) }, verifyAfter = plan::matchesApplied)
    }
    fun setCompleted(id: String, completed: Boolean) = mutate({ ticket, repository -> repository.setCompleted(ticket, id, completed) })
    fun delete(id: String) = mutate({ ticket, repository -> repository.delete(ticket, id) }, onSaved = {
        mutableState.value = mutableState.value.copy(deleteReset = mutableState.value.deleteReset + 1)
    })
    private fun invalid() {
        mutableState.value = mutableState.value.copy(error = R.string.validation_error, confirmed = false)
    }
    private fun mutate(
        operation: suspend (SessionTicket, FirebaseTaskAdapter) -> Unit,
        onSaved: () -> Unit = {},
        verifyAfter: ((List<TaskRecord>) -> Boolean)? = null,
    ) {
        val ticket = gate.current() ?: return
        val clients = backend ?: return
        val repository = adapter ?: return
        val before = mutableState.value
        if (!before.loaded || before.loading || before.saving || before.tasksStale || !gate.accepts(ticket, clients.auth.currentUser?.uid)) return
        clearHistory()
        loadingJob?.cancel()
        operationEpoch += 1
        val operationId = operationEpoch
        mutableState.value = mutableState.value.copy(saving = true, error = null, confirmed = false)
        viewModelScope.launch {
            try {
                operation(ticket, repository)
                val tasks = repository.list(ticket)
                if (gate.accepts(ticket, clients.auth.currentUser?.uid) && operationId == operationEpoch) {
                    repository.recover(ticket)
                    val currentPlanMatches = verifyAfter?.invoke(tasks) != false
                    mutableState.value = mutableState.value.copy(tasks = tasks, loaded = true, loading = false, saving = false,
                        error = if (currentPlanMatches) null else R.string.order_changed_after,
                        confirmed = currentPlanMatches, tasksStale = false)
                    onSaved()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                if (gate.accepts(ticket, clients.auth.currentUser?.uid) && operationId == operationEpoch) {
                    val pendingResult = repository.hasRecovery(ticket)
                    recovery = if (pendingResult) MutationRecovery(ticket, onSaved, verifyAfter) else null
                    // No retry/replay: a timed-out write may have committed. Explicit reload is required.
                    subscriptionEpoch += 1
                    listener?.remove()
                    listener = null
                    mutableState.value = mutableState.value.copy(tasks = emptyList(), loaded = false, loading = false, saving = false, error = if (failure is OrderConflictException && !pendingResult) R.string.order_conflict else R.string.save_error,
                        confirmed = false, tasksStale = false)
                }
            }
        }
    }
    override fun onCleared() {
        clearHistory()
        listener?.remove()
        authListener?.let { backend?.auth?.removeAuthStateListener(it) }
    }
}
