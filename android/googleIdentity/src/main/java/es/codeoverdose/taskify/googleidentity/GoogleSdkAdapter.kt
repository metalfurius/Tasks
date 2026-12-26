package es.codeoverdose.taskify.googleidentity

import android.app.Activity
import android.content.Context
import es.codeoverdose.taskify.client.ClientIdentity
import androidx.credentials.ClearCredentialStateRequest
import androidx.credentials.Credential
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.GetCredentialProviderConfigurationException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.gms.tasks.Task
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.auth.AuthCredential
import com.google.firebase.auth.AuthResult
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import es.codeoverdose.taskify.client.ClientSubscription
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.security.SecureRandom
import java.util.Base64
import java.util.IdentityHashMap
import java.util.concurrent.Executor
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

private const val TASKIFY_PACKAGE = "es.codeoverdose.taskify"

/** Explicit deployment metadata to be supplied ONLY by a later, verified configuration
 * composition. Format/equality checks are not proof of ownership, OAuth registration,
 * certificate approval, or authorisation to connect. There are no default IDs or overrides. */
data class GoogleIdentityConfiguration(
    val projectId: String,
    val firebaseApplicationId: String,
    val webOAuthClientId: String,
) {
    init {
        if (projectId.isBlank() || projectId.startsWith("demo-") ||
            !firebaseApplicationId.matches(Regex("1:[0-9]+:android:[A-Za-z0-9]+")) ||
            !webOAuthClientId.matches(Regex("[0-9]+-[A-Za-z0-9_-]+\\.apps\\.googleusercontent\\.com"))
        ) throw GoogleIdentityException(GoogleIdentityFailure.CONFIGURATION_MISMATCH)
    }
    override fun toString(): String = "GoogleIdentityConfiguration(redacted)"
}

/** A future configured Activity may attach/detach itself. This process-owned holder keeps
 * only a weak reference and never opens UI by attaching or detaching a window. */
class GoogleLoginHost {
    private var reference = WeakReference<Activity>(null)

    @Synchronized fun attach(activity: Activity) {
        if (activity.packageName != TASKIFY_PACKAGE) {
            throw GoogleIdentityException(GoogleIdentityFailure.CONFIGURATION_MISMATCH)
        }
        reference = WeakReference(activity)
    }

    @Synchronized fun detach(activity: Activity) {
        if (reference.get() === activity) reference.clear()
    }

    @Synchronized internal fun requireForegroundActivity(): Activity {
        val activity = reference.get()
        if (activity == null || activity.isFinishing || activity.isDestroyed || !activity.hasWindowFocus()) {
            throw GoogleIdentityException(GoogleIdentityFailure.NO_ACTIVE_ACTIVITY)
        }
        return activity
    }
}

/** The real Credential Manager / Google ID SDK path. Construction, attachment and
 * observation do not open a chooser or exchange credentials. An unaccepted restored
 * Firebase user receives app-local cleanup only. */
object GoogleIdentityAdapter {
    private data class Entry(
        val config: GoogleIdentityConfiguration,
        val host: GoogleLoginHost,
        val ownerPolicy: GoogleOwnerPolicy,
        val session: GoogleIdentitySession,
    )
    private val processes = IdentityHashMap<FirebaseAuth, Entry>()

