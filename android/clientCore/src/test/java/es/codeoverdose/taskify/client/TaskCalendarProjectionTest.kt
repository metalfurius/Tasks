package es.codeoverdose.taskify.client

import es.codeoverdose.taskify.demo.MAX_DEMO_TASKS
import es.codeoverdose.taskify.demo.TaskInstant
import es.codeoverdose.taskify.demo.TaskRecord
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.*
import org.junit.Test

class TaskCalendarProjectionTest {
    private val owner = "synthetic-owner"
    private val utc = ZoneOffset.UTC
    private val january = YearMonth.of(2027, 1)
    private val december = january.minusMonths(1)

    private fun due(value: String): TaskInstant = Instant.parse(value).let { TaskInstant(it.epochSecond, it.nano) }
    private fun task(id: String, due: TaskInstant?, order: Double = 0.0,
        text: String = "Synthetic " + id, completed: Boolean = false, user: String = owner) =
        TaskRecord(id, text, completed, user, order, TaskInstant(1, 0), due)

    @Test fun midnightNanosInBothOffsetDirectionsCrossDecemberAndJanuaryExactly() {
        val rows = listOf(
            task("east-before", due("2026-12-31T22:59:59.999999999Z")),
            task("east-midnight", due("2026-12-31T23:00:00Z")),
            task("west-before", due("2027-01-01T02:59:59.999999999Z")),
            task("west-midnight", due("2027-01-01T03:00:00Z")),
        )
        val east = ZoneOffset.ofHours(1)
        val west = ZoneOffset.ofHours(-3)
        val eastDecember = TaskifyViews.calendar(rows, owner, false, "", december, east)
        val eastJanuary = TaskifyViews.calendar(rows, owner, false, "", january, east)
        assertEquals(listOf(CalendarAgendaDay(LocalDate.of(2026, 12, 31), listOf(rows[0]))), eastDecember.days)
        assertEquals(listOf(CalendarAgendaDay(LocalDate.of(2027, 1, 1), rows.drop(1))), eastJanuary.days)
        val westDecember = TaskifyViews.calendar(rows, owner, false, "", december, west)
        val westJanuary = TaskifyViews.calendar(rows, owner, false, "", january, west)
        assertEquals(listOf(CalendarAgendaDay(LocalDate.of(2026, 12, 31), rows.take(3))), westDecember.days)
        assertEquals(listOf(CalendarAgendaDay(LocalDate.of(2027, 1, 1), listOf(rows[3]))), westJanuary.days)
    }

    @Test fun leapDayAndDayChronologyUseExactTimestampThenStableIdWithinDay() {
        val rows = listOf(
            task("march", due("2028-03-01T00:00:00Z"), 0.0),
            task("later-nano", due("2028-02-29T12:00:00.000000002Z"), 1.0),
            task("z-tie", due("2028-02-29T12:00:00.000000001Z"), 2.0),
            task("a-tie", due("2028-02-29T12:00:00.000000001Z"), 3.0),
            task("earlier-second", due("2028-02-29T11:59:59.999999999Z"), 4.0),
            task("earlier-day", due("2028-02-28T23:59:59.999999999Z"), 5.0),
        ).toMutableList()
        val before = rows.toList()
        val month = YearMonth.of(2028, 2)
        val result = TaskifyViews.calendar(rows, owner, false, "", month, utc)
        assertEquals(month, result.month)
        assertEquals(listOf(LocalDate.of(2028, 2, 28), LocalDate.of(2028, 2, 29)), result.days.map { it.date })
        assertEquals(listOf("earlier-day", "earlier-second", "a-tie", "z-tie", "later-nano"),
            result.days.flatMap { it.tasks }.map { it.id })
        assertEquals(5, result.monthCount)
        assertEquals(6, result.matchingTotal)
        assertEquals(before, rows)
        assertEquals(before, TaskifyViews.tasks(rows, owner, false, ""))
    }

