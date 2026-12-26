package es.codeoverdose.taskify.firebase

import com.google.android.gms.tasks.Task
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Distinguish our expected deadline from lifecycle/parent cancellation. Never automatically replay writes. */
class ConfirmationDeadlineException : IOException("Could not confirm emulator result before the deadline")
class SdkTaskCancelledException : IOException("The SDK cancelled the operation")
private data class ConfirmedValue<T>(val value: T)
private val directCallbacks = Executor { command -> command.run() }

/** SDK work may still finish later; callers MUST additionally fence the captured session/operation. */
suspend fun <T> Task<T>.confirmed(timeoutMillis: Long = 20000L): T {
    require(timeoutMillis > 0)
    val result = withTimeoutOrNull(timeoutMillis) {
        val value = suspendCancellableCoroutine<T> { continuation ->
            addOnSuccessListener(directCallbacks) { if (continuation.isActive) continuation.resume(it) }
            addOnFailureListener(directCallbacks) { if (continuation.isActive) continuation.resumeWithException(it) }
            addOnCanceledListener(directCallbacks) { if (continuation.isActive) continuation.resumeWithException(SdkTaskCancelledException()) }
        }
        ConfirmedValue(value)
    } ?: throw ConfirmationDeadlineException()
    return result.value
}
