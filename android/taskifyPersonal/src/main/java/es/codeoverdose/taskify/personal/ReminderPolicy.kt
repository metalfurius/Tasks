package es.codeoverdose.taskify.personal

import es.codeoverdose.taskify.demo.TaskInstant
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.time.Instant
import java.time.ZoneId
import java.util.UUID

internal const val REMINDER_HORIZON = 24 * 60 * 60 * 1000L
private const val LATE_LIMIT = 2 * 60 * 60 * 1000L
private const val CLOCK_TOLERANCE = 2 * 60 * 1000L

internal data class ReminderClock(val wall: Long, val elapsed: Long, val boot: Int, val zone: ZoneId) {
    fun valid() = wall in 1..253402300799999L && elapsed >= 0 && boot >= 0
}
internal data class ReminderQuiet(val start: Int = 23 * 60, val end: Int = 7 * 60) {
    init { require(start in 0..1439 && end in 0..1439 && start != end) }
    fun contains(wall: Long, zone: ZoneId): Boolean {
        val time = Instant.ofEpochMilli(wall).atZone(zone).toLocalTime()
        val minute = time.hour * 60 + time.minute
        return if (start < end) minute in start until end else minute >= start || minute < end
    }
}
internal fun reminderToken(): String = UUID.randomUUID().toString()
private fun validToken(value: String) = value.matches(Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"))
internal data class ReminderGrant(val binding: String, val generation: String = reminderToken()) {
    init { require(binding.matches(Regex("[0-9a-f]{64}")) && validToken(generation)) }
}
internal data class ReminderPlan(
    val token: String, val generation: String, val due: Long,
    val confirmedWall: Long, val confirmedElapsed: Long, val boot: Int, val expiry: Long,
) {
    init {
        require(validToken(token) && validToken(generation))
        require(confirmedWall in 1..253402300799999L && confirmedElapsed >= 0 && boot >= 0)
        require(due > confirmedWall && due <= confirmedWall + REMINDER_HORIZON)
        require(expiry == minOf(due + LATE_LIMIT, confirmedWall + REMINDER_HORIZON))
    }
}
internal data class ReminderLedger(
    val quiet: ReminderQuiet = ReminderQuiet(), val grant: ReminderGrant? = null,
    val plan: ReminderPlan? = null, val consumedThrough: Long = 0,
) {
    init {
        require(consumedThrough in 0..253402300799999L)
        require(grant != null || plan == null && consumedThrough == 0L)
        require(plan == null || plan.generation == grant?.generation && plan.due > consumedThrough)
    }
}

internal object ReminderPolicy {
    // Firestore's fractional seconds are rounded UP (never an early reminder).
    fun dueMillis(due: TaskInstant): Long = due.seconds * 1000 + (due.nanoseconds.toLong() + 999_999) / 1_000_000

    fun choose(grant: ReminderGrant, confirmed: ReminderClock, now: ReminderClock,
        quiet: ReminderQuiet, dueDates: List<Long>, consumedThrough: Long): ReminderPlan? {
        if (!coherent(confirmed, now)) return null
        val due = dueDates.asSequence().filter { it > maxOf(confirmed.wall, now.wall, consumedThrough) }
            .filter { it <= confirmed.wall + REMINDER_HORIZON && !quiet.contains(it, now.zone) }
            .minOrNull() ?: return null
        return ReminderPlan(reminderToken(), grant.generation, due, confirmed.wall, confirmed.elapsed, confirmed.boot,
            minOf(due + LATE_LIMIT, confirmed.wall + REMINDER_HORIZON))
    }

    fun coherent(confirmed: ReminderClock, now: ReminderClock): Boolean {
        if (!confirmed.valid() || !now.valid() || confirmed.boot != now.boot ||
            now.wall < confirmed.wall || now.elapsed < confirmed.elapsed) return false
        val wallAge = now.wall - confirmed.wall
        val elapsedAge = now.elapsed - confirmed.elapsed
        return wallAge <= REMINDER_HORIZON && elapsedAge <= REMINDER_HORIZON &&
            kotlin.math.abs(wallAge - elapsedAge) <= CLOCK_TOLERANCE
    }

    fun eligible(plan: ReminderPlan, now: ReminderClock, quiet: ReminderQuiet): Boolean =
        coherent(ReminderClock(plan.confirmedWall, plan.confirmedElapsed, plan.boot, now.zone), now) &&
            now.wall in plan.due..plan.expiry &&
            now.elapsed - plan.confirmedElapsed in (plan.due - plan.confirmedWall)..(plan.expiry - plan.confirmedWall) &&
            !quiet.contains(now.wall, now.zone)

    fun withinHorizon(plan: ReminderPlan, now: ReminderClock): Boolean =
        coherent(ReminderClock(plan.confirmedWall, plan.confirmedElapsed, plan.boot, now.zone), now) &&
            now.wall <= plan.expiry && now.elapsed - plan.confirmedElapsed <= plan.expiry - plan.confirmedWall
}

/** Bounded fixed-schema binary ledger. The only task-derived value is an intended instant;
 * no title, identifier, owner subject, raw UID, count or credentials are persisted. */
internal object ReminderLedgerCodec {
    private const val MAGIC = 0x54305331
    const val MAX_BYTES = 1024
    fun encode(value: ReminderLedger): ByteArray = ByteArrayOutputStream().let { bytes ->
        DataOutputStream(bytes).use { out ->
            out.writeInt(MAGIC); out.writeInt(value.quiet.start); out.writeInt(value.quiet.end)
            out.writeByte(if (value.grant == null) 0 else 1)
            value.grant?.let { out.writeUTF(it.binding); out.writeUTF(it.generation) }
            out.writeLong(value.consumedThrough)
            out.writeByte(if (value.plan == null) 0 else 1)
            value.plan?.let {
                out.writeUTF(it.token); out.writeUTF(it.generation); out.writeLong(it.due)
                out.writeLong(it.confirmedWall); out.writeLong(it.confirmedElapsed); out.writeInt(it.boot); out.writeLong(it.expiry)
            }
        }
        bytes.toByteArray().also { require(it.size <= MAX_BYTES) }
    }
    fun decode(bytes: ByteArray): ReminderLedger {
        require(bytes.size in 1..MAX_BYTES)
        return DataInputStream(ByteArrayInputStream(bytes)).use { input ->
            require(input.readInt() == MAGIC)
            val quiet = ReminderQuiet(input.readInt(), input.readInt())
            fun present(): Boolean = when (input.readUnsignedByte()) { 0 -> false; 1 -> true; else -> error("Invalid ledger") }
            val grant = if (present()) ReminderGrant(input.readUTF(), input.readUTF()) else null
            val consumed = input.readLong()
            val plan = if (present()) ReminderPlan(input.readUTF(), input.readUTF(), input.readLong(),
                input.readLong(), input.readLong(), input.readInt(), input.readLong()) else null
            require(input.read() == -1)
            ReminderLedger(quiet, grant, plan, consumed)
        }
    }
}
