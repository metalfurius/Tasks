package es.codeoverdose.taskify.demo

import java.io.IOException
import java.util.UUID

interface TaskStore {
    fun read(): String?
    fun write(content: String)
}

class SaveConfirmationException(cause: Exception? = null) : IOException("Reload local state before continuing", cause)

/** Confirm saved contents before returning. The process-wide gate protects all AtomicFile users. */
class DemoRepository(
    private val store: TaskStore,
    private val owner: String = DEMO_OWNER,
    private val newId: () -> String = { UUID.randomUUID().toString() },
    private val now: () -> TaskInstant = { TaskInstant.now() },
) {
    companion object { private val gate = Any() }
    private var unconfirmedSave = false
    private fun readTasks(): List<TaskRecord> = store.read()?.let { TaskCodec.decode(it, owner) } ?: emptyList()

    fun list(): List<TaskRecord> = synchronized(gate) {
        val tasks = readTasks()
        unconfirmedSave = false
        tasks
    }

    private fun persist(updated: List<TaskRecord>): List<TaskRecord> {
        val encoded = TaskCodec.encode(updated)
        try {
            store.write(encoded)
            if (store.read() != encoded) throw IOException("Stored task contents differ")
        } catch (error: Exception) {
            unconfirmedSave = true
            throw SaveConfirmationException(error)
        }
        return updated
    }

    fun create(text: String): List<TaskRecord> = synchronized(gate) {
        if (unconfirmedSave) throw SaveConfirmationException()
        persist(TaskOperations.add(readTasks(), owner, newId(), text, now()))
    }

    fun setCompleted(id: String, completed: Boolean): List<TaskRecord> = synchronized(gate) {
        if (unconfirmedSave) throw SaveConfirmationException()
        persist(TaskOperations.setCompleted(readTasks(), owner, id, completed))
    }
}
