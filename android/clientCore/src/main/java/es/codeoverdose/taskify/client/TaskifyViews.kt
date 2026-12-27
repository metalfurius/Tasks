package es.codeoverdose.taskify.client

import es.codeoverdose.taskify.demo.MAX_DEMO_TASKS
import es.codeoverdose.taskify.demo.TaskInstant
import es.codeoverdose.taskify.demo.TaskRecord
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.Locale

/** A bounded read-only history projection, not a production retention/deletion policy. */
const val MAX_HISTORY_ITEMS = 500
data class HistoryRecord(val id: String, val userId: String, val action: String, val taskText: String, val timestamp: TaskInstant) {
    init {
        require(id.isNotBlank() && !id.contains('/'))
        require(userId.isNotBlank())
        require(action.isNotBlank() && action.length <= 500)
        require(taskText.isNotBlank() && taskText.length <= 500)
    }
}

/** Read-only focus selection. Exact instants and stable IDs decide the preview,
 * never manual order, a filtered subset, a completed item or another owner's data. */
data class GravityFocus(val next: TaskRecord?, val overdue: Int)

/** The hero is the canonical task itself, not a duplicate preview. Ordering
 * deliberately falls back to the complete canonical list; no subset may move. */
data class GravityTaskLayout(val featured: TaskRecord?, val rows: List<TaskRecord>, val canonicalIds: List<String>)

/** The board has exactly the two existing task states, never a third persisted
 * status, a new query, or an optimistic copy of a card. Each lane preserves the
 * canonical order of the same accepted owner projection. */
data class TaskKanbanProjection(val pending: List<TaskRecord>, val completed: List<TaskRecord>) {
    val matchingTotal: Int get() = pending.size + completed.size
}

/** Read-only agenda groups. Only dates with matching tasks appear in a projection. */
data class CalendarAgendaDay(val date: LocalDate, val tasks: List<TaskRecord>)

data class TaskCalendarProjection(
    val month: YearMonth,
    val days: List<CalendarAgendaDay>,
    val undated: List<TaskRecord>,
    val matchingTotal: Int,
) {
    val monthCount: Int get() = days.sumOf { it.tasks.size }
}

/** Navigation includes owned dates independently of status/search, even imported dates
 * far from today. Jump destinations do not require walking every intervening month. */
data class TaskCalendarRange(val min: YearMonth, val max: YearMonth, val jumpMonths: List<YearMonth>) {
    fun clamp(month: YearMonth): YearMonth = month.coerceIn(min, max)
}

object TaskifyViews {
    fun gravityLayout(records: List<TaskRecord>, owner: String, now: Instant, completed: Boolean,
        search: String, ordering: Boolean, confirmed: Boolean): GravityTaskLayout {
        val canonical = tasks(records, owner, completed, search)
        val feature = if (confirmed && !completed && search.isBlank() && !ordering)
            gravityFocus(records, owner, now).next?.takeIf { next -> canonical.any { it.id == next.id } } else null
        return GravityTaskLayout(feature, canonical.filterNot { it.id == feature?.id }, canonical.map { it.id })
    }

    fun gravityFocus(records: List<TaskRecord>, owner: String, now: Instant): GravityFocus {
        val dated = records.filter { it.userId == owner && !it.completed && it.dueDate != null }
        fun instant(record: TaskRecord): Instant = checkNotNull(record.dueDate).let {
            Instant.ofEpochSecond(it.seconds, it.nanoseconds.toLong())
        }
        val overdue = dated.count { !instant(it).isAfter(now) }
        val next = dated.filter { instant(it).isAfter(now) }
            .minWithOrNull(compareBy<TaskRecord> { checkNotNull(it.dueDate).seconds }
                .thenBy { checkNotNull(it.dueDate).nanoseconds }.thenBy { it.id })
        return GravityFocus(next, overdue)
    }

