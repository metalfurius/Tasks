package es.codeoverdose.taskify.emulator

data class SessionTicket(val generation: Long, val uid: String)

/** Generation fences stale async completions, including a second login to the same UID. */
class SessionGate {
    private var generation = 0L
    private var owner: String? = null
    @Synchronized fun change(uid: String?): SessionTicket? {
        generation += 1
        owner = uid
        return uid?.let { SessionTicket(generation, it) }
    }
    @Synchronized fun current(): SessionTicket? = owner?.let { SessionTicket(generation, it) }
    @Synchronized fun accepts(ticket: SessionTicket, authenticatedUid: String?): Boolean =
        ticket.generation == generation && ticket.uid == owner && owner == authenticatedUid
}
