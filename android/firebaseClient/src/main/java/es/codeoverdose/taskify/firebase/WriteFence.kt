package es.codeoverdose.taskify.firebase

import com.google.android.gms.tasks.Task
import java.io.IOException

class WriteStillPendingException : IOException("Wait for the original SDK write to settle before reloading")

/** Retain the original SDK Task after a deadline; a server read cannot prove an unfinished write failed. */
class WriteFence {
    private val pending = mutableMapOf<String, Task<*>>()
    @Synchronized fun <T> start(uid: String, operation: () -> Task<T>): Task<T> {
        ensureSettled(uid)
        return operation().also { pending[uid] = it }
    }
    @Synchronized fun ensureSettled(uid: String) {
        if (pending[uid]?.isComplete == false) throw WriteStillPendingException()
    }
    @Synchronized fun confirmed(uid: String, task: Task<*>) {
        if (pending[uid] === task) pending.remove(uid)
    }
    @Synchronized fun hasRecovery(uid: String): Boolean = pending.containsKey(uid)
    @Synchronized fun recover(uid: String): Boolean {
        ensureSettled(uid)
        return pending.remove(uid)?.isSuccessful == true
    }
}