    private fun term(raw: String) = raw.trim().lowercase(Locale.ROOT)
    private fun matches(text: String, normalized: String) = text.lowercase(Locale.ROOT).contains(normalized)
    fun tasks(records: List<TaskRecord>, owner: String, completed: Boolean, search: String): List<TaskRecord> {
        val normalized = term(search)
        return records.filter { it.userId == owner && it.completed == completed && matches(it.text, normalized) }
            .sortedWith(compareBy<TaskRecord> { it.order }.thenBy { it.id })
    }
    fun kanban(records: List<TaskRecord>, owner: String, search: String): TaskKanbanProjection {
        require(records.size <= MAX_DEMO_TASKS) { "Task dataset exceeds supported limit" }
        return TaskKanbanProjection(tasks(records, owner, false, search), tasks(records, owner, true, search))
    }
    fun calendar(
        records: List<TaskRecord>, owner: String, completed: Boolean, search: String,
        month: YearMonth, zone: ZoneId,
    ): TaskCalendarProjection {
        require(records.size <= MAX_DEMO_TASKS) { "Test dataset exceeds supported limit" }
        val matching = tasks(records, owner, completed, search)
        val dated = matching.mapNotNull { record -> record.dueDate?.let { it.localDate(zone) to record } }
            .filter { (date, _) -> YearMonth.from(date) == month }
        val dueOrder = compareBy<TaskRecord> { checkNotNull(it.dueDate).seconds }
            .thenBy { checkNotNull(it.dueDate).nanoseconds }.thenBy { it.id }
        val days = dated.groupBy({ it.first }, { it.second }).toSortedMap()
            .map { (date, tasks) -> CalendarAgendaDay(date, tasks.sortedWith(dueOrder)) }
        return TaskCalendarProjection(month, days, matching.filter { it.dueDate == null }, matching.size)
    }

    fun calendarRange(records: List<TaskRecord>, owner: String, today: LocalDate): TaskCalendarRange =
        calendarRange(records, owner, today, ZoneId.systemDefault())

    fun calendarRange(records: List<TaskRecord>, owner: String, today: LocalDate, zone: ZoneId): TaskCalendarRange {
        require(records.size <= MAX_DEMO_TASKS) { "Test dataset exceeds supported limit" }
        val current = YearMonth.from(today)
        val jumps = (records.filter { it.userId == owner }
            .mapNotNull { record -> record.dueDate?.let { YearMonth.from(it.localDate(zone)) } } + current)
            .toSortedSet().toList()
        return TaskCalendarRange(
            minOf(current.minusYears(1), jumps.first()),
            maxOf(current.plusYears(1), jumps.last()),
            jumps,
        )
    }

    fun cutoff(now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()): TaskInstant {
        val value = now.atZone(zone).minusDays(30).toInstant()
        return TaskInstant(value.epochSecond, value.nano)
    }
    /** Filter the already-confirmed current segment; preserve the SDK's server order and
     * never derive an older-page cursor from matching/visible rows. */
    fun historySegment(records: List<HistoryRecord>, owner: String, cutoff: TaskInstant, search: String): List<HistoryRecord> {
        require(records.size <= HISTORY_SEGMENT_MAX)
        val normalized = term(search)
        return records.filter { it.userId == owner && matches(it.taskText, normalized) &&
            (it.timestamp.seconds > cutoff.seconds || it.timestamp.seconds == cutoff.seconds && it.timestamp.nanoseconds >= cutoff.nanoseconds) }
    }
    fun history(records: List<HistoryRecord>, owner: String, cutoff: TaskInstant, search: String): List<HistoryRecord> {
        require(records.size <= MAX_HISTORY_ITEMS) { "Test history exceeds supported limit" }
        val normalized = term(search)
        return records.filter {
            it.userId == owner && matches(it.taskText, normalized) &&
                (it.timestamp.seconds > cutoff.seconds ||
                    it.timestamp.seconds == cutoff.seconds && it.timestamp.nanoseconds >= cutoff.nanoseconds)
        }.sortedWith(compareByDescending<HistoryRecord> { it.timestamp.seconds }
            .thenByDescending { it.timestamp.nanoseconds }.thenBy { it.id })
    }
}
