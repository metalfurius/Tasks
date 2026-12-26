package es.codeoverdose.taskify.personal

import es.codeoverdose.taskify.demo.TaskInstant
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class ReminderPolicyTest {
    private val madrid = ZoneId.of("Europe/Madrid")
    private val grant = ReminderGrant("a".repeat(64))
    private fun clock(iso: String, elapsed: Long = 1000, boot: Int = 4) =
        ReminderClock(Instant.parse(iso).toEpochMilli(), elapsed, boot, madrid)
    private val quiet = ReminderQuiet(23 * 60, 7 * 60)
    private val anchor = clock("2026-12-26T08:00:00Z")

    @Test fun exactFutureHorizonAndGroupingNeverEarly() {
        assertEquals(1001L, ReminderPolicy.dueMillis(TaskInstant(1, 1)))
        assertEquals(1000L, ReminderPolicy.dueMillis(TaskInstant(1, 0)))
        val due = anchor.wall + 1000
        val plan = checkNotNull(ReminderPolicy.choose(grant, anchor, anchor, quiet,
            listOf(anchor.wall - 1, due + 1000, due, due, anchor.wall + REMINDER_HORIZON + 1), 0))
        assertEquals(due, plan.due)
        assertFalse(ReminderPolicy.eligible(plan, anchor, quiet))
        assertTrue(ReminderPolicy.eligible(plan, anchor.copy(wall = due, elapsed = anchor.elapsed + 1000), quiet))
        val late = plan.expiry + 1 - anchor.wall
        assertFalse(ReminderPolicy.eligible(plan, anchor.copy(wall = plan.expiry + 1, elapsed = anchor.elapsed + late), quiet))
        assertNull(ReminderPolicy.choose(grant, anchor, anchor, quiet, listOf(due, due), due))
        val far = checkNotNull(ReminderPolicy.choose(grant, anchor, anchor, quiet, listOf(anchor.wall + REMINDER_HORIZON), 0))
        assertEquals(anchor.wall + REMINDER_HORIZON, far.expiry)
    }

    @Test fun sameBootAndBothClocksAreMandatory() {
        val due = anchor.wall + 5000
        val plan = checkNotNull(ReminderPolicy.choose(grant, anchor, anchor, quiet, listOf(due), 0))
        val ready = anchor.copy(wall = due, elapsed = anchor.elapsed + 5000)
        assertFalse(ReminderPolicy.eligible(plan, ready.copy(elapsed = ready.elapsed - 1), quiet))
        val last = anchor.copy(wall = plan.expiry, elapsed = anchor.elapsed + plan.expiry - anchor.wall)
        assertTrue(ReminderPolicy.eligible(plan, last, quiet))
        assertFalse(ReminderPolicy.eligible(plan, last.copy(elapsed = last.elapsed + 1), quiet))
        assertFalse(ReminderPolicy.eligible(plan, ready.copy(boot = 5), quiet))
        assertFalse(ReminderPolicy.eligible(plan, ready.copy(boot = -1), quiet))
        assertFalse(ReminderPolicy.eligible(plan, ready.copy(elapsed = anchor.elapsed - 1), quiet))
        assertFalse(ReminderPolicy.eligible(plan, ready.copy(elapsed = ready.elapsed + 120_001), quiet))
        assertFalse(ReminderPolicy.eligible(plan, ready.copy(wall = anchor.wall - 1), quiet))
        assertFalse(ReminderPolicy.coherent(anchor, anchor.copy(wall = anchor.wall + REMINDER_HORIZON + 1, elapsed = anchor.elapsed + REMINDER_HORIZON + 1)))
    }

    @Test fun quietUsesCivilTimeIncludingBothDstOverlapOccurrences() {
        assertTrue(quiet.contains(Instant.parse("2026-12-26T22:00:00Z").toEpochMilli(), madrid))
        assertTrue(quiet.contains(Instant.parse("2026-12-27T05:59:59Z").toEpochMilli(), madrid))
        assertFalse(quiet.contains(Instant.parse("2026-12-27T06:00:00Z").toEpochMilli(), madrid))
        val overlap = ReminderQuiet(120, 180)
        assertTrue(overlap.contains(Instant.parse("2026-10-25T00:30:00Z").toEpochMilli(), madrid))
        assertTrue(overlap.contains(Instant.parse("2026-10-25T01:30:00Z").toEpochMilli(), madrid))
        assertFalse(overlap.contains(Instant.parse("2026-10-25T02:30:00Z").toEpochMilli(), madrid))
        assertFalse(overlap.contains(Instant.parse("2026-03-29T01:30:00Z").toEpochMilli(), madrid))
        assertThrows(IllegalArgumentException::class.java) { ReminderQuiet(0, 0) }
        val due = anchor.wall + 60_000
        val dayQuiet = ReminderQuiet(9 * 60, 10 * 60)
        assertNull(ReminderPolicy.choose(grant, anchor, anchor, dayQuiet, listOf(due), 0))
        val plan = checkNotNull(ReminderPolicy.choose(grant, anchor, anchor, quiet, listOf(due), 0))
        assertFalse(ReminderPolicy.eligible(plan, anchor.copy(wall = due, elapsed = anchor.elapsed + 60_000), dayQuiet))
    }

    @Test fun strictBoundedLedgerContainsOnlyTimingAndOpaqueCapability() {
        val due = anchor.wall + 1000
        val plan = checkNotNull(ReminderPolicy.choose(grant, anchor, anchor, quiet, listOf(due), 0))
        val ledger = ReminderLedger(quiet, grant, plan)
        val raw = ReminderLedgerCodec.encode(ledger)
        assertEquals(ledger, ReminderLedgerCodec.decode(raw))
        assertTrue(raw.size < 512)
        assertEquals(ReminderLedger(), ReminderLedgerCodec.decode(ReminderLedgerCodec.encode(ReminderLedger())))
        assertThrows(Exception::class.java) { ReminderLedgerCodec.decode(raw + byteArrayOf(0)) }
        assertThrows(Exception::class.java) { ReminderLedgerCodec.decode(raw.copyOf(raw.size - 1)) }
        assertThrows(Exception::class.java) { ReminderLedgerCodec.decode(ByteArray(1025)) }
        assertThrows(Exception::class.java) { ReminderLedgerCodec.decode(raw.copyOf().also { it[0] = 0 }) }
        assertThrows(IllegalArgumentException::class.java) { ledger.copy(consumedThrough = due) }
        assertThrows(IllegalArgumentException::class.java) { ledger.copy(grant = ReminderGrant("b".repeat(64))) }
        assertThrows(IllegalArgumentException::class.java) { ledger.copy(grant = null) }
        assertEquals(due, ReminderLedgerCodec.decode(ReminderLedgerCodec.encode(ledger.copy(plan = null, consumedThrough = due))).consumedThrough)
    }
}
