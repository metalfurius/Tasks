package es.codeoverdose.taskify.client

import es.codeoverdose.taskify.demo.TaskInstant
import kotlinx.coroutines.flow.StateFlow

/** Optional local-only observer of exact accepted server projections. No SDK or scheduling
 * dependency is introduced into this shared client. A new model's absence is not logout. */
interface ClientReminderHooks {
    fun loginStarted()
    fun accepted(identity: ClientIdentity)
    fun invalidate(identity: ClientIdentity)
    fun confirmed(identity: ClientIdentity, dueDates: List<TaskInstant>)
    fun revoked(identity: ClientIdentity?)
}

data class ClientReminderState(
    val enabled: Boolean = false, val canEnable: Boolean = false,
    val scheduled: Boolean = false, val preparing: Boolean = false, val blocked: Boolean = false, val failed: Boolean = false,
    val startMinute: Int = 23 * 60, val endMinute: Int = 7 * 60,
)

interface ClientReminderUi {
    val state: StateFlow<ClientReminderState>
    fun enable()
    fun disable()
    fun quietHours(startMinute: Int, endMinute: Int)
    fun systemSettings()
}
