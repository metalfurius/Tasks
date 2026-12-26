package es.codeoverdose.taskify.personal

import android.app.Activity
import android.content.Context
import es.codeoverdose.taskify.client.*
import es.codeoverdose.taskify.demo.*

/** This entire source set is absent from personalRelease. It exercises the real screen,
 * ViewModel and exact lazy transport gate with visibly synthetic, no-network data. */
internal object FlavorComposition {
    private var runtime: FixtureRuntime? = null
    fun obtain(context: Context): PersonalRuntime {
        check(!BuildConfig.PERSONAL_LIVE)
        val installed = InstalledIdentity.read(context)
        val config = PersonalConfiguration.fixture(installed).verify(installed)
        return runtime ?: FixtureRuntime(config, (context.applicationContext as PersonalApplication).reminders()).also { runtime = it }
    }
}

internal object FixtureProof {
    var opened = 0
    var chooserCalls = 0
    var taskFactories = 0
    var nextLoginIssue: ClientAuthIssue? = null
    var nextClearFails = false
    var nextInitialDue: TaskInstant? = null
}

private class FixtureRuntime(config: VerifiedPersonalConfiguration, reminders: ReminderController) : PersonalRuntime {
    init { check(config.value.mode == PersonalMode.FIXTURE) }
    private val owner = config.value.owner.firebaseUid
    private val session = FixtureSession(owner, reminders::revoked, reminders::accepted)
    private var repository: FixtureRepository? = null
    private var opened = false
    override val profile = ClientProfile.PERSONAL_FIXTURE
    override fun attach(activity: Activity) = Unit
    override fun detach(activity: Activity) = Unit
    override fun existing(gate: SessionGate): ClientBackend? = if (opened) backend(gate) else null
    override fun open(gate: SessionGate): ClientBackend {
        if (!opened) {
            opened = true
            FixtureProof.opened++
        }
        return backend(gate)
    }
    private fun backend(gate: SessionGate) = ClientBackend(session, GuardedLazyTasks(owner, session, gate) {
        FixtureProof.taskFactories++
        repository ?: FixtureRepository(owner).also { repository = it }
    })
}

private class FixtureSession(private val owner: String, private val onRevoked: (ClientIdentity) -> Unit, private val onClaimed: (ClientIdentity) -> Unit) : ClientSession {
    private var identity: ClientIdentity? = null
    private var epoch = 0L
    private var status = ClientAuthStatus()
    private val observers = mutableSetOf<(ClientIdentity?) -> Unit>()
    private val statusObservers = mutableSetOf<(ClientAuthStatus) -> Unit>()
    override fun current() = identity
    override fun claim(): ClientIdentity? = identity?.copy(lease = ++epoch)?.also { onClaimed(it); updateIdentity(it) }
    override fun observe(changed: (ClientIdentity?) -> Unit): ClientSubscription {
        observers.add(changed)
        changed(identity)
        return ClientSubscription { observers.remove(changed) }
    }
    override fun authStatus() = status
    override fun observeAuthStatus(changed: (ClientAuthStatus) -> Unit): ClientSubscription {
        statusObservers.add(changed)
        changed(status)
        return ClientSubscription { statusObservers.remove(changed) }
    }
    private fun updateStatus(next: ClientAuthStatus) {
        status = next
        statusObservers.toList().forEach { it(status) }
    }
    private fun updateIdentity(next: ClientIdentity?) {
        identity = next
        observers.toList().forEach { it(identity) }
    }
    override suspend fun login(key: String): ClientIdentity {
        check(key == PERSONAL_GOOGLE_KEY && status.canChoose && identity == null)
        FixtureProof.chooserCalls++
        updateStatus(ClientAuthStatus(ClientAuthPhase.SELECTING))
        FixtureProof.nextLoginIssue?.let {
            FixtureProof.nextLoginIssue = null
            updateStatus(ClientAuthStatus(ClientAuthPhase.READY, it))
            error("Synthetic credential refusal")
        }
        updateStatus(ClientAuthStatus(ClientAuthPhase.EXCHANGING))
        return ClientIdentity(owner, key, ++epoch).also {
            updateIdentity(it)
            updateStatus(ClientAuthStatus(ClientAuthPhase.SIGNED_IN))
        }
    }
    override fun signOut(expected: ClientIdentity) {
        if (identity != expected) return
        onRevoked(expected)
        updateIdentity(null)
        updateStatus(ClientAuthStatus(ClientAuthPhase.CLEARING))
        if (FixtureProof.nextClearFails) {
            FixtureProof.nextClearFails = false
            updateStatus(ClientAuthStatus(ClientAuthPhase.CLEANUP_FAILED, ClientAuthIssue.CREDENTIAL_CLEAR_FAILED))
        } else updateStatus(ClientAuthStatus())
    }
    override fun retryAuthCleanup(): Boolean {
        if (!status.canRetryCleanup || identity != null) return false
        updateStatus(ClientAuthStatus())
        return true
    }
}

