package es.codeoverdose.taskify.demo

import java.util.UUID

interface TaskStore {
    fun read(): String?
    fun write(content: String)
}

/** Each mutation is saved before returning; failures cannot replace the UI's previous state. */
class DemoRepository(
    private val store: TaskStore,
    private val owner: String = DEMO_OWNER,
    private val newId: () -> String = { UUID.randomUUID().toString() },
    private val now: () -> TaskInstant = { TaskInstant.now() },
) {
    @Synchronized
    fun list(): List<TaskRecord> = store.read()?.let { TaskCodec.decode(it, owner) } ?: emptyList()

    @Synchronized
    fun create(text: String): List<TaskRecord> {
        val updated = TaskOperations.add(list(), owner, newId(), text, now())
        store.write(TaskCodec.encode(updated))
        return updated
    }

    @Synchronized
    fun setCompleted(id: String, completed: Boolean): List<TaskRecord> {
        val updated = TaskOperations.setCompleted(list(), owner, id, completed)
        store.write(TaskCodec.encode(updated))
        return updated
    }
}
