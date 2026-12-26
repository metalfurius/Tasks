package es.codeoverdose.taskify.client

import es.codeoverdose.taskify.demo.TaskInstant
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class TaskDatePolicyTest {
    private val madrid = ZoneId.of("Europe/Madrid")
    private val now = LocalDateTime.of(2026, 12, 26, 10, 30)

    @Test fun pickerDayIsUtcCalendarCoordinateBeforeLocalTimeCombination() {
        val day = LocalDate.of(2027, 1, 1)
        val millis = TaskDatePolicy.pickerDayMillis(day)
        assertEquals(Instant.parse("2027-01-01T00:00:00Z").toEpochMilli(), millis)
        assertEquals(day, TaskDatePolicy.pickerDay(millis))
        val text = TaskDatePolicy.pickerCivil(millis, 0, 15)
        assertEquals("2027-01-01 00:15", text)
        assertEquals(TaskInstant(1798758900L, 0), TaskDatePolicy.parseDue(text, madrid, now))
        val losAngeles = ZoneId.of("America/Los_Angeles")
        assertEquals(LocalDate.of(2026, 12, 31), Instant.ofEpochMilli(millis).atZone(losAngeles).toLocalDate())
        assertEquals(Instant.parse("2027-01-01T08:15:00Z").epochSecond,
            TaskDatePolicy.parseDue(text, losAngeles, now)?.seconds)
    }

    @Test fun nonexistentAndAmbiguousLocalTimeRejectedWithDistinctReasons() {
        val gap = TaskDatePolicy.pickerCivil(TaskDatePolicy.pickerDayMillis(LocalDate.of(2027, 3, 28)), 2, 30)
        val overlap = TaskDatePolicy.pickerCivil(TaskDatePolicy.pickerDayMillis(LocalDate.of(2027, 10, 31)), 2, 30)
        assertEquals(DueDateProblem.NONEXISTENT, assertThrows(DueDateException::class.java) { TaskDatePolicy.parseDue(gap, madrid, now) }.problem)
        assertEquals(DueDateProblem.AMBIGUOUS, assertThrows(DueDateException::class.java) { TaskDatePolicy.parseDue(overlap, madrid, now) }.problem)
        assertNotNull(TaskDatePolicy.parseDue("2027-03-28 03:30", madrid, now))
        assertNotNull(TaskDatePolicy.parseDue("2027-10-31 03:30", madrid, now))
    }

    @Test fun invalidPickerCoordinatesAndWindowNeverSilentlyNormalize() {
        val day = TaskDatePolicy.pickerDayMillis(LocalDate.of(2027, 1, 1))
        for (invalid in listOf(day + 1L, day + 60_000L)) {
            assertEquals(DueDateProblem.MALFORMED, assertThrows(DueDateException::class.java) { TaskDatePolicy.pickerDay(invalid) }.problem)
        }
        assertEquals(DueDateProblem.MALFORMED, assertThrows(DueDateException::class.java) { TaskDatePolicy.pickerCivil(day, 24, 0) }.problem)
        assertEquals(DueDateProblem.MALFORMED, assertThrows(DueDateException::class.java) { TaskDatePolicy.pickerCivil(day, 10, 60) }.problem)
        assertEquals(DueDateProblem.MALFORMED, assertThrows(DueDateException::class.java) { TaskDatePolicy.parseDue("2027-02-30 12:00", madrid, now) }.problem)
        assertEquals(DueDateProblem.OUT_OF_RANGE, assertThrows(DueDateException::class.java) { TaskDatePolicy.parseDue("2027-12-26 10:31", madrid, now) }.problem)
        assertTrue(TaskDatePolicy.isSelectableDay(now.toLocalDate(), now))
        assertTrue(TaskDatePolicy.isSelectableDay(now.plusYears(1).toLocalDate(), now))
        assertFalse(TaskDatePolicy.isSelectableDay(now.toLocalDate().minusDays(1), now))
        assertFalse(TaskDatePolicy.isSelectableDay(now.plusYears(1).toLocalDate().plusDays(1), now))
    }

    @Test fun displayOnlyDoesNotAlterStoredOverdueAndFractionalInstant() {
        val existing = TaskInstant(1577836800L, 123456000)
        val displayed = TaskDatePolicy.format(existing, madrid)
        assertEquals("2020-01-01 01:00", displayed)
        assertTrue(TaskDatePolicy.summarize(displayed).contains("2020"))
        assertEquals(123456000, existing.nanoseconds)
        assertEquals(DueDateProblem.OUT_OF_RANGE, assertThrows(DueDateException::class.java) { TaskDatePolicy.parseDue(displayed, madrid, now) }.problem)
        assertNull(TaskDatePolicy.parseDue("", madrid, now))
    }
}
