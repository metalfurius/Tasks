package es.codeoverdose.taskify.demo

import org.json.JSONArray
import org.json.JSONObject

/** A synthetic SDK-neutral projection for contract tests/local demo storage. Not a Firestore REST client. */
object TaskCodec {
    private val fields = setOf("id", "text", "completed", "userId", "order", "timestamp", "dueDate", "priority")
    private fun long(value: Any): Long {
        require(value is Number) { "Expected number" }
        return value.toString().toLongOrNull() ?: error("Expected integer")
    }
    private fun instant(value: Any): TaskInstant {
        val item = value as? JSONObject ?: error("Expected timestamp")
        require(item.keys().asSequence().toSet() == setOf("seconds", "nanoseconds"))
        val nanos = long(item.get("nanoseconds"))
        require(nanos in 0..999999999L)
        return TaskInstant(long(item.get("seconds")), nanos.toInt())
    }
    fun decodeTask(item: JSONObject): TaskRecord {
        require(item.keys().asSequence().toSet() == fields) { "Unexpected task fields" }
        val order = item.get("order") as? Number ?: error("Expected numeric order")
        return TaskRecord(
            id = item.get("id") as? String ?: error("Expected id"),
            text = item.get("text") as? String ?: error("Expected text"),
            completed = item.get("completed") as? Boolean ?: error("Expected boolean"),
            userId = item.get("userId") as? String ?: error("Expected owner"),
            order = order.toDouble(),
            timestamp = instant(item.get("timestamp")),
            dueDate = item.get("dueDate").let { if (it == JSONObject.NULL) null else instant(it) },
            priority = item.get("priority") as? String ?: error("Expected priority"),
        )
    }
    private fun encodeInstant(instant: TaskInstant): JSONObject = JSONObject()
        .put("seconds", instant.seconds).put("nanoseconds", instant.nanoseconds)
    fun encodeTask(task: TaskRecord): JSONObject = JSONObject()
        .put("id", task.id).put("text", task.text).put("completed", task.completed)
        .put("userId", task.userId).put("order", task.order)
        .put("timestamp", encodeInstant(task.timestamp))
        .put("dueDate", task.dueDate?.let(::encodeInstant) ?: JSONObject.NULL).put("priority", task.priority)

    fun decode(content: String, owner: String): List<TaskRecord> {
        require(content.toByteArray(Charsets.UTF_8).size <= 1024 * 1024) { "Local file too large" }
        val envelope = JSONObject(content)
        require(envelope.keys().asSequence().toSet() == setOf("schemaVersion", "tasks"))
        require(long(envelope.get("schemaVersion")) == 1L)
        val array = envelope.getJSONArray("tasks")
        require(array.length() <= MAX_DEMO_TASKS)
        val tasks = (0 until array.length()).map { decodeTask(array.getJSONObject(it)) }
        require(tasks.all { it.userId == owner }) { "Foreign owner in local file" }
        require(tasks.map { it.id }.distinct().size == tasks.size) { "Duplicate task ids" }
        return TaskOperations.owned(tasks, owner)
    }
    fun encode(tasks: List<TaskRecord>): String = JSONObject().put("schemaVersion", 1)
        .put("tasks", JSONArray().apply { tasks.forEach { put(encodeTask(it)) } }).toString()
}
