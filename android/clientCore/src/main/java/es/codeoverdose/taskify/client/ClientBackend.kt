package es.codeoverdose.taskify.client

import es.codeoverdose.taskify.demo.TaskInstant
import es.codeoverdose.taskify.demo.TaskRecord

/** The core accepts authenticated identity and confirmed projections, not SDK objects or endpoints. */
data class ClientIdentity(val uid: String, val loginKey: String, val lease: Long) {
    init { require(uid.isNotBlank() && loginKey.isNotBlank() && lease > 0) }
}
fun interface ClientSubscription { fun close() }

interface ClientSession {
    fun current(): ClientIdentity?
    /** Deliver identity changes on the UI thread; late notifications must not be trusted as a new request result. */
    fun observe(changed: (ClientIdentity?) -> Unit): ClientSubscription
    /** Return the exact confirmed UID and fresh process lease for this request. The gateway owns
     * cancellation and late SDK cleanup for its own attempt, never revoking a newer accepted lease. */
    suspend fun login(key: String): ClientIdentity
    /** Immediately revoke local identity. A future provider port must also clear its credential state. */
    fun signOut()
}

/** Every operation is scoped to the same UID/generation ticket, including late-write recovery. */
interface ClientTaskRepository {
    fun hasRecovery(ticket: SessionTicket): Boolean
    fun recover(ticket: SessionTicket): Boolean
    suspend fun list(ticket: SessionTicket): List<TaskRecord>
    fun watch(ticket: SessionTicket, changed: (List<TaskRecord>?, Exception?, Boolean) -> Unit): ClientSubscription
    suspend fun listHistory(ticket: SessionTicket, cutoff: TaskInstant): List<HistoryRecord>
    fun watchHistory(ticket: SessionTicket, cutoff: TaskInstant, changed: (List<HistoryRecord>?, Exception?, Boolean) -> Unit): ClientSubscription
    suspend fun create(ticket: SessionTicket, text: String, due: TaskInstant?): String
    suspend fun edit(ticket: SessionTicket, id: String, text: String, due: TaskInstant?, changeDue: Boolean = true)
    suspend fun setCompleted(ticket: SessionTicket, id: String, completed: Boolean)
    suspend fun reorder(ticket: SessionTicket, plan: PendingOrderPlan)
    suspend fun delete(ticket: SessionTicket, id: String)
}

data class ClientBackend(val session: ClientSession, val tasks: ClientTaskRepository)

/** No production-configured mode exists in this slice. */
enum class ClientProfile(val configured: Boolean) {
    EMULATOR(true),
    CANDIDATE_UNCONFIGURED(false),
}
