package es.codeoverdose.taskify.firebase

import com.google.android.gms.tasks.Task
import java.io.IOException

class WriteStillPendingException : IOException("Reconcile the original SDK write with a fresh server read before continuing")

/** One retained SDK operation per owner, even after completion, until an exact server read
 * reconciles it. A deadline or an unrelated read must never replace or consume that operation. */
class WriteFence {
    private val pending = mutableMapOf<String, Task<*>>()
    private val generations = mutableMapOf<String, Long>()
    class ReadToken internal constructor(internal val uid: String, internal val generation: Long)
    private fun generation(uid: String) = generations[uid] ?: 0L
    private fun advance(uid: String) { generations[uid] = generation(uid) + 1L }

    @Synchronized fun <T> start(uid: String, operation: () -> Task<T>): Task<T> {
        if (pending.containsKey(uid)) throw WriteStillPendingException()
        return operation().also { pending[uid] = it; advance(uid) }
    }
    @Synchronized fun ensureSettled(uid: String) {
        if (pending[uid]?.isComplete == false) throw WriteStillPendingException()
    }
    @Synchronized fun hasRecovery(uid: String): Boolean = pending.containsKey(uid)

    /** Capture BEFORE the server read, including the absence of a retained write. */
    @Synchronized fun beginRead(uid: String): ReadToken {
        ensureSettled(uid)
        return ReadToken(uid, generation(uid))
    }
    /** Reject a read if another operation started or was reconciled while it was in flight. */
    @Synchronized fun verifyRead(token: ReadToken) {
        ensureSettled(token.uid)
        if (generation(token.uid) != token.generation) throw WriteStillPendingException()
    }
    /** Only the exact retained generation observed by the confirmed read can be consumed. */
    @Synchronized fun recover(token: ReadToken): Boolean {
        verifyRead(token)
        val original = pending.remove(token.uid) ?: return false
        advance(token.uid)
        return original.isSuccessful
    }
}