private class FixtureRepository(private val owner: String) : ClientTaskRepository {
    private var serial = 0
    private var rows = listOf(TaskRecord("personal-fixture-1", "Tarea personal sintética", false, owner,
        1000.0, TaskInstant.now(), FixtureProof.nextInitialDue.also { FixtureProof.nextInitialDue = null }))
    private var history = emptyList<HistoryRecord>()
    private val watchers = mutableSetOf<(List<TaskRecord>?, Exception?, Boolean) -> Unit>()
    private val historyWatchers = mutableSetOf<(List<HistoryRecord>?, Exception?, Boolean) -> Unit>()
    private fun owner(ticket: SessionTicket) { check(ticket.uid == owner) }
    private fun update(action: String, text: String) {
        history = listOf(HistoryRecord("personal-history-" + ++serial, owner, action, text, TaskInstant.now())) + history
        watchers.toList().forEach { it(rows, null, false) }
        historyWatchers.toList().forEach { it(history, null, false) }
    }
    override fun hasRecovery(ticket: SessionTicket): Boolean { owner(ticket); return false }
    override fun recover(ticket: SessionTicket): Boolean { owner(ticket); return false }
    override suspend fun list(ticket: SessionTicket): List<TaskRecord> { owner(ticket); return rows }
    override fun watch(ticket: SessionTicket, changed: (List<TaskRecord>?, Exception?, Boolean) -> Unit): ClientSubscription {
        owner(ticket); watchers.add(changed); return ClientSubscription { watchers.remove(changed) }
    }
    override suspend fun listHistory(ticket: SessionTicket, cutoff: TaskInstant): List<HistoryRecord> {
        owner(ticket); return history
    }
    override fun watchHistory(ticket: SessionTicket, cutoff: TaskInstant, changed: (List<HistoryRecord>?, Exception?, Boolean) -> Unit): ClientSubscription {
        owner(ticket); historyWatchers.add(changed); return ClientSubscription { historyWatchers.remove(changed) }
    }
    private class FixtureCursor(val source: Any, val ticket: SessionTicket, val window: HistoryWindow, val row: HistoryRecord) : HistoryCursor
    private fun fixtureSegment(ticket: SessionTicket, window: HistoryWindow, after: HistoryCursor?, limit: Int): HistorySegment {
        owner(ticket); require(validHistorySegmentLimit(limit))
        val sorted = history.filter { it.timestamp.seconds > window.cutoff.seconds ||
            it.timestamp.seconds == window.cutoff.seconds && it.timestamp.nanoseconds >= window.cutoff.nanoseconds }
            .sortedWith(compareByDescending<HistoryRecord> { it.timestamp.seconds }.thenByDescending { it.timestamp.nanoseconds }.thenByDescending { it.id })
        val start = if (after == null) 0 else {
            val cursor = after as? FixtureCursor ?: error("Unknown synthetic cursor")
            require(cursor.source === this && cursor.ticket == ticket && cursor.window == window)
            val index = sorted.indexOf(cursor.row); require(index >= 0); index + 1
        }
        val found = sorted.drop(start).take(limit + 1); val displayed = found.take(limit)
        val more = found.size > limit
        return HistorySegment(displayed, more, if (more) FixtureCursor(this, ticket, window, displayed.last()) else null)
    }
    override suspend fun readHistorySegment(ticket: SessionTicket, window: HistoryWindow, after: HistoryCursor?, limit: Int) =
        fixtureSegment(ticket, window, after, limit)
    override fun watchHistorySegment(ticket: SessionTicket, window: HistoryWindow, after: HistoryCursor?, limit: Int,
        changed: (HistorySegment?, Exception?, Boolean) -> Unit): ClientSubscription {
        val listener: (List<HistoryRecord>?, Exception?, Boolean) -> Unit = { _, error, stale ->
            if (error != null || stale) changed(null, error, stale) else try { changed(fixtureSegment(ticket, window, after, limit), null, false) }
            catch (failure: Exception) { changed(null, failure, false) }
        }
        owner(ticket); historyWatchers.add(listener)
        listener(history, null, false)
        return ClientSubscription { historyWatchers.remove(listener) }
    }
    override suspend fun create(ticket: SessionTicket, text: String, due: TaskInstant?): String {
        owner(ticket)
        val id = "personal-task-" + ++serial
        rows = TaskOperations.add(rows, owner, id, text, TaskInstant.now()).map { if (it.id == id) it.copy(dueDate = due) else it }
        update("Task created", text)
        return id
    }
    override suspend fun edit(ticket: SessionTicket, id: String, text: String, due: TaskInstant?, changeDue: Boolean) {
        owner(ticket)
        check(rows.any { it.id == id })
        rows = rows.map { if (it.id == id) it.copy(text = text.trim(), dueDate = if (changeDue) due else it.dueDate) else it }
        update("Task edited", text)
    }
    override suspend fun setCompleted(ticket: SessionTicket, id: String, completed: Boolean) {
        owner(ticket)
        rows = TaskOperations.setCompleted(rows, owner, id, completed)
        update(if (completed) "Task completed" else "Task marked incomplete", rows.single { it.id == id }.text)
    }
    override suspend fun reorder(ticket: SessionTicket, plan: PendingOrderPlan) {
        owner(ticket); plan.expected.verify(rows)
        rows = TaskOperations.owned(rows.map { row -> plan.updates[row.id]?.let { row.copy(order = it.toDouble()) } ?: row }, owner)
        watchers.toList().forEach { it(rows, null, false) }
    }
    override suspend fun delete(ticket: SessionTicket, id: String) {
        owner(ticket)
        val text = rows.single { it.id == id }.text
        rows = rows.filterNot { it.id == id }
        update("Task deleted", text)
    }
}
