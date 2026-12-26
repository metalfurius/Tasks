package es.codeoverdose.taskify.client

import es.codeoverdose.taskify.demo.TaskInstant
import es.codeoverdose.taskify.demo.TaskRecord

/** The core accepts authenticated identity and confirmed projections, not SDK objects or endpoints. */
data class ClientIdentity(val uid: String, val loginKey: String, val lease: Long) {
    init { require(uid.isNotBlank() && loginKey.isNotBlank() && lease > 0) }
}
fun interface ClientSubscription { fun close() }

const val PERSONAL_GOOGLE_KEY = "google"

enum class ClientAuthPhase { READY, SELECTING, EXCHANGING, WAITING, CLEARING, CLEANUP_FAILED, SIGNED_IN }
enum class ClientAuthIssue {
    CANCELLED, NO_CREDENTIAL, PROVIDER_UNAVAILABLE, WRONG_ACCOUNT,
    INVALID_CREDENTIAL, AUTH_FAILED, AUTH_DEADLINE, SESSION_MISMATCH,
    LOCAL_SIGN_OUT_FAILED, CREDENTIAL_CLEAR_FAILED, PROCESS_UNAVAILABLE,
}
data class ClientAuthStatus(val phase: ClientAuthPhase = ClientAuthPhase.READY, val issue: ClientAuthIssue? = null) {
    val canChoose: Boolean get() = phase == ClientAuthPhase.READY
    val canRetryCleanup: Boolean get() = phase == ClientAuthPhase.CLEANUP_FAILED && issue != ClientAuthIssue.PROCESS_UNAVAILABLE
}

interface ClientSession {
    fun current(): ClientIdentity?
    /** Attach a new writable model by rotating an established process lease, without SDK login. */
    fun claim(): ClientIdentity?
    /** Deliver identity changes on the UI thread; late notifications must not be trusted as a new request result. */
    fun observe(changed: (ClientIdentity?) -> Unit): ClientSubscription
    /** Return the exact confirmed UID and fresh process lease for this request. The gateway owns
     * cancellation and late SDK cleanup for its own attempt, never revoking a newer accepted lease. */
    suspend fun login(key: String): ClientIdentity
    /** Revoke only the exact accepted lease. A future provider port also clears its credential state. */
    fun signOut(expected: ClientIdentity)
    /** Optional SDK-neutral presentation of the personal provider/credential state. */
    fun authStatus(): ClientAuthStatus = ClientAuthStatus()
    fun observeAuthStatus(changed: (ClientAuthStatus) -> Unit): ClientSubscription = ClientSubscription {}
    fun retryAuthCleanup(): Boolean = false
}

/** Every operation is scoped to the same UID/generation ticket, including late-write recovery. */
interface ClientTaskRepository {
    fun hasRecovery(ticket: SessionTicket): Boolean
    /** Consume the original retained write only after the exact confirmed task read. */
    fun recover(ticket: SessionTicket): Boolean
    suspend fun list(ticket: SessionTicket): List<TaskRecord>
    fun watch(ticket: SessionTicket, changed: (List<TaskRecord>?, Exception?, Boolean) -> Unit): ClientSubscription
    suspend fun listHistory(ticket: SessionTicket, cutoff: TaskInstant): List<HistoryRecord>
    fun watchHistory(ticket: SessionTicket, cutoff: TaskInstant, changed: (List<HistoryRecord>?, Exception?, Boolean) -> Unit): ClientSubscription
    // The actual product uses bounded ordered segments only. The older bounded methods above
    // remain direct compatibility probes; there is deliberately NO fallback to a full-list read.
    suspend fun readHistorySegment(ticket: SessionTicket, window: HistoryWindow, after: HistoryCursor?, limit: Int): HistorySegment =
        error("History segment transport unavailable")
    fun watchHistorySegment(ticket: SessionTicket, window: HistoryWindow, after: HistoryCursor?, limit: Int,
        changed: (HistorySegment?, Exception?, Boolean) -> Unit): ClientSubscription = error("History segment transport unavailable")
    suspend fun create(ticket: SessionTicket, text: String, due: TaskInstant?): String
    suspend fun edit(ticket: SessionTicket, id: String, text: String, due: TaskInstant?, changeDue: Boolean = true)
    suspend fun setCompleted(ticket: SessionTicket, id: String, completed: Boolean)
    suspend fun reorder(ticket: SessionTicket, plan: PendingOrderPlan)
    suspend fun delete(ticket: SessionTicket, id: String)
}

data class ClientBackend(val session: ClientSession, val tasks: ClientTaskRepository)

/** Personal profiles initialize a backend only on explicit sign-in, or attach to a
 * verified existing in-process identity without choosing a provider. */
enum class ClientProfile(val configured: Boolean, val personal: Boolean = false, val fixture: Boolean = false) {
    EMULATOR(true),
    CANDIDATE_UNCONFIGURED(false),
    PERSONAL_CONFIGURED(true, personal = true),
    PERSONAL_FIXTURE(true, personal = true, fixture = true),
    PERSONAL_CONFIGURATION_INVALID(false, personal = true),
}
