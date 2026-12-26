package es.codeoverdose.taskify.emulator

import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreSettings
import com.google.firebase.firestore.MemoryCacheSettings
import es.codeoverdose.taskify.client.*
import es.codeoverdose.taskify.firebase.*

/** No production constructor/configuration/host override exists in this test APK. */
class EmulatorBackend private constructor(val auth: FirebaseAuth, val db: FirebaseFirestore) {
    // The SDK can outlive an Activity/ViewModel, so pending writes must have the same process lifetime.
    val writes = WriteFence()
    val session: ClientSession = EmulatorSession(auth)
    fun client(gate: SessionGate): ClientBackend = ClientBackend(session, FirebaseTaskAdapter(auth, db, gate, writes) { session.current() })
    companion object {
        const val PROJECT = "demo-taskify-native"
        const val HOST = "10.0.2.2"
        const val AUTH_PORT = 9099
        const val FIRESTORE_PORT = 8080
        const val TEST_PASSWORD = "Local-emulator-only-36!"
        fun email(account: String): String {
            require(account in setOf("A", "B", "C", "D", "E"))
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


/** Process-scoped gateway: SDK notifications and timed-out Tasks do not establish identity. */
private class EmulatorSession(private val auth: FirebaseAuth) : ClientSession {
    private val observers = mutableSetOf<(ClientIdentity?) -> Unit>()
    private val main = Handler(Looper.getMainLooper())
    private var accepted: ClientIdentity? = null
    private var pending: com.google.android.gms.tasks.Task<com.google.firebase.auth.AuthResult>? = null
    private var epoch = 0L
    private var active = false

    private data class RawIdentity(val uid: String, val loginKey: String)
    private fun raw(): RawIdentity? = auth.currentUser?.let { user ->
        val key = when (user.email) {
            EmulatorBackend.email("A") -> "A"
            EmulatorBackend.email("B") -> "B"
            EmulatorBackend.email("C") -> "C" // Dedicated capacity instrumentation only.
            EmulatorBackend.email("D") -> "D" // Dedicated history paging instrumentation only.
            EmulatorBackend.email("E") -> "E" // Dedicated Kanban instrumentation only.
            else -> "unexpected"
        }
        RawIdentity(user.uid, key)
    }
    private fun matchesRaw(identity: ClientIdentity?, sdkIdentity: RawIdentity?): Boolean =
        identity != null && sdkIdentity != null && identity.uid == sdkIdentity.uid && identity.loginKey == sdkIdentity.loginKey
    @Synchronized override fun current(): ClientIdentity? = accepted?.takeIf { matchesRaw(it, raw()) }

    override fun claim(): ClientIdentity? {
        val claimed = synchronized(this) {
            val established = current() ?: return null
            established.copy(lease = ++epoch).also { accepted = it }
        }
        notifyObservers()
        return claimed
    }

    init {
        // Backend/SDK outlives Activities. In particular, clean up a late sign-in after its owner
        // timed out or signed out, even if no ViewModel is listening at that point.
        auth.addAuthStateListener {
            synchronized(this) {
                val sdkIdentity = raw()
                if (!matchesRaw(accepted, sdkIdentity)) accepted = null
                if (sdkIdentity != null && accepted == null && !active) auth.signOut()
            }
            notifyObservers()
        }
    }

    private fun notifyObservers() {
        main.post {
            val snapshot = synchronized(this) { observers.toList() }
            for (observer in snapshot) {
                // Never deliver to an observer already detached during the queued callback.
                if (synchronized(this) { observer in observers }) observer(current())
            }
        }
    }
    override fun observe(changed: (ClientIdentity?) -> Unit): ClientSubscription {
        synchronized(this) { observers.add(changed) }
        notifyObservers()
        return ClientSubscription { synchronized(this) { observers.remove(changed) } }
    }
    @Synchronized private fun begin(key: String): Pair<Long, com.google.android.gms.tasks.Task<com.google.firebase.auth.AuthResult>> {
        check(!active && pending?.isComplete != false) { "Previous SDK login is still pending" }
        val email = EmulatorBackend.email(key)
        if (raw() != null) auth.signOut()
        accepted = null
        val ticket = ++epoch
        active = true
        try {
            val task = auth.signInWithEmailAndPassword(email, EmulatorBackend.TEST_PASSWORD)
            pending = task
            return ticket to task
        } catch (failure: Exception) {
            active = false
            throw failure
        }
    }
    override suspend fun login(key: String): ClientIdentity {
        val (ticket, task) = begin(key)
        try {
            val result = task.confirmed()
            val identity = synchronized(this) {
                val value = checkNotNull(raw())
                check(epoch == ticket && active && value.loginKey == key && value.uid == result.user?.uid)
                val confirmed = ClientIdentity(value.uid, value.loginKey, ticket)
                accepted = confirmed
                active = false
                confirmed
            }
            notifyObservers()
            return identity
        } catch (failure: Exception) {
            synchronized(this) {
                if (epoch == ticket) {
                    active = false
                    accepted = null
                    auth.signOut()
                }
            }
            notifyObservers()
            throw failure
        }
    }
    override fun signOut(expected: ClientIdentity) {
        synchronized(this) {
            if (current() != expected) return
            epoch += 1
            active = false
            accepted = null
            auth.signOut()
        }
        notifyObservers()
    }
}