    @Test fun madridDstGapAndOverlapKeepChronologicalInstantsDespiteWallClockChanges() {
        val madrid = ZoneId.of("Europe/Madrid")
        val rows = listOf(
            task("gap-after", due("2027-03-28T01:00:00Z")),
            task("gap-before", due("2027-03-28T00:59:59.999999999Z")),
            task("overlap-after", due("2027-10-31T01:00:00Z")),
            task("overlap-before", due("2027-10-31T00:59:59.999999999Z")),
            task("overlap-same-wall-second", due("2027-10-31T00:00:00Z")),
        )
        val spring = TaskifyViews.calendar(rows, owner, false, "", YearMonth.of(2027, 3), madrid)
        val autumn = TaskifyViews.calendar(rows, owner, false, "", YearMonth.of(2027, 10), madrid)
        assertEquals(listOf(CalendarAgendaDay(LocalDate.of(2027, 3, 28), listOf(rows[1], rows[0]))), spring.days)
        assertEquals(listOf(CalendarAgendaDay(LocalDate.of(2027, 10, 31), listOf(rows[4], rows[3], rows[2]))), autumn.days)
    }

    @Test fun ownerStatusAndLiteralSearchAlsoApplyToUndatedAndAllMonthsCount() {
        val januaryDue = due("2027-01-08T12:00:00Z")
        val rows = listOf(
            task("jan", januaryDue, text = "Fix A+B literally"),
            task("later", due("2027-02-01T00:00:00Z"), text = "A+B outside month"),
            task("z-undated", null, 10.0, "A+B undated"),
            task("a-undated", null, 10.0, "A+B undated"),
            task("first-undated", null, -1.0, "A+B undated"),
            task("false-positive", januaryDue, text = "AAAB regex"),
            task("done", januaryDue, text = "A+B completed", completed = true),
            task("foreign-dated", januaryDue, text = "A+B foreign", user = "foreign"),
            task("foreign-undated", null, text = "A+B foreign", user = "foreign"),
        )
        val active = TaskifyViews.calendar(rows, owner, false, "  a+b  ", january, utc)
        assertEquals(listOf(rows[0]), active.days.single().tasks)
        assertEquals(listOf(rows[4], rows[3], rows[2]), active.undated)
        assertEquals(1, active.monthCount)
        assertEquals(5, active.matchingTotal)
        val complete = TaskifyViews.calendar(rows, owner, true, "A+B", january, utc)
        assertEquals(listOf(rows[6]), complete.days.single().tasks)
        assertTrue(complete.undated.isEmpty())
        assertEquals(1, complete.matchingTotal)
    }

    @Test fun distinguishEmptyMonthFromEmptyMatchingDatasetAndKeepUndatedTasks() {
        val rows = listOf(task("elsewhere", due("2027-01-01T00:00:00Z")), task("no-date", null))
        val emptyMonth = TaskifyViews.calendar(rows, owner, false, "", december, utc)
        assertTrue(emptyMonth.days.isEmpty())
        assertEquals(0, emptyMonth.monthCount)
        assertEquals(2, emptyMonth.matchingTotal)
        assertEquals(listOf(rows[1]), emptyMonth.undated)
        val emptyMatches = TaskifyViews.calendar(rows, owner, false, "impossible", december, utc)
        assertTrue(emptyMatches.days.isEmpty())
        assertTrue(emptyMatches.undated.isEmpty())
        assertEquals(0, emptyMatches.matchingTotal)
    }

    @Test fun maximumSupportedDatasetIsNeverTruncatedAndOversizeFailsClosed() {
        val date = due("2027-01-01T00:00:00Z")
        val rows = (0 until MAX_DEMO_TASKS).map { task("id-" + it, date, order = it.toDouble()) }
        val projection = TaskifyViews.calendar(rows, owner, false, "", january, utc)
        assertEquals(MAX_DEMO_TASKS, projection.matchingTotal)
        assertEquals(MAX_DEMO_TASKS, projection.monthCount)
        assertEquals(rows.map { it.id }.toSet(), projection.days.single().tasks.map { it.id }.toSet())
        val oversized = rows + task("foreign", date, user = "foreign")
        assertThrows(IllegalArgumentException::class.java) {
            TaskifyViews.calendar(oversized, owner, false, "impossible", january, utc)
        }
        assertThrows(IllegalArgumentException::class.java) {
            TaskifyViews.calendarRange(oversized, owner, january.atDay(1), utc)
        }
    }

