package es.codeoverdose.taskify.personal

import android.app.Activity
import android.app.Application
import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreSettings
import com.google.firebase.firestore.MemoryCacheSettings
import es.codeoverdose.taskify.client.*
import es.codeoverdose.taskify.firebase.FirebaseTaskAdapter
import es.codeoverdose.taskify.firebase.WriteFence
import es.codeoverdose.taskify.googleidentity.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull

internal interface PersonalRuntime {
    val profile: ClientProfile
    fun attach(activity: Activity)
    fun detach(activity: Activity)
    fun existing(gate: SessionGate): ClientBackend?
    fun open(gate: SessionGate): ClientBackend
}

/** The real compiled composition. No constructor/attachment/observation creates Firebase
 * or requests a credential. Only open(), called by the user's explicit Google action,
 * can initialize the named FirebaseApp. No persistent Firestore cache in this slice. */
internal class AndroidPersonalRuntime(private val context: Application, private val verified: VerifiedPersonalConfiguration) : PersonalRuntime {
    private val config = verified.value
    private val host = GoogleLoginHost()
    private var clients: LiveClients? = null
    override val profile = ClientProfile.PERSONAL_CONFIGURED

    init {
        check(config.mode == PersonalMode.LIVE && context.packageName == PERSONAL_PACKAGE)
        config.verify(InstalledIdentity.read(context))
    }
    override fun attach(activity: Activity) = host.attach(activity)
    override fun detach(activity: Activity) = host.detach(activity)
    override fun existing(gate: SessionGate): ClientBackend? = clients?.backend(gate)

    override fun open(gate: SessionGate): ClientBackend {
        clients?.let { return it.backend(gate) }
        // Revalidate the actual install before the first SDK initialization.
        config.verify(InstalledIdentity.read(context))
        val options = FirebaseOptions.Builder()
            .setProjectId(config.projectId)
            .setApplicationId(config.firebaseApplicationId)
            .setApiKey(config.apiKey)
            .setGcmSenderId(config.projectNumber)
            .build()
        // Never obtain a default FirebaseApp or silently adopt another configuration.
        val app = FirebaseApp.getApps(context).singleOrNull { it.name == APP_NAME }?.also {
            check(it.options == options) { "Named app configuration mismatch" }
        } ?: FirebaseApp.initializeApp(context, options, APP_NAME)
        val auth = FirebaseAuth.getInstance(app)
        val google = GoogleIdentityAdapter.fromVerifiedConfiguration(context, auth,
            GoogleIdentityConfiguration(config.projectId, config.firebaseApplicationId, config.webOAuthClientId),
            host, config.owner, onAcceptedRevoked = { identity ->
                (context as PersonalApplication).reminders().revoked(identity)
            }, onAcceptedClaimed = { identity ->
                (context as PersonalApplication).reminders().accepted(identity)
            })
        return LiveClients(app, auth, google).also { clients = it }.backend(gate)
    }

    private inner class LiveClients(
        app: FirebaseApp,
        private val auth: FirebaseAuth,
        google: GoogleIdentitySession,
    ) {
        private val session = ExplicitPersonalSession(google)
        private val writes = WriteFence()
        private val db by lazy {
            FirebaseFirestore.getInstance(app).also {
                it.firestoreSettings = FirebaseFirestoreSettings.Builder()
                    .setLocalCacheSettings(MemoryCacheSettings.newBuilder().build()).build()
            }
        }
        fun backend(gate: SessionGate) = ClientBackend(session, GuardedLazyTasks(config.owner.firebaseUid, session, gate) {
            FirebaseTaskAdapter(auth, db, gate, writes, session::current)
        })
    }

    companion object { private const val APP_NAME = "taskify-personal" }
}

/** If the SDK had a locally restored but unaccepted raw user, its app-local cleanup may
 * need to finish during the explicitly requested login. No chooser is opened by cleanup,
 * observation, retry, attachment, or a resumed Activity. */
private class ExplicitPersonalSession(private val google: GoogleIdentitySession) : ClientSession by google {
    override suspend fun login(key: String): ClientIdentity {
        if (google.status.value.phase == GoogleIdentityPhase.CLEARING_CREDENTIAL_STATE) {
            val terminal = withTimeoutOrNull(20_000) {
                google.status.first { it.phase != GoogleIdentityPhase.CLEARING_CREDENTIAL_STATE }
            } ?: throw GoogleIdentityException(GoogleIdentityFailure.BUSY)
            if (terminal.phase != GoogleIdentityPhase.READY) {
                throw GoogleIdentityException(terminal.failure ?: GoogleIdentityFailure.BUSY)
            }
        }
        return google.login(key)
    }
}

/** Actual personal variant calls this helper; it is compiled with the fixture too.
 * The absent/default payload must not construct the live runtime. */
internal object LiveComposition {
    fun obtain(context: Context): PersonalRuntime {
        val config = PersonalConfiguration.readAsset(context)
        val verified = config.verify(InstalledIdentity.read(context))
        val application = context.applicationContext as? PersonalApplication ?: error("Personal application context required")
        return application.liveRuntime(verified)
    }
}
