package es.codeoverdose.taskify.googleidentity

import es.codeoverdose.taskify.client.ClientSubscription
import java.io.IOException

const val GOOGLE_LOGIN_KEY = "google"

enum class GoogleIdentityPhase {
    READY, CHOOSING_ACCOUNT, EXCHANGING, WAITING_FOR_PREVIOUS_ATTEMPT,
    CLEARING_CREDENTIAL_STATE, CLEANUP_FAILED, SIGNED_IN,
}

/** Safe, factual failure categories for a future configured UI. Never include SDK exception text,
 * user identifiers, token contents, or a claim to have signed out of the user's Google account. */
enum class GoogleIdentityFailure {
    INVALID_REQUEST, CONFIGURATION_MISMATCH, NO_ACTIVE_ACTIVITY, USER_CANCELLED, NO_CREDENTIAL,
    INVALID_CREDENTIAL, PROVIDER_UNAVAILABLE, PROVIDER_FAILURE, ACCOUNT_NOT_AUTHORIZED, AUTH_FAILED, AUTH_DEADLINE,
    SDK_CANCELLED, SESSION_MISMATCH, BUSY, ALREADY_SIGNED_IN, PROCESS_UNAVAILABLE,
    FIREBASE_SIGN_OUT_FAILED, CREDENTIAL_CLEAR_FAILED,
}

data class GoogleIdentityStatus(
    val phase: GoogleIdentityPhase = GoogleIdentityPhase.READY,
    val failure: GoogleIdentityFailure? = null,
)

class GoogleIdentityException(val failure: GoogleIdentityFailure) : IOException(failure.name)

/** Personal app policy proof from the EXISTING authorised Firebase account. Stable
 * Google provider subject (not email) is checked before any Firebase exchange,
 * and the expected Firebase UID is checked again after the actual SDK result. */
data class GoogleOwnerPolicy(val firebaseUid: String, val googleSubject: String) {
    init {
        if (firebaseUid.isBlank() || firebaseUid.length > 128 || firebaseUid.any { it.isISOControl() } ||
            googleSubject.isBlank() || googleSubject.length > 256 || googleSubject.any { it.isISOControl() }) {
            throw GoogleIdentityException(GoogleIdentityFailure.CONFIGURATION_MISMATCH)
        }
    }
    override fun toString(): String = "GoogleOwnerPolicy(redacted)"
}

/** This exists solely between the credential response and the Firebase exchange. No data class,
 * persistence, logs, email lookup or public token getter. The subject is not trusted until the
 * Firebase SDK's authenticated user/provider projection confirms it. */
internal class SelectedGoogleProof(internal val token: String, internal val subject: String) {
    init {
        if (token.isBlank() || subject.isBlank()) throw GoogleIdentityException(GoogleIdentityFailure.INVALID_CREDENTIAL)
    }
    override fun toString(): String = "SelectedGoogleProof(redacted)"
}

/** Null googleSubject distinguishes an SDK user without exactly one valid Google provider. */
internal data class RawFirebaseIdentity(val uid: String, val googleSubject: String?) {
    override fun toString(): String = "RawFirebaseIdentity(redacted)"
}

internal interface GoogleCredentialPort {
    suspend fun choose(): SelectedGoogleProof
    suspend fun clearCredentialState()
}

internal interface FirebaseGoogleAttempt {
    val isSettled: Boolean
    suspend fun awaitUser(): RawFirebaseIdentity
    /** A terminal SDK callback outlives cancellation of its caller's coroutine. */
    fun whenSettled(listener: () -> Unit)
}

internal interface FirebaseGooglePort {
    fun rawIdentity(): RawFirebaseIdentity?
    fun signIn(proof: SelectedGoogleProof): FirebaseGoogleAttempt
    fun signOut()
    /** Callback is an invalidation signal only; always read the current SDK identity. */
    fun observe(changed: () -> Unit): ClientSubscription
}