    /** Future composition must supply a preconfigured, verified FirebaseAuth and the Web
     * OAuth client ID (not an Android client ID), matching the existing web project.
     * One process gateway owns each injected Auth instance; only the explicitly configured personal composition supplies it. */
    @Synchronized
    fun fromVerifiedConfiguration(
        context: Context,
        auth: FirebaseAuth,
        config: GoogleIdentityConfiguration,
        host: GoogleLoginHost,
        ownerPolicy: GoogleOwnerPolicy,
        onAcceptedRevoked: (ClientIdentity) -> Unit = {},
        onAcceptedClaimed: (ClientIdentity) -> Unit = {},
    ): GoogleIdentitySession {
        val appContext = context.applicationContext
        val app = auth.app
        if (appContext.packageName != TASKIFY_PACKAGE || app.applicationContext.packageName != TASKIFY_PACKAGE ||
            app.options.projectId != config.projectId || app.options.applicationId != config.firebaseApplicationId
        ) throw GoogleIdentityException(GoogleIdentityFailure.CONFIGURATION_MISMATCH)

        processes[auth]?.let { existing ->
            if (existing.config != config || existing.host !== host || existing.ownerPolicy != ownerPolicy) {
                throw GoogleIdentityException(GoogleIdentityFailure.CONFIGURATION_MISMATCH)
            }
            return existing.session
        }
        val manager = try { CredentialManager.create(appContext) } catch (_: Exception) {
            throw GoogleIdentityException(GoogleIdentityFailure.PROVIDER_UNAVAILABLE)
        }
        val process = CoroutineScope(SupervisorJob() + Dispatchers.Main)
        val session = GoogleIdentitySession(
            AndroidGoogleCredentialPort(manager, config.webOAuthClientId, host),
            AndroidFirebaseGooglePort(auth), process, ownerPolicy = ownerPolicy, onAcceptedRevoked = onAcceptedRevoked, onAcceptedClaimed = onAcceptedClaimed,
        )
        processes[auth] = Entry(config, host, ownerPolicy, session)
        return session
    }
}

/** SDK construction and typed decoding are independently testable without invoking a provider. */
internal object GoogleCredentialCodec {
    fun freshNonce(): String {
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
    }

    fun request(webOAuthClientId: String, nonce: String): GetCredentialRequest {
        // The Firebase-supported Google chooser, invoked only on an explicit user action.
        // GoogleID 1.2.1's dedicated SiWG option permits auto-selection; this option lets
        // us turn that behavior off and show all eligible accounts rather than silently
        // selecting a previously authorised one.
        val google = GetGoogleIdOption.Builder()
            .setServerClientId(webOAuthClientId)
            .setFilterByAuthorizedAccounts(false)
            .setAutoSelectEnabled(false)
            .setNonce(nonce)
            .build()
        if (google.isAutoSelectAllowed || google.autoSelectEnabled || google.filterByAuthorizedAccounts) {
            throw GoogleIdentityException(GoogleIdentityFailure.INVALID_REQUEST)
        }
        return GetCredentialRequest.Builder().addCredentialOption(google).build()
    }

    fun decode(credential: Credential, expectedNonce: String): SelectedGoogleProof {
        if (credential !is CustomCredential ||
            credential.type != GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL
        ) throw GoogleIdentityException(GoogleIdentityFailure.INVALID_CREDENTIAL)

        return try {
            val selected = GoogleIdTokenCredential.createFrom(credential.data)
            val token = selected.idToken
            // The local nonce check binds the response to this chooser request. This is
            // NOT a signature, issuer, audience or trust verification of a JWT; Firebase
            // authenticates the exact token at signInWithCredential. No claim is trusted
            // for a session until its server-authenticated provider UID matches uniqueId.
            if (expectedNonce.isBlank() || token.length > 65_536) {
                throw GoogleIdentityException(GoogleIdentityFailure.INVALID_CREDENTIAL)
            }
            val parts = token.split('.', limit = 4)
            if (parts.size != 3 || parts.any { it.isEmpty() }) {
                throw GoogleIdentityException(GoogleIdentityFailure.INVALID_CREDENTIAL)
            }
            val payload = JSONObject(String(Base64.getUrlDecoder().decode(parts[1]), Charsets.UTF_8))
            val receivedNonce = payload.opt("nonce")
            if (receivedNonce !is String || receivedNonce != expectedNonce) {
                throw GoogleIdentityException(GoogleIdentityFailure.INVALID_CREDENTIAL)
            }
            SelectedGoogleProof(token, selected.uniqueId)
        } catch (failure: GoogleIdentityException) {
            throw failure
        } catch (_: Exception) {
            // Do not chain a parsing error; provider/SDK messages can contain private material.
            throw GoogleIdentityException(GoogleIdentityFailure.INVALID_CREDENTIAL)
        }
    }

    fun firebaseCredential(proof: SelectedGoogleProof): AuthCredential =
        GoogleAuthProvider.getCredential(proof.token, null)
}

