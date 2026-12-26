package es.codeoverdose.taskify.emulator

import es.codeoverdose.taskify.client.*

import es.codeoverdose.taskify.demo.TaskInstant
import es.codeoverdose.taskify.demo.TaskRecord
import java.time.Instant
import java.time.ZoneId
import org.junit.Assert.*
import org.junit.Test

class TaskifyViewsTest {
    private val sample = TaskInstant(1, 0)
    private fun task(id: String, text: String, owner: String = "a", completed: Boolean = false, order: Double = 0.0) =
        TaskRecord(id, text, completed, owner, order, sample, null)
    @Test fun searchMatchesLiteralUnicodeAndAllOwnedItemsWithoutPagination() {
        val records = (1..7).map { task("task-$it", "No match $it", order = it.toDouble()) } + listOf(
            task("match", "ÁRBOL 🐉 <b>literal</b>", order = 99.0),
            task("completed", "árbol 🐉 terminado", completed = true),
            task("foreign", "árbol 🐉 privado", owner = "b"),
        )
        assertEquals(listOf("match"), TaskifyViews.tasks(records, "a", false, "  áRbOl 🐉 ").map { it.id })
        assertEquals(listOf("completed"), TaskifyViews.tasks(records, "a", true, "ÁRBOL").map { it.id })
        assertEquals(listOf("match"), TaskifyViews.tasks(records, "a", false, "<B>LITERAL</B>").map { it.id })
        assertEquals(8, TaskifyViews.tasks(records, "a", false, " ").size)
        assertTrue(TaskifyViews.tasks(records, "a", false, "arbol").isEmpty())
    }
    @Test fun historyRetainsInclusiveCutoffOrdersExactFractionsAndFiltersOwnership() {
        val records = listOf(
            HistoryRecord("later", "a", "Task edited", "Hístoria", TaskInstant(10, 510)),
            HistoryRecord("old", "a", "Task created", "Hístoria", TaskInstant(10, 499)),
            HistoryRecord("boundary", "a", "Task created", "HÍSTORIA", TaskInstant(10, 500)),
            HistoryRecord("foreign", "b", "Task created", "Hístoria", TaskInstant(11, 0)),
            HistoryRecord("other", "a", "Task created", "No match", TaskInstant(11, 0)),
        )
        assertEquals(listOf("later", "boundary"), TaskifyViews.history(records, "a", TaskInstant(10, 500), " hístoria ").map { it.id })
        assertEquals(listOf("other", "later", "boundary"), TaskifyViews.history(records, "a", TaskInstant(10, 500), "").map { it.id })
    }
    @Test fun readOnlyHistoryLimitFailsClosedRatherThanSilentlyTruncating() {
        val records = (1..MAX_HISTORY_ITEMS).map {
            HistoryRecord("item-$it", "a", "Task created", "Actividad $it", TaskInstant(it.toLong(), 0))
        }
        assertEquals(MAX_HISTORY_ITEMS, TaskifyViews.history(records, "a", TaskInstant(0, 0), "").size)
        assertThrows(IllegalArgumentException::class.java) {
            TaskifyViews.history(records + HistoryRecord("excess", "a", "Task edited", "Excess", TaskInstant(999, 0)),
                "a", TaskInstant(0, 0), "")
        }
    }
    @Test fun calendarWindowMatchesLocalCalendarAcrossDaylightSavingChange() {
        val zone = ZoneId.of("Europe/Madrid")
        val current = Instant.parse("2026-04-15T10:15:00Z")
        val cutoff = TaskifyViews.cutoff(current, zone)
        assertEquals(Instant.parse("2026-03-16T11:15:00Z").epochSecond, cutoff.seconds)
        assertEquals(0, cutoff.nanoseconds)
    }
}
