package es.codeoverdose.taskify.emulator

import android.content.Context
import android.os.Build
import com.google.android.gms.tasks.Task
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreSettings
import com.google.firebase.firestore.MemoryCacheSettings
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** No production constructor/configuration/host override exists in this test APK. */
class EmulatorBackend private constructor(val auth: FirebaseAuth, val db: FirebaseFirestore) {
    // The SDK can outlive an Activity/ViewModel, so pending writes must have the same process lifetime.
    val writes = WriteFence()
    companion object {
        const val PROJECT = "demo-taskify-native"
        const val HOST = "10.0.2.2"
        const val AUTH_PORT = 9099
        const val FIRESTORE_PORT = 8080
        const val TEST_PASSWORD = "Local-emulator-only-36!"
        fun email(account: String): String {
            require(account in setOf("A", "B"))
            return "taskify-test-" + account.lowercase() + "@example.invalid"
        }
        @Volatile private var instance: EmulatorBackend? = null
        fun get(context: Context): EmulatorBackend = instance ?: synchronized(this) {
            instance ?: run {
                check(BuildConfig.DEBUG && BuildConfig.APPLICATION_ID == "es.codeoverdose.taskify.emulator")
                check(Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish") { "Android emulator required" }
                val options = FirebaseOptions.Builder()
                    .setProjectId(PROJECT)
                    .setApplicationId("1:1234567890:android:taskifyemulator")
                    .setApiKey("fake-emulator-api-key")
                    .build()
                val app = FirebaseApp.initializeApp(context.applicationContext, options, "taskify-emulator-only")
                val auth = FirebaseAuth.getInstance(app)
                auth.useEmulator(HOST, AUTH_PORT)
                auth.signOut()
                val db = FirebaseFirestore.getInstance(app)
                db.firestoreSettings = FirebaseFirestoreSettings.Builder()
                    .setLocalCacheSettings(MemoryCacheSettings.newBuilder().build())
                    .build()
                db.useEmulator(HOST, FIRESTORE_PORT)
                EmulatorBackend(auth, db).also { instance = it }
            }
        }
    }
}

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
