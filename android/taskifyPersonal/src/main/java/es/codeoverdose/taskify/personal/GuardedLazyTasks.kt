package es.codeoverdose.taskify.personal

import es.codeoverdose.taskify.client.*
import es.codeoverdose.taskify.demo.TaskInstant
import es.codeoverdose.taskify.demo.TaskRecord

/** Never even obtain the transport before this model and the accepted owner share
 * the exact verified lease. The real transport independently checks Firebase raw UID. */
internal class GuardedLazyTasks(
    private val owner: String,
    private val session: ClientSession,
    private val gate: SessionGate,
    private val factory: () -> ClientTaskRepository,
) : ClientTaskRepository {
    private val delegate by lazy(factory)
    private fun repository(ticket: SessionTicket): ClientTaskRepository {
        val identity = session.current()
        check(identity?.uid == owner && identity.loginKey == PERSONAL_GOOGLE_KEY &&
            ticket.uid == owner && gate.accepts(ticket, identity)) { "Missing accepted personal session" }
        return delegate
    }
    override fun hasRecovery(ticket: SessionTicket) = repository(ticket).hasRecovery(ticket)
    override fun recover(ticket: SessionTicket) = repository(ticket).recover(ticket)
    override suspend fun list(ticket: SessionTicket) = repository(ticket).list(ticket)
    override fun watch(ticket: SessionTicket, changed: (List<TaskRecord>?, Exception?, Boolean) -> Unit) =
        repository(ticket).watch(ticket) { rows, error, stale ->
            if (gate.accepts(ticket, session.current())) changed(rows, error, stale)
        }
    override suspend fun listHistory(ticket: SessionTicket, cutoff: TaskInstant) = repository(ticket).listHistory(ticket, cutoff)
    override fun watchHistory(ticket: SessionTicket, cutoff: TaskInstant, changed: (List<HistoryRecord>?, Exception?, Boolean) -> Unit) =
        repository(ticket).watchHistory(ticket, cutoff) { rows, error, stale ->
            if (gate.accepts(ticket, session.current())) changed(rows, error, stale)
        }
    override suspend fun readHistorySegment(ticket: SessionTicket, window: HistoryWindow, after: HistoryCursor?, limit: Int): HistorySegment {
        val segment = repository(ticket).readHistorySegment(ticket, window, after, limit)
        repository(ticket) // check the accepted lease again after the suspended SDK read
        return segment
    }
    override fun watchHistorySegment(ticket: SessionTicket, window: HistoryWindow, after: HistoryCursor?, limit: Int,
        changed: (HistorySegment?, Exception?, Boolean) -> Unit) =
        repository(ticket).watchHistorySegment(ticket, window, after, limit) { segment, error, stale ->
            if (gate.accepts(ticket, session.current())) changed(segment, error, stale)
        }
    override suspend fun create(ticket: SessionTicket, text: String, due: TaskInstant?) = repository(ticket).create(ticket, text, due)
    override suspend fun edit(ticket: SessionTicket, id: String, text: String, due: TaskInstant?, changeDue: Boolean) =
        repository(ticket).edit(ticket, id, text, due, changeDue)
    override suspend fun setCompleted(ticket: SessionTicket, id: String, completed: Boolean) =
        repository(ticket).setCompleted(ticket, id, completed)
    override suspend fun reorder(ticket: SessionTicket, plan: PendingOrderPlan) = repository(ticket).reorder(ticket, plan)
    override suspend fun delete(ticket: SessionTicket, id: String) = repository(ticket).delete(ticket, id)
}
