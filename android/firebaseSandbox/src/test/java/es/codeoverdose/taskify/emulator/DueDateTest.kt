package es.codeoverdose.taskify.emulator

import es.codeoverdose.taskify.client.*

import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class DueDateTest {
    private val madrid = ZoneId.of("Europe/Madrid")
    @Test fun nullAndMadridYearBoundaryAreNotGroupedByUtcDate() {
        val now = LocalDateTime.of(2026, 12, 26, 0, 0)
        assertNull(TaskDatePolicy.parseDue("", madrid, now))
        val due = checkNotNull(TaskDatePolicy.parseDue("2027-01-01 00:15", madrid, now))
        assertEquals(1798758900L, due.seconds)
        assertEquals("2027-01-01", due.localDate(madrid).toString())
    }
    @Test fun ambiguousNonexistentMalformedAndOutOfWindowAreRejected() {
        val now = LocalDateTime.of(2026, 12, 26, 0, 0)
        for (value in listOf("2027-03-28 02:30", "2027-10-31 02:30", "2027-02-30 12:00", "not a date", "2026-12-25 23:59", "2028-01-01 00:00")) {
            assertThrows(Exception::class.java) { TaskDatePolicy.parseDue(value, madrid, now) }
        }
    }
}
