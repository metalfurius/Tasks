package es.codeoverdose.taskify.demo

import java.util.UUID

interface TaskStore {
    fun read(): String?
    fun write(content: String)
}

/** Save before returning. A process-wide gate also protects AtomicFile across repository instances. */
class DemoRepository(
    private val store: TaskStore,
    private val owner: String = DEMO_OWNER,
    private val newId: () -> String = { UUID.randomUUID().toString() },
    private val now: () -> TaskInstant = { TaskInstant.now() },
) {
    companion object { private val gate = Any() }

    fun list(): List<TaskRecord> = synchronized(gate) {
        store.read()?.let { TaskCodec.decode(it, owner) } ?: emptyList()
    }

    fun create(text: String): List<TaskRecord> = synchronized(gate) {
        val updated = TaskOperations.add(list(), owner, newId(), text, now())
        store.write(TaskCodec.encode(updated))
        updated
    }

    fun setCompleted(id: String, completed: Boolean): List<TaskRecord> = synchronized(gate) {
        val updated = TaskOperations.setCompleted(list(), owner, id, completed)
        store.write(TaskCodec.encode(updated))
        updated
    }
}
