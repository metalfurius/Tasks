package es.codeoverdose.taskify.googleidentity

import es.codeoverdose.taskify.client.ClientIdentity
import es.codeoverdose.taskify.client.ClientAuthStatus
import es.codeoverdose.taskify.client.ClientAuthPhase
import es.codeoverdose.taskify.client.ClientAuthIssue
import es.codeoverdose.taskify.client.ClientSession
import es.codeoverdose.taskify.client.ClientSubscription
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.CoroutineContext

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
    private val ownerPolicy: GoogleOwnerPolicy? = null,
    private val onAcceptedRevoked: (ClientIdentity) -> Unit = {},
    private val onAcceptedClaimed: (ClientIdentity) -> Unit = {},
) : ClientSession {
    private val lock = Any()
    private val observers = mutableSetOf<(ClientIdentity?) -> Unit>()
    private val mutableStatus = MutableStateFlow(GoogleIdentityStatus())
    val status = mutableStatus.asStateFlow()
    private var epoch = 0L
    private var accepted: Accepted? = null
    private var attempt: Attempt? = null
    private var cleanupRunning = false
    private var cleanupGeneration = 0L
    private var localSignOutRunning = false

    private data class Accepted(val identity: ClientIdentity, val raw: RawFirebaseIdentity)
    private class Attempt(val lease: Long) {
        var chooser: Deferred<Result<SelectedGoogleProof>>? = null
        var expectedSubject: String? = null
        var sdk: FirebaseGoogleAttempt? = null
        var callerFinished = false
        var invalidated = false
        var failure: GoogleIdentityFailure? = null
    }

    init {
        require(exchangeDeadlineMillis > 0)
        checkNotNull(processScope.coroutineContext[Job]).invokeOnCompletion { processStopped() }
        // Process lifetime, not Activity lifetime. A pre-existing SDK user is deliberately
        // not accepted as a restored Google session in this slice.
        firebase.observe(::rawChanged)
        rawChanged()
    }

    /** Synchronous exact accepted-lease revocation, before SDK cleanup or queued UI
     * callbacks. Optional local reminder observer must not call back into this gateway. */
    private fun revokeAcceptedLocked() {
        val previous = accepted?.identity
        if (previous != null) runCatching { onAcceptedRevoked(previous) }
        accepted = null
    }

    private fun currentLocked(): ClientIdentity? {
        val established = accepted ?: return null
        if (!processScope.isActive) {
            runCatching { onAcceptedRevoked(established.identity) }
            return null
        }
        val raw = runCatching { firebase.rawIdentity() }.getOrNull()
        if (accepted !== established) return null
        if (!processScope.isActive || raw != established.raw) {
            // The local timing grant must not wait for an asynchronous SDK observer
            // after this exact accepted raw mismatch has already been observed.
            runCatching { onAcceptedRevoked(established.identity) }
            return null
        }
        return established.identity
    }

    override fun current(): ClientIdentity? = synchronized(lock) { currentLocked() }

    override fun authStatus(): ClientAuthStatus = status.value.presentation()

    override fun observeAuthStatus(changed: (ClientAuthStatus) -> Unit): ClientSubscription {
        val subscription = processScope.launch {
            status.collect { changed(it.presentation()) }
        }
        return ClientSubscription { subscription.cancel() }
    }

    override fun retryAuthCleanup(): Boolean = retryCredentialCleanup()

    override fun claim(): ClientIdentity? {
        val claimed = synchronized(lock) {
            val established = accepted ?: return null
            if (currentLocked() != established.identity) return null
            established.identity.copy(lease = ++epoch).also {
                // Invalidate the old projection before a newly claimed lease is exposed.
                runCatching { onAcceptedClaimed(it) }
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

    private fun checkAdmissionLocked() {
        if (!processScope.isActive) fail(GoogleIdentityFailure.PROCESS_UNAVAILABLE)
        if (attempt != null || cleanupRunning) fail(GoogleIdentityFailure.BUSY)
        if (mutableStatus.value.phase == GoogleIdentityPhase.CLEANUP_FAILED) {
            fail(mutableStatus.value.failure ?: GoogleIdentityFailure.CREDENTIAL_CLEAR_FAILED)
        }
    }

    private fun begin(key: String, caller: CoroutineContext): Attempt = synchronized(lock) {
        caller.ensureActive()
        if (key != GOOGLE_LOGIN_KEY) fail(GoogleIdentityFailure.INVALID_REQUEST)
        checkAdmissionLocked()
        val before = accepted
        val beforeEpoch = epoch
        val beforeCleanup = cleanupGeneration
        val observation = runCatching { firebase.rawIdentity() }
        caller.ensureActive()
        // A reentrant auth signal during the foreign raw read may have created a
        // cleanup or changed the accepted lease. Never use an older observation for it.
        checkAdmissionLocked()
        if (accepted !== before || epoch != beforeEpoch || cleanupGeneration != beforeCleanup) {
            fail(GoogleIdentityFailure.BUSY)
        }
        val raw = observation.getOrNull()
        if (before != null && observation.isSuccess && raw == before.raw) {
            fail(GoogleIdentityFailure.ALREADY_SIGNED_IN)
        }
        if (observation.isFailure || before != null || raw != null) {
            revokeAcceptedLocked()
            startCleanupLocked(GoogleIdentityFailure.SESSION_MISMATCH)
            fail(GoogleIdentityFailure.SESSION_MISMATCH)
        }
        caller.ensureActive()
        checkAdmissionLocked()
        Attempt(++epoch).also {
            attempt = it
            mutableStatus.value = GoogleIdentityStatus(GoogleIdentityPhase.CHOOSING_ACCOUNT)
        }
    }

    override suspend fun login(key: String): ClientIdentity {
        val caller = currentCoroutineContext()
        caller.ensureActive()
        val owner = begin(key, caller)
        try {
            // Only this explicit call opens the credential chooser; initialization and
            // claim/observe never request a credential.
            val sdk = awaitSelection(owner, caller).let { proof ->
                caller.ensureActive()
                // Firebase auto-creates a user on an unknown Google account. Reject any
                // non-authorised selected subject before calling the SDK at all.
                if (ownerPolicy != null && proof.subject != ownerPolicy.googleSubject) {
                    fail(GoogleIdentityFailure.ACCOUNT_NOT_AUTHORIZED)
                }
                synchronized(lock) {
                    val raw = firebase.rawIdentity()
                    caller.ensureActive()
                    if (!processScope.isActive) fail(GoogleIdentityFailure.PROCESS_UNAVAILABLE)
                    if (attempt !== owner || owner.invalidated || raw != null ||
                        owner.chooser?.isCompleted != true) {
                        fail(GoogleIdentityFailure.SESSION_MISMATCH)
                    }
                    // The chooser actually returned. Do not retain the proof-containing
                    // deferred in process state during Firebase exchange or recovery.
                    owner.chooser = null
                    owner.expectedSubject = proof.subject
                    caller.ensureActive()
                    if (!processScope.isActive) fail(GoogleIdentityFailure.PROCESS_UNAVAILABLE)
                    firebase.signIn(proof).also {
                        owner.sdk = it
                        if (!owner.invalidated) mutableStatus.value = GoogleIdentityStatus(GoogleIdentityPhase.EXCHANGING)
                    }
                }
            }
            sdk.whenSettled { sdkSettled(owner, sdk) }
            val result = withTimeoutOrNull(exchangeDeadlineMillis) { sdk.awaitUser() }
                ?: fail(if (processScope.isActive) GoogleIdentityFailure.AUTH_DEADLINE else GoogleIdentityFailure.PROCESS_UNAVAILABLE)
            // The private SDK receipt has crossed its cancellable suspension to this
            // caller. Commit synchronously now, never expose an accepted lease while
            // that receipt is merely queued for delivery.
            return acceptDelivered(owner, sdk, result, caller)
        } catch (cancelled: CancellationException) {
            val unavailable = !processScope.isActive && caller.isActive
            reject(owner, if (unavailable) GoogleIdentityFailure.PROCESS_UNAVAILABLE else GoogleIdentityFailure.USER_CANCELLED)
            if (unavailable) throw GoogleIdentityException(GoogleIdentityFailure.PROCESS_UNAVAILABLE)
            throw cancelled
        } catch (failure: GoogleIdentityException) {
            val actual = reject(owner, failure.failure)
            throw GoogleIdentityException(actual)
        } catch (_: Exception) {
            val actual = reject(owner, GoogleIdentityFailure.AUTH_FAILED)
            throw GoogleIdentityException(actual)
        }
    }

    /** The platform's cancellable suspend wrapper can return to a cancelled caller before
     * the provider has actually settled. Own the chooser in the process scope instead.
     * Cancelled callers invalidate their slot; they do not cancel/forget the provider.
     * Back/dismiss from the actual chooser returns a normal terminal provider response. */
    private suspend fun awaitSelection(owner: Attempt, caller: CoroutineContext): SelectedGoogleProof {
        val deferred = synchronized(lock) {
            caller.ensureActive()
            if (attempt !== owner || owner.invalidated) fail(GoogleIdentityFailure.SESSION_MISMATCH)
            processScope.async(start = CoroutineStart.LAZY) {
                try {
                    val processCaller = currentCoroutineContext()
                    synchronized(lock) {
                        caller.ensureActive()
                        processCaller.ensureActive()
                        if (!processScope.isActive) fail(GoogleIdentityFailure.PROCESS_UNAVAILABLE)
                        if (attempt !== owner || owner.invalidated) fail(GoogleIdentityFailure.SESSION_MISMATCH)
                    }
                    Result.success(credentials.choose())
                } catch (cancelled: CancellationException) {
                    // Actual cancellation of the process child is terminal. Ordinary
                    // provider errors below are values, not uncaught process failures.
                    throw cancelled
                } catch (failure: GoogleIdentityException) {
                    Result.failure(failure)
                } catch (_: Exception) {
                    Result.failure(GoogleIdentityException(GoogleIdentityFailure.PROVIDER_FAILURE))
                }
            }.also { owner.chooser = it }
        }
        deferred.invokeOnCompletion { chooserSettled(owner, deferred) }
        deferred.start()
        return deferred.await().getOrThrow()
    }

    private fun chooserSettled(owner: Attempt, chooser: Deferred<Result<SelectedGoogleProof>>) {
        synchronized(lock) {
            if (attempt !== owner || owner.chooser !== chooser || !chooser.isCompleted ||
                !owner.callerFinished || !owner.invalidated || owner.sdk != null) return
            // Do not exchange the late proof. The owner is abandoned and the provider
            // is now terminal, so we can begin app-local credential state cleanup.
            owner.chooser = null
            attempt = null
            startCleanupLocked(owner.failure)
        }
        notifyObservers()
    }

    /** Only a delivered private SDK result reaches this non-suspending commit point.
     * current()/claim()/SIGNED_IN stay unavailable throughout the cancellable handoff. */
    private fun acceptDelivered(
        owner: Attempt, sdk: FirebaseGoogleAttempt, result: RawFirebaseIdentity, caller: CoroutineContext,
    ): ClientIdentity {
        val identity = synchronized(lock) {
            caller.ensureActive()
            val settled = sdk.isSettled
            val raw = firebase.rawIdentity()
            // Both SDK reads are external calls. Cancellation or an auth callback can
            // occur during them, so recheck immediately after all reads.
            caller.ensureActive()
            if (!processScope.isActive) fail(GoogleIdentityFailure.PROCESS_UNAVAILABLE)
            if (attempt !== owner || owner.invalidated || owner.sdk !== sdk || !settled ||
                result.uid.isBlank() || result.googleSubject.isNullOrBlank() ||
                result.googleSubject != owner.expectedSubject || raw != result
            ) fail(GoogleIdentityFailure.SESSION_MISMATCH)
            if (ownerPolicy != null && (result.uid != ownerPolicy.firebaseUid ||
                    result.googleSubject != ownerPolicy.googleSubject)) {
                fail(GoogleIdentityFailure.ACCOUNT_NOT_AUTHORIZED)
            }
            caller.ensureActive()
            if (!processScope.isActive) fail(GoogleIdentityFailure.PROCESS_UNAVAILABLE)
            val confirmed = ClientIdentity(result.uid, GOOGLE_LOGIN_KEY, owner.lease)
            accepted = Accepted(confirmed, result)
            owner.callerFinished = true
            attempt = null
            mutableStatus.value = GoogleIdentityStatus(GoogleIdentityPhase.SIGNED_IN)
            confirmed
        }
        // There is deliberately no suspension after the acceptance linearization point.
        notifyObservers()
        return identity
    }

    private fun invalidateLocked(owner: Attempt, reason: GoogleIdentityFailure) {
        owner.invalidated = true
        if (owner.failure == null) owner.failure = reason
        revokeAcceptedLocked()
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
            // Cancellation does NOT prove the provider or a submitted Firebase Task
            // settled. Retain the slot until each outstanding remote operation is terminal.
            if (owner.chooser?.isCompleted != false && owner.sdk?.isSettled != false) {
                owner.chooser = null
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
                revokeAcceptedLocked()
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

    /** A process scope is not an Activity scope. If it nevertheless stops, no session or
     * new chooser can be accepted. Outstanding SDK operations retain their exact slot;
     * a dead cleanup generation is reported as failed rather than ready. */
    private fun processStopped() {
        synchronized(lock) {
            revokeAcceptedLocked()
            val pending = attempt
            if (pending != null) {
                invalidateLocked(pending, GoogleIdentityFailure.PROCESS_UNAVAILABLE)
            } else if (!cleanupRunning) {
                clearLocalFirebaseLocked()
                val localSignedOut = runCatching { firebase.rawIdentity() == null }.getOrDefault(false)
                mutableStatus.value = GoogleIdentityStatus(GoogleIdentityPhase.CLEANUP_FAILED,
                    if (localSignedOut) GoogleIdentityFailure.PROCESS_UNAVAILABLE
                    else GoogleIdentityFailure.FIREBASE_SIGN_OUT_FAILED)
            }
        }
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
        revokeAcceptedLocked()
        if (cleanupRunning) {
            clearLocalFirebaseLocked()
            return
        }
        cleanupRunning = true
        val generation = ++cleanupGeneration
        mutableStatus.value = GoogleIdentityStatus(GoogleIdentityPhase.CLEARING_CREDENTIAL_STATE, reason)
        clearLocalFirebaseLocked()
        // Process-owned clear, surviving Activity/ViewModel disposal. A new account cannot
        // begin until Credential Manager actually settles; a failure is explicitly retryable.
        val cleanupJob = processScope.launch {
            val cleared = try {
                credentials.clearCredentialState()
                true
            } catch (cancelled: CancellationException) {
                finishCleanup(generation, false, reason)
                throw cancelled
            } catch (_: Exception) {
                false
            }
            finishCleanup(generation, cleared, reason)
        }
        // A cancelled process dispatcher can prevent the body from starting altogether.
        // Do not leave an invented in-progress cleanup, and never let an old completion
        // modify a newer cleanup generation.
        cleanupJob.invokeOnCompletion { cause ->
            if (cause != null) finishCleanup(generation, false, reason)
        }
    }

    private fun finishCleanup(generation: Long, cleared: Boolean, reason: GoogleIdentityFailure?) {
        synchronized(lock) {
            if (!cleanupRunning || cleanupGeneration != generation) return
            val localSignedOut = runCatching { firebase.rawIdentity() == null }.getOrDefault(false)
            // Keep the current cleanup generation occupied throughout the foreign read.
            // A reentrant raw notification cannot launch a second generation and let
            // this older completion advertise readiness over it.
            if (!cleanupRunning || cleanupGeneration != generation) return
            cleanupRunning = false
            mutableStatus.value = when {
                !localSignedOut -> GoogleIdentityStatus(GoogleIdentityPhase.CLEANUP_FAILED,
                    GoogleIdentityFailure.FIREBASE_SIGN_OUT_FAILED)
                !processScope.isActive -> GoogleIdentityStatus(GoogleIdentityPhase.CLEANUP_FAILED,
                    GoogleIdentityFailure.PROCESS_UNAVAILABLE)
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
            revokeAcceptedLocked()
            epoch += 1
            startCleanupLocked(null)
        }
        notifyObservers()
    }

    /** Explicit retry of app-local Firebase/credential cleanup only; never opens sign-in UI. */
    fun retryCredentialCleanup(): Boolean {
        synchronized(lock) {
            if (!processScope.isActive || mutableStatus.value.phase != GoogleIdentityPhase.CLEANUP_FAILED ||
                accepted != null || attempt != null || cleanupRunning) return false
            startCleanupLocked(null)
        }
        notifyObservers()
        return true
    }
}


private fun GoogleIdentityStatus.presentation(): ClientAuthStatus = ClientAuthStatus(
    phase = when (phase) {
        GoogleIdentityPhase.READY -> ClientAuthPhase.READY
        GoogleIdentityPhase.CHOOSING_ACCOUNT -> ClientAuthPhase.SELECTING
        GoogleIdentityPhase.EXCHANGING -> ClientAuthPhase.EXCHANGING
        GoogleIdentityPhase.WAITING_FOR_PREVIOUS_ATTEMPT -> ClientAuthPhase.WAITING
        GoogleIdentityPhase.CLEARING_CREDENTIAL_STATE -> ClientAuthPhase.CLEARING
        GoogleIdentityPhase.CLEANUP_FAILED -> ClientAuthPhase.CLEANUP_FAILED
        GoogleIdentityPhase.SIGNED_IN -> ClientAuthPhase.SIGNED_IN
    },
    issue = when (failure) {
        null -> null
        GoogleIdentityFailure.USER_CANCELLED -> ClientAuthIssue.CANCELLED
        GoogleIdentityFailure.NO_CREDENTIAL -> ClientAuthIssue.NO_CREDENTIAL
        GoogleIdentityFailure.PROVIDER_UNAVAILABLE, GoogleIdentityFailure.NO_ACTIVE_ACTIVITY -> ClientAuthIssue.PROVIDER_UNAVAILABLE
        GoogleIdentityFailure.ACCOUNT_NOT_AUTHORIZED -> ClientAuthIssue.WRONG_ACCOUNT
        GoogleIdentityFailure.INVALID_CREDENTIAL -> ClientAuthIssue.INVALID_CREDENTIAL
        GoogleIdentityFailure.AUTH_DEADLINE -> ClientAuthIssue.AUTH_DEADLINE
        GoogleIdentityFailure.SESSION_MISMATCH -> ClientAuthIssue.SESSION_MISMATCH
        GoogleIdentityFailure.FIREBASE_SIGN_OUT_FAILED -> ClientAuthIssue.LOCAL_SIGN_OUT_FAILED
        GoogleIdentityFailure.CREDENTIAL_CLEAR_FAILED -> ClientAuthIssue.CREDENTIAL_CLEAR_FAILED
        GoogleIdentityFailure.PROCESS_UNAVAILABLE -> ClientAuthIssue.PROCESS_UNAVAILABLE
        else -> ClientAuthIssue.AUTH_FAILED
    },
)
