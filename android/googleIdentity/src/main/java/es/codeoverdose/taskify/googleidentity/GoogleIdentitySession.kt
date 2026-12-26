package es.codeoverdose.taskify.googleidentity

import es.codeoverdose.taskify.client.ClientIdentity
import es.codeoverdose.taskify.client.ClientSession
import es.codeoverdose.taskify.client.ClientSubscription
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * One process-owned gateway per configured FirebaseAuth. A provider selection, raw SDK auth
 * event, or successful SDK task alone can never expose an accepted account. The one attempt
 * slot remains owned until its caller AND any submitted SDK operation have settled.
 */
class GoogleIdentitySession internal constructor(
    private val credentials: GoogleCredentialPort,
    private val firebase: FirebaseGooglePort,
    private val processScope: CoroutineScope,
    private val exchangeDeadlineMillis: Long = 20_000L,
) : ClientSession {
    private val lock = Any()
    private val observers = mutableSetOf<(ClientIdentity?) -> Unit>()
    private val mutableStatus = MutableStateFlow(GoogleIdentityStatus())
    val status = mutableStatus.asStateFlow()
    private var epoch = 0L
    private var accepted: Accepted? = null
    private var attempt: Attempt? = null
    private var cleanupRunning = false
    private var localSignOutRunning = false

    private data class Accepted(val identity: ClientIdentity, val raw: RawFirebaseIdentity)
    private class Attempt(val lease: Long) {
        var expectedSubject: String? = null
        var sdk: FirebaseGoogleAttempt? = null
        var callerFinished = false
        var invalidated = false
        var failure: GoogleIdentityFailure? = null
    }

    init {
        require(exchangeDeadlineMillis > 0)
        // Process lifetime, not Activity lifetime. A pre-existing SDK user is deliberately
        // not accepted as a restored Google session in this slice.
        firebase.observe(::rawChanged)
        rawChanged()
    }

    private fun currentLocked(): ClientIdentity? {
        val established = accepted ?: return null
        return established.identity.takeIf {
            runCatching { firebase.rawIdentity() }.getOrNull() == established.raw
        }
    }

    override fun current(): ClientIdentity? = synchronized(lock) { currentLocked() }

    override fun claim(): ClientIdentity? {
        val claimed = synchronized(lock) {
            val established = accepted ?: return null
            if (currentLocked() != established.identity) return null
            established.identity.copy(lease = ++epoch).also {
                accepted = established.copy(identity = it)
            }
        }
        notifyObservers()
        return claimed
    }

    override fun observe(changed: (ClientIdentity?) -> Unit): ClientSubscription {
        synchronized(lock) { observers.add(changed) }
        notifyObservers()
        return ClientSubscription { synchronized(lock) { observers.remove(changed) } }
    }

    private fun notifyObservers() {
        // The production process scope is the main dispatcher; no queued old snapshots
        // are accepted and removed observers are not called.
        processScope.launch {
            val list = synchronized(lock) { observers.toList() }
            for (observer in list) {
                if (synchronized(lock) { observer in observers }) {
                    runCatching { observer(current()) }
                }
            }
        }
    }

    private fun fail(reason: GoogleIdentityFailure): Nothing = throw GoogleIdentityException(reason)

    private fun begin(key: String): Attempt = synchronized(lock) {
        if (key != GOOGLE_LOGIN_KEY) fail(GoogleIdentityFailure.INVALID_REQUEST)
        if (attempt != null || cleanupRunning) fail(GoogleIdentityFailure.BUSY)
        if (mutableStatus.value.phase == GoogleIdentityPhase.CLEANUP_FAILED) {
            fail(mutableStatus.value.failure ?: GoogleIdentityFailure.CREDENTIAL_CLEAR_FAILED)
        }
        if (accepted != null && currentLocked() != null) fail(GoogleIdentityFailure.ALREADY_SIGNED_IN)
        val raw = try { firebase.rawIdentity() } catch (_: Exception) {
            accepted = null
            startCleanupLocked(GoogleIdentityFailure.SESSION_MISMATCH)
            fail(GoogleIdentityFailure.SESSION_MISMATCH)
        }
        if (accepted != null || raw != null) {
            accepted = null
            startCleanupLocked(GoogleIdentityFailure.SESSION_MISMATCH)
            fail(GoogleIdentityFailure.SESSION_MISMATCH)
        }
        Attempt(++epoch).also {
            attempt = it
            mutableStatus.value = GoogleIdentityStatus(GoogleIdentityPhase.CHOOSING_ACCOUNT)
        }
    }

    override suspend fun login(key: String): ClientIdentity {
        val owner = begin(key)
        try {
            // Only this explicit call opens the credential chooser; initialization and
            // claim/observe never request a credential.
            val caller = currentCoroutineContext()
            val sdk = credentials.choose().let { proof ->
                caller.ensureActive()
                synchronized(lock) {
                    caller.ensureActive()
                    if (attempt !== owner || owner.invalidated || firebase.rawIdentity() != null) {
                        fail(GoogleIdentityFailure.SESSION_MISMATCH)
                    }
                    owner.expectedSubject = proof.subject
                    firebase.signIn(proof).also {
                        owner.sdk = it
                        if (!owner.invalidated) mutableStatus.value = GoogleIdentityStatus(GoogleIdentityPhase.EXCHANGING)
                    }
                }
            }
            sdk.whenSettled { sdkSettled(owner, sdk) }
            val result = withTimeoutOrNull(exchangeDeadlineMillis) { sdk.awaitUser() }
                ?: fail(GoogleIdentityFailure.AUTH_DEADLINE)
            caller.ensureActive()
            val identity = synchronized(lock) {
                caller.ensureActive()
                if (attempt !== owner || owner.invalidated || owner.sdk !== sdk || !sdk.isSettled ||
                    result.uid.isBlank() || result.googleSubject.isNullOrBlank() ||
                    result.googleSubject != owner.expectedSubject || firebase.rawIdentity() != result
                ) fail(GoogleIdentityFailure.SESSION_MISMATCH)
                val confirmed = ClientIdentity(result.uid, GOOGLE_LOGIN_KEY, owner.lease)
                accepted = Accepted(confirmed, result)
                owner.callerFinished = true
                attempt = null
                mutableStatus.value = GoogleIdentityStatus(GoogleIdentityPhase.SIGNED_IN)
                confirmed
            }
            notifyObservers()
            return identity
        } catch (cancelled: CancellationException) {
            reject(owner, GoogleIdentityFailure.USER_CANCELLED)
            throw cancelled
        } catch (failure: GoogleIdentityException) {
            val actual = reject(owner, failure.failure)
            throw GoogleIdentityException(actual)
        } catch (_: Exception) {
            val actual = reject(owner, GoogleIdentityFailure.AUTH_FAILED)
            throw GoogleIdentityException(actual)
        }
    }

    private fun invalidateLocked(owner: Attempt, reason: GoogleIdentityFailure) {
        owner.invalidated = true
        if (owner.failure == null) owner.failure = reason
        accepted = null
        mutableStatus.value = GoogleIdentityStatus(
            GoogleIdentityPhase.WAITING_FOR_PREVIOUS_ATTEMPT, owner.failure)
        clearLocalFirebaseLocked()
    }

    private fun reject(owner: Attempt, reason: GoogleIdentityFailure): GoogleIdentityFailure {
        val actual = synchronized(lock) {
            if (attempt !== owner) return@synchronized reason
            owner.callerFinished = true
            invalidateLocked(owner, reason)
            val failure = owner.failure ?: reason
            // Cancellation or timeout does NOT cancel an already submitted Firebase Task.
            // Never release this slot for a newer sign-in merely because the caller stopped.
            if (owner.sdk?.isSettled != false) {
                attempt = null
                startCleanupLocked(failure)
            }
            failure
        }
        notifyObservers()
        return actual
    }

    private fun sdkSettled(owner: Attempt, sdk: FirebaseGoogleAttempt) {
        synchronized(lock) {
            if (attempt !== owner || owner.sdk !== sdk || !sdk.isSettled ||
                !owner.callerFinished || !owner.invalidated) return
            // Only the exact abandoned attempt may clean up at its terminal callback.
            // A callback from an older attempt cannot sign out a newly established account.
            attempt = null
            startCleanupLocked(owner.failure)
        }
        notifyObservers()
    }

    private fun rawChanged() {
        synchronized(lock) {
            if (localSignOutRunning) return
            val observation = runCatching { firebase.rawIdentity() }
            val raw = observation.getOrNull()
            val established = accepted
            val pending = attempt
            if (established != null) {
                if (observation.isSuccess && raw == established.raw) return
                accepted = null
                startCleanupLocked(GoogleIdentityFailure.SESSION_MISMATCH)
            } else if (pending != null) {
                if (observation.isFailure || pending.invalidated ||
                    (raw != null && (pending.expectedSubject == null || raw.googleSubject != pending.expectedSubject))) {
                    // A chooser that has not returned and an SDK exchange still have their
                    // original slot, even after an unexpected raw identity invalidates them.
                    invalidateLocked(pending, pending.failure ?: GoogleIdentityFailure.SESSION_MISMATCH)
                }
            } else if (observation.isFailure || raw != null) {
                if (cleanupRunning || mutableStatus.value.phase == GoogleIdentityPhase.CLEANUP_FAILED) {
                    // A failed credential clear needs explicit retry, never an automatic
                    // second clear triggered by a delayed auth notification.
                    clearLocalFirebaseLocked()
                    if (!cleanupRunning && !runCatching { firebase.rawIdentity() == null }.getOrDefault(false)) {
                        mutableStatus.value = GoogleIdentityStatus(GoogleIdentityPhase.CLEANUP_FAILED,
                            GoogleIdentityFailure.FIREBASE_SIGN_OUT_FAILED)
                    }
                } else startCleanupLocked(GoogleIdentityFailure.SESSION_MISMATCH)
            }
        }
        notifyObservers()
    }

    /** Clear only this app's Firebase Auth state. Never claim Google account logout/revocation. */
    private fun clearLocalFirebaseLocked() {
        if (localSignOutRunning) return
        localSignOutRunning = true
        try {
            if (firebase.rawIdentity() != null) firebase.signOut()
        } catch (_: Exception) {
            // The subsequent exact readback—not this method returning—is authoritative.
        } finally {
            localSignOutRunning = false
        }
    }

    private fun startCleanupLocked(reason: GoogleIdentityFailure?) {
        check(attempt == null)
        accepted = null
        if (cleanupRunning) {
            clearLocalFirebaseLocked()
            return
        }
        cleanupRunning = true
        mutableStatus.value = GoogleIdentityStatus(GoogleIdentityPhase.CLEARING_CREDENTIAL_STATE, reason)
        clearLocalFirebaseLocked()
        // Process-owned clear, surviving Activity/ViewModel disposal. A new account cannot
        // begin until Credential Manager actually settles; a failure is explicitly retryable.
        processScope.launch {
            val cleared = try {
                credentials.clearCredentialState()
                true
            } catch (cancelled: CancellationException) {
                finishCleanup(false, reason)
                throw cancelled
            } catch (_: Exception) {
                false
            }
            finishCleanup(cleared, reason)
        }
    }

    private fun finishCleanup(cleared: Boolean, reason: GoogleIdentityFailure?) {
        synchronized(lock) {
            cleanupRunning = false
            val localSignedOut = runCatching { firebase.rawIdentity() == null }.getOrDefault(false)
            mutableStatus.value = when {
                !localSignedOut -> GoogleIdentityStatus(GoogleIdentityPhase.CLEANUP_FAILED,
                    GoogleIdentityFailure.FIREBASE_SIGN_OUT_FAILED)
                !cleared -> GoogleIdentityStatus(GoogleIdentityPhase.CLEANUP_FAILED,
                    GoogleIdentityFailure.CREDENTIAL_CLEAR_FAILED)
                else -> GoogleIdentityStatus(GoogleIdentityPhase.READY, reason)
            }
        }
        notifyObservers()
    }

    override fun signOut(expected: ClientIdentity) {
        synchronized(lock) {
            if (currentLocked() != expected) return
            accepted = null
            epoch += 1
            startCleanupLocked(null)
        }
        notifyObservers()
    }

    /** Explicit retry of app-local Firebase/credential cleanup only; never opens sign-in UI. */
    fun retryCredentialCleanup(): Boolean {
        synchronized(lock) {
            if (mutableStatus.value.phase != GoogleIdentityPhase.CLEANUP_FAILED ||
                accepted != null || attempt != null || cleanupRunning) return false
            startCleanupLocked(null)
        }
        notifyObservers()
        return true
    }
}
