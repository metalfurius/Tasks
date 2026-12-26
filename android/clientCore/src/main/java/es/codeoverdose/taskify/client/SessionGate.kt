package es.codeoverdose.taskify.client

data class SessionTicket(val generation: Long, val uid: String, val lease: Long)

/** Both local generation and gateway lease fence stale work, even when a UID logs in again. */
class SessionGate {
    private var generation = 0L
    private var owner: ClientIdentity? = null
    @Synchronized fun change(identity: ClientIdentity?): SessionTicket? {
        generation += 1
        owner = identity
        return identity?.let { SessionTicket(generation, it.uid, it.lease) }
    }
    @Synchronized fun current(): SessionTicket? = owner?.let { SessionTicket(generation, it.uid, it.lease) }
    @Synchronized fun accepts(ticket: SessionTicket, authenticated: ClientIdentity?): Boolean =
        ticket.generation == generation && ticket.uid == owner?.uid && ticket.lease == owner?.lease &&
            owner != null && owner == authenticated
}