private class AndroidGoogleCredentialPort(
    private val manager: CredentialManager,
    private val webOAuthClientId: String,
    private val host: GoogleLoginHost,
) : GoogleCredentialPort {
    override suspend fun choose(): SelectedGoogleProof = withContext(Dispatchers.Main.immediate) {
        val activity = host.requireForegroundActivity()
        val nonce = GoogleCredentialCodec.freshNonce()
        val result = try {
            manager.getCredential(
                context = activity,
                request = GoogleCredentialCodec.request(webOAuthClientId, nonce),
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: GetCredentialCancellationException) {
            throw GoogleIdentityException(GoogleIdentityFailure.USER_CANCELLED)
        } catch (_: NoCredentialException) {
            throw GoogleIdentityException(GoogleIdentityFailure.NO_CREDENTIAL)
        } catch (_: GetCredentialProviderConfigurationException) {
            throw GoogleIdentityException(GoogleIdentityFailure.PROVIDER_UNAVAILABLE)
        } catch (_: GetCredentialException) {
            throw GoogleIdentityException(GoogleIdentityFailure.PROVIDER_FAILURE)
        } catch (_: Exception) {
            throw GoogleIdentityException(GoogleIdentityFailure.PROVIDER_FAILURE)
        }
        GoogleCredentialCodec.decode(result.credential, nonce)
    }

    override suspend fun clearCredentialState() = withContext(Dispatchers.Main.immediate) {
        // Clears only app-specific active credential state, not the user's Google account
        // or every permission they may have granted to the app.
        manager.clearCredentialState(ClearCredentialStateRequest())
    }
}

private val directCallbacks = Executor { command -> command.run() }

private fun FirebaseUser.projectIdentity(): RawFirebaseIdentity {
    val googleProvider = providerData.singleOrNull { it.providerId == GoogleAuthProvider.PROVIDER_ID }
    return RawFirebaseIdentity(uid, googleProvider?.uid?.takeIf { it.isNotBlank() })
}

private class AndroidFirebaseGooglePort(private val auth: FirebaseAuth) : FirebaseGooglePort {
    override fun rawIdentity(): RawFirebaseIdentity? = auth.currentUser?.projectIdentity()

    override fun signIn(proof: SelectedGoogleProof): FirebaseGoogleAttempt =
        AndroidFirebaseAttempt(auth.signInWithCredential(GoogleCredentialCodec.firebaseCredential(proof)))

    override fun signOut() = auth.signOut()

    override fun observe(changed: () -> Unit): ClientSubscription {
        val listener = FirebaseAuth.AuthStateListener { changed() }
        auth.addAuthStateListener(listener)
        return ClientSubscription { auth.removeAuthStateListener(listener) }
    }
}

internal class AndroidFirebaseAttempt(private val task: Task<AuthResult>) : FirebaseGoogleAttempt {
    override val isSettled: Boolean get() = task.isComplete

    override fun whenSettled(listener: () -> Unit) {
        task.addOnCompleteListener(directCallbacks) { listener() }
    }

    override suspend fun awaitUser(): RawFirebaseIdentity = suspendCancellableCoroutine { continuation ->
        task.addOnCompleteListener(directCallbacks) { result ->
            if (!continuation.isActive) return@addOnCompleteListener
            if (result.isCanceled) {
                continuation.resumeWithException(GoogleIdentityException(GoogleIdentityFailure.SDK_CANCELLED))
            } else if (!result.isSuccessful) {
                continuation.resumeWithException(GoogleIdentityException(GoogleIdentityFailure.AUTH_FAILED))
            } else {
                val identity = try {
                    val authenticated = result.result
                    if (authenticated.additionalUserInfo?.providerId != GoogleAuthProvider.PROVIDER_ID) null
                    else authenticated.user?.projectIdentity()
                } catch (_: Exception) { null }
                if (identity == null) {
                    continuation.resumeWithException(GoogleIdentityException(GoogleIdentityFailure.SESSION_MISMATCH))
                } else continuation.resume(identity)
            }
        }
    }
}
