package es.codeoverdose.taskify.client

import es.codeoverdose.taskify.demo.TaskInstant
import es.codeoverdose.taskify.demo.TaskRecord
import java.time.Instant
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
    fun cutoff(now: Instant = Instant.now(), zone: ZoneId = ZoneId.systemDefault()): TaskInstant {
        val value = now.atZone(zone).minusDays(30).toInstant()
        return TaskInstant(value.epochSecond, value.nano)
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