    @Test fun rangeIncludesBaselineAndEveryOwnedDatedMonthIndependentlyOfStatus() {
        val today = LocalDate.of(2027, 1, 15)
        val imported = YearMonth.of(1999, 6)
        val future = YearMonth.of(2050, 9)
        val rows = listOf(
            task("far-future-done", due("2050-09-01T00:00:00Z"), completed = true),
            task("imported-overdue", due("1999-06-01T00:00:00Z")),
            task("imported-again", due("1999-06-02T00:00:00Z")),
            task("foreign", due("1980-01-01T00:00:00Z"), user = "foreign"),
            task("undated", null),
        ).toMutableList()
        val before = rows.toList()
        val range = TaskifyViews.calendarRange(rows, owner, today, utc)
        assertEquals(imported, range.min)
        assertEquals(future, range.max)
        assertEquals(listOf(imported, january, future), range.jumpMonths)
        assertEquals(imported, range.clamp(YearMonth.of(1000, 1)))
        assertEquals(future, range.clamp(YearMonth.of(9999, 1)))
        assertEquals(january, range.clamp(january))
        assertEquals(before, rows)
        assertEquals(TaskifyViews.calendarRange(rows, owner, today, ZoneId.systemDefault()),
            TaskifyViews.calendarRange(rows, owner, today))
        val empty = TaskifyViews.calendarRange(emptyList(), owner, today, utc)
        assertEquals(january.minusYears(1), empty.min)
        assertEquals(january.plusYears(1), empty.max)
        assertEquals(listOf(january), empty.jumpMonths)
    }

    @Test fun allSupportedTimestampExtremesRemainReachableAcrossLocalYearBoundaries() {
        val min = task("min", TaskInstant(-62135596800L, 0))
        val max = task("max", TaskInstant(253402300799L, 999999999))
        val rows = listOf(min, max)
        val west = ZoneOffset.ofHours(-18)
        val east = ZoneOffset.ofHours(18)
        val today = january.atDay(1)
        val westernMonth = YearMonth.of(0, 12)
        val easternMonth = YearMonth.of(10000, 1)
        val westernRange = TaskifyViews.calendarRange(rows, owner, today, west)
        val easternRange = TaskifyViews.calendarRange(rows, owner, today, east)
        assertEquals(westernMonth, westernRange.min)
        assertEquals(listOf(westernMonth, january, YearMonth.of(9999, 12)), westernRange.jumpMonths)
        assertEquals(easternMonth, easternRange.max)
        assertEquals(listOf(YearMonth.of(1, 1), january, easternMonth), easternRange.jumpMonths)
        assertEquals(westernMonth, westernRange.clamp(westernMonth))
        assertEquals(easternMonth, easternRange.clamp(easternMonth))
        assertEquals(listOf(CalendarAgendaDay(LocalDate.of(0, 12, 31), listOf(min))),
            TaskifyViews.calendar(rows, owner, false, "", westernMonth, west).days)
        assertEquals(listOf(CalendarAgendaDay(LocalDate.of(10000, 1, 1), listOf(max))),
            TaskifyViews.calendar(rows, owner, false, "", easternMonth, east).days)
        for (zone in listOf(utc, east, west)) {
            for (record in rows) {
                val date = checkNotNull(record.dueDate).localDate(zone)
                val month = YearMonth.from(date)
                val range = TaskifyViews.calendarRange(rows, owner, today, zone)
                assertTrue(month in range.jumpMonths)
                assertEquals(month, range.clamp(month))
                assertEquals(listOf(CalendarAgendaDay(date, listOf(record))),
                    TaskifyViews.calendar(rows, owner, false, "", month, zone).days)
            }
        }
    }
}
