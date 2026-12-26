package es.codeoverdose.taskify.demo

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

const val DEMO_OWNER = "synthetic-user-a"
const val MAX_DEMO_TASKS = 200
class DemoLimitException : IllegalStateException("Demo limit reached")

/** Firestore's seconds/nanoseconds projection, not a Firebase SDK object or local date. */
data class TaskInstant(val seconds: Long, val nanoseconds: Int) {
    init {
        require(seconds in -62135596800L..253402300799L) { "Timestamp out of range" }
        require(nanoseconds in 0..999999999) { "Invalid nanoseconds" }
    }
    fun localDate(zone: ZoneId): LocalDate = Instant.ofEpochSecond(seconds, nanoseconds.toLong()).atZone(zone).toLocalDate()
    companion object {
        fun now(): TaskInstant = Instant.now().let { TaskInstant(it.epochSecond, it.nano) }
    }
}

data class TaskRecord(
    val id: String,
    val text: String,
    val completed: Boolean,
    val userId: String,
    val order: Double,
    val timestamp: TaskInstant,
    val dueDate: TaskInstant?,
    val priority: String = "none",
) {
    init {
        require(id.isNotBlank() && !id.contains('/')) { "Invalid document id" }
        require(text.length in 3..500) { "Invalid task text" }
        require(userId.isNotBlank()) { "Missing owner" }
        require(order.isFinite()) { "Invalid task order" }
        require(priority in setOf("none", "low", "medium", "high")) { "Invalid priority" }
    }
}

object TaskOperations {
    fun owned(tasks: List<TaskRecord>, owner: String): List<TaskRecord> =
        tasks.filter { it.userId == owner }.sortedWith(compareBy<TaskRecord> { it.order }.thenBy { it.id })

    fun add(tasks: List<TaskRecord>, owner: String, id: String, text: String, timestamp: TaskInstant): List<TaskRecord> {
        require(owner.isNotBlank())
        require(tasks.all { it.userId == owner }) { "Foreign task" }
        require(tasks.none { it.id == id }) { "Duplicate id" }
        if (tasks.size >= MAX_DEMO_TASKS) throw DemoLimitException()
        val order = maxOf(0.0, tasks.filterNot { it.completed }.maxOfOrNull { it.order } ?: 0.0) + 1000.0
        return owned(tasks + TaskRecord(id, text.trim(), false, owner, order, timestamp, null), owner)
    }

    fun setCompleted(tasks: List<TaskRecord>, owner: String, id: String, completed: Boolean): List<TaskRecord> {
        require(tasks.all { it.userId == owner }) { "Foreign task" }
        val task = tasks.singleOrNull { it.id == id && it.userId == owner } ?: error("Task not found")
        if (task.completed == completed) return tasks
        val nextOrder = (tasks.filter { it.completed == completed }.minOfOrNull { it.order } ?: 0.0) - 1.0
        return owned(tasks.map { if (it.id == id) it.copy(completed = completed, order = nextOrder) else it }, owner)
    }
}
