package es.codeoverdose.taskify.googleidentity

import es.codeoverdose.taskify.client.ClientIdentity
import es.codeoverdose.taskify.client.ClientSubscription
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GoogleIdentitySessionTest {
    private val userA = RawFirebaseIdentity("synthetic-firebase-A", "synthetic-google-A")
    private val userB = RawFirebaseIdentity("synthetic-firebase-B", "synthetic-google-B")

    private class FakeCredentials : GoogleCredentialPort {
        var choice = CompletableDeferred<SelectedGoogleProof>()
        var clearGate: CompletableDeferred<Unit>? = null
        var clearFails = false
        var choices = 0
        var clears = 0
        override suspend fun choose(): SelectedGoogleProof {
            choices++
            return choice.await()
        }
        fun select(subject: String) {
            check(choice.complete(SelectedGoogleProof("synthetic-proof-only", subject)))
        }
        fun resetChoice() { choice = CompletableDeferred() }
        override suspend fun clearCredentialState() {
            clears++
            clearGate?.await()
            if (clearFails) error("synthetic credential cleanup failure")
        }
    }

    private class FakeAttempt : FirebaseGoogleAttempt {
        private val result = CompletableDeferred<RawFirebaseIdentity>()
        private val callbacks = mutableListOf<() -> Unit>()
        override val isSettled: Boolean get() = result.isCompleted
        override suspend fun awaitUser(): RawFirebaseIdentity = result.await()
        override fun whenSettled(listener: () -> Unit) {
            callbacks.add(listener)
            if (isSettled) listener()
        }
        fun success(identity: RawFirebaseIdentity) {
            check(result.complete(identity))
            replaySettlementCallback()
        }
        fun failure(reason: GoogleIdentityFailure) {
            check(result.completeExceptionally(GoogleIdentityException(reason)))
            replaySettlementCallback()
        }
        fun replaySettlementCallback() { callbacks.toList().forEach { it() } }
    }

    private class FakeFirebase(initial: RawFirebaseIdentity? = null) : FirebaseGooglePort {
        private var raw = initial
        var failSignOut = false
        var signOuts = 0
        var rawDuringStart: RawFirebaseIdentity? = null
        var onNextRawRead: (() -> Unit)? = null
        val attempts = mutableListOf<FakeAttempt>()
        val selectedSubjects = mutableListOf<String>()
        private val listeners = mutableSetOf<() -> Unit>()

        override fun rawIdentity(): RawFirebaseIdentity? {
            val hook = onNextRawRead
            onNextRawRead = null
            hook?.invoke()
            return raw
        }
        fun rawIdentityChanged(value: RawFirebaseIdentity?, notify: Boolean = true) {
            raw = value
            if (notify) signal()
        }
        fun signal() { listeners.toList().forEach { it() } }
        override fun signIn(proof: SelectedGoogleProof): FirebaseGoogleAttempt {
            selectedSubjects.add(proof.subject)
            val sdk = FakeAttempt().also { attempts.add(it) }
            rawDuringStart?.also { rawIdentityChanged(it) }
            return sdk
        }
        override fun signOut() {
            signOuts++
            if (failSignOut) error("synthetic local sign-out failure")
            rawIdentityChanged(null)
        }
        override fun observe(changed: () -> Unit): ClientSubscription {
            listeners.add(changed)
            return ClientSubscription { listeners.remove(changed) }
        }
    }

    private class Fixture(scope: CoroutineScope, initial: RawFirebaseIdentity? = null, policy: GoogleOwnerPolicy? = null,
        revoked: (ClientIdentity) -> Unit = {}, claimed: (ClientIdentity) -> Unit = {}) {
        val credentials = FakeCredentials()
        val firebase = FakeFirebase(initial)
        val session = GoogleIdentitySession(credentials, firebase, scope, exchangeDeadlineMillis = 1_000, ownerPolicy = policy, onAcceptedRevoked = revoked, onAcceptedClaimed = claimed)
        fun phase() = session.status.value.phase
        fun failure() = session.status.value.failure
    }

    private fun TestScope.fixture(initial: RawFirebaseIdentity? = null) = Fixture(backgroundScope, initial)

    private suspend fun refusal(session: GoogleIdentitySession, key: String = GOOGLE_LOGIN_KEY): GoogleIdentityFailure {
        return try {
            session.login(key)
            throw AssertionError("Unexpected accepted identity")
        } catch (failure: GoogleIdentityException) { failure.failure }
    }

    private fun failure(result: Result<ClientIdentity>): GoogleIdentityFailure {
        return (checkNotNull(result.exceptionOrNull()) as GoogleIdentityException).failure
    }

    private suspend fun TestScope.accept(f: Fixture, identity: RawFirebaseIdentity): ClientIdentity {
        f.credentials.resetChoice()
        val task = async { f.session.login(GOOGLE_LOGIN_KEY) }
        runCurrent()
        assertEquals(GoogleIdentityPhase.CHOOSING_ACCOUNT, f.phase())
        f.credentials.select(checkNotNull(identity.googleSubject))
        runCurrent()
        val pending = f.firebase.attempts.last()
        assertEquals(GoogleIdentityPhase.EXCHANGING, f.phase())
        assertNull(f.session.current())
        f.firebase.rawIdentityChanged(identity)
        assertNull("A raw SDK user before Task confirmation is not an accepted identity", f.session.current())
        pending.success(identity)
        runCurrent()
        return task.await()
    }

    @Test fun personalOwnerPolicyRejectsOtherSubjectBeforeAnyFirebaseExchange(): Unit = runTest {
        val f = Fixture(backgroundScope, policy = GoogleOwnerPolicy(userA.uid, checkNotNull(userA.googleSubject)))
        val operation = async { runCatching { f.session.login(GOOGLE_LOGIN_KEY) } }
        runCurrent()
        f.credentials.select(checkNotNull(userB.googleSubject))
        runCurrent()
        assertEquals(GoogleIdentityFailure.ACCOUNT_NOT_AUTHORIZED, failure(operation.await()))
        assertEquals(0, f.firebase.attempts.size)
        assertNull(f.session.current())
        assertNull(f.session.claim())
        assertEquals(1, f.credentials.clears)
        assertEquals(GoogleIdentityPhase.READY, f.phase())
        val valid = accept(f, userA)
        assertEquals(userA.uid, valid.uid)
    }

    @Test fun personalOwnerPolicyRejectsUnexpectedFirebaseUidEvenWithSameGoogleSubject(): Unit = runTest {
        val f = Fixture(backgroundScope, policy = GoogleOwnerPolicy(userA.uid, checkNotNull(userA.googleSubject)))
        val operation = async { runCatching { f.session.login(GOOGLE_LOGIN_KEY) } }
        runCurrent()
        f.credentials.select(checkNotNull(userA.googleSubject))
        runCurrent()
        val wrongUid = userA.copy(uid = userB.uid)
        f.firebase.rawIdentityChanged(wrongUid)
        f.firebase.attempts.single().success(wrongUid)
        runCurrent()
        assertEquals(GoogleIdentityFailure.ACCOUNT_NOT_AUTHORIZED, failure(operation.await()))
        assertNull(f.session.current())
        assertNull(f.session.claim())
        assertNull(f.firebase.rawIdentity())
        assertEquals(GoogleIdentityPhase.READY, f.phase())
        assertEquals(userA.uid, accept(f, userA).uid)
    }

    @Test fun constructionAndClaimDoNotLaunchProviderOrAcceptRawProjection(): Unit = runTest {
        val f = fixture()
        runCurrent()
        assertNull(f.session.current())
        assertNull(f.session.claim())
        assertEquals(GoogleIdentityPhase.READY, f.phase())
        assertEquals(GoogleIdentityFailure.INVALID_REQUEST, refusal(f.session, "not-google"))
        assertEquals(0, f.credentials.choices)
        assertEquals(0, f.credentials.clears)
        assertTrue(f.firebase.attempts.isEmpty())
    }

    @Test fun exactUidAndGoogleSubjectAreAcceptedOnlyAfterSdkResultAndFreshLease(): Unit = runTest {
        val f = fixture()
        val observed = mutableListOf<ClientIdentity?>()
        val observer = f.session.observe { observed.add(it) }
        val initial = accept(f, userA)
        assertEquals(userA.uid, initial.uid)
        assertEquals(GOOGLE_LOGIN_KEY, initial.loginKey)
        assertEquals(listOf(userA.googleSubject), f.firebase.selectedSubjects)
        assertEquals(initial, f.session.current())
        assertEquals(GoogleIdentityPhase.SIGNED_IN, f.phase())
        assertTrue(observed.contains(initial))
        val claimed = checkNotNull(f.session.claim())
        assertTrue(claimed.lease > initial.lease)
        f.session.signOut(initial)
        assertEquals(claimed, f.session.current())
        assertEquals(0, f.firebase.signOuts)
        f.session.signOut(claimed)
        assertNull(f.session.current())
        assertNull(f.firebase.rawIdentity())
        assertEquals(GoogleIdentityPhase.CLEARING_CREDENTIAL_STATE, f.phase())
        runCurrent()
        assertEquals(1, f.credentials.clears)
        assertEquals(GoogleIdentityPhase.READY, f.phase())
        val fresh = accept(f, userA)
        assertTrue(fresh.lease > claimed.lease)
        f.session.signOut(claimed)
        assertEquals(fresh, f.session.current())
        observer.close()
    }

    @Test fun restoredRawFirebaseUserCannotClaimAndMustClearBeforeChooser(): Unit = runTest {
        val f = fixture(userA)
        assertNull(f.session.current())
        assertNull(f.session.claim())
        assertNull(f.firebase.rawIdentity())
        assertEquals(GoogleIdentityPhase.CLEARING_CREDENTIAL_STATE, f.phase())
        assertEquals(GoogleIdentityFailure.BUSY, refusal(f.session))
        assertEquals(0, f.credentials.choices)
        runCurrent()
        assertEquals(1, f.firebase.signOuts)
        assertEquals(1, f.credentials.clears)
        assertEquals(GoogleIdentityPhase.READY, f.phase())
        assertNull(f.session.current())
    }

    @Test fun chooserCancellationIsFactualAndNeverExchangesCredential(): Unit = runTest {
        val f = fixture()
        val login = async { runCatching { f.session.login(GOOGLE_LOGIN_KEY) } }
        runCurrent()
        f.credentials.choice.completeExceptionally(GoogleIdentityException(GoogleIdentityFailure.USER_CANCELLED))
        runCurrent()
        assertEquals(GoogleIdentityFailure.USER_CANCELLED, failure(login.await()))
        assertTrue(f.firebase.attempts.isEmpty())
        assertNull(f.firebase.rawIdentity())
        assertNull(f.session.current())
        assertEquals(GoogleIdentityPhase.READY, f.phase())
        assertEquals(GoogleIdentityFailure.USER_CANCELLED, f.failure())
    }

    @Test fun lifecycleCancellationDuringChooserCannotStartSdkAfterLateSelection(): Unit = runTest {
        val f = fixture()
        val login = launch { f.session.login(GOOGLE_LOGIN_KEY) }
        runCurrent()
        login.cancelAndJoin()
        assertEquals(GoogleIdentityPhase.WAITING_FOR_PREVIOUS_ATTEMPT, f.phase())
        assertEquals(GoogleIdentityFailure.BUSY, refusal(f.session))
        assertEquals(1, f.credentials.choices)
        assertEquals(0, f.credentials.clears)
        // The independent provider chooser still owns its terminal response. No late
        // proof can be exchanged, and cleanup/relogin wait for that actual response.
        f.credentials.select(checkNotNull(userA.googleSubject))
        runCurrent()
        assertTrue(f.firebase.attempts.isEmpty())
        assertEquals(1, f.credentials.clears)
        assertNull(f.session.current())
        assertEquals(GoogleIdentityPhase.READY, f.phase())
        assertEquals(userB.uid, accept(f, userB).uid)
    }

    @Test fun cancelledCallerWaitsForActualLateProviderFailureBeforeClearing(): Unit = runTest {
        val f = fixture()
        val login = launch { f.session.login(GOOGLE_LOGIN_KEY) }
        runCurrent()
        login.cancelAndJoin()
        assertEquals(GoogleIdentityPhase.WAITING_FOR_PREVIOUS_ATTEMPT, f.phase())
        assertEquals(GoogleIdentityFailure.BUSY, refusal(f.session))
        assertEquals(0, f.credentials.clears)
        f.credentials.choice.completeExceptionally(GoogleIdentityException(GoogleIdentityFailure.PROVIDER_FAILURE))
        runCurrent()
        assertEquals(GoogleIdentityPhase.READY, f.phase())
        assertEquals(1, f.credentials.clears)
        assertTrue(f.firebase.attempts.isEmpty())
        assertEquals(userB.uid, accept(f, userB).uid)
    }

    @Test fun alreadyCancelledCallerCannotBeginChooserOrCleanup(): Unit = runTest {
        val f = fixture()
        val login = launch {
            currentCoroutineContext().cancel()
            f.session.login(GOOGLE_LOGIN_KEY)
        }
        runCurrent()
        login.join()
        assertNull(f.session.current())
        assertEquals(GoogleIdentityPhase.READY, f.phase())
        assertEquals(0, f.credentials.choices)
        assertEquals(0, f.credentials.clears)
    }

    @Test fun cancellationDuringPreExchangeRawReadCannotSubmitSdkCredential(): Unit = runTest {
        val f = fixture()
        val login = launch { f.session.login(GOOGLE_LOGIN_KEY) }
        runCurrent()
        f.firebase.onNextRawRead = { login.cancel() }
        f.credentials.select(checkNotNull(userA.googleSubject))
        runCurrent()
        login.join()
        assertTrue(f.firebase.attempts.isEmpty())
        assertNull(f.session.current())
        assertNull(f.session.claim())
        assertEquals(GoogleIdentityPhase.READY, f.phase())
        assertEquals(userB.uid, accept(f, userB).uid)
    }

    @Test fun cancellationDuringFinalRawReadDoesNotPublishOrClaimAccount(): Unit = runTest {
        val f = fixture()
        val observed = mutableListOf<ClientIdentity?>()
        val subscription = f.session.observe { observed.add(it) }
        val login = launch { f.session.login(GOOGLE_LOGIN_KEY) }
        runCurrent()
        f.credentials.select(checkNotNull(userA.googleSubject))
        runCurrent()
        f.firebase.rawIdentityChanged(userA)
        f.firebase.onNextRawRead = { login.cancel() }
        f.firebase.attempts.single().success(userA)
        runCurrent()
        login.join()
        assertTrue(observed.none { it != null })
        assertNull(f.session.current())
        assertNull(f.session.claim())
        assertNull(f.firebase.rawIdentity())
        assertEquals(GoogleIdentityPhase.READY, f.phase())
        assertEquals(userB.uid, accept(f, userB).uid)
        subscription.close()
    }

    @Test fun queuedPrivateSdkReceiptCannotBeClaimedBeforeCallerDelivery(): Unit = runTest {
        val f = fixture()
        val observed = mutableListOf<ClientIdentity?>()
        val subscription = f.session.observe { observed.add(it) }
        val login = launch { f.session.login(GOOGLE_LOGIN_KEY) }
        runCurrent()
        f.credentials.select(checkNotNull(userA.googleSubject))
        runCurrent()
        f.firebase.rawIdentityChanged(userA)
        val oldSdk = f.firebase.attempts.single()
        oldSdk.success(userA)
        // The SDK deferred has completed but the waiting caller's continuation is still
        // queued on the test dispatcher. No provisional accepted/writable lease exists.
        assertTrue(oldSdk.isSettled)
        assertEquals(GoogleIdentityPhase.EXCHANGING, f.phase())
        assertNull(f.session.current())
        assertNull(f.session.claim())
        login.cancel()
        runCurrent()
        login.join()
        assertTrue(observed.none { it != null })
        assertNull(f.session.current())
        assertNull(f.firebase.rawIdentity())
        assertEquals(GoogleIdentityPhase.READY, f.phase())
        val fresh = accept(f, userB)
        oldSdk.replaySettlementCallback()
        runCurrent()
        assertEquals(fresh, f.session.current())
        subscription.close()
    }

    @Test fun cancelledQueuedProcessChooserNeverLaunchesAndSettlesBeforeCleanup(): Unit = runTest {
        // Deliberately freeze the independent process dispatcher while the caller queues
        // its LAZY chooser; no account selection is permitted after caller cancellation.
        val processScheduler = TestCoroutineScheduler()
        val process = CoroutineScope(SupervisorJob() + StandardTestDispatcher(processScheduler))
        try {
            val f = Fixture(process)
            val login = launch { f.session.login(GOOGLE_LOGIN_KEY) }
            runCurrent()
            assertEquals(GoogleIdentityPhase.CHOOSING_ACCOUNT, f.phase())
            assertEquals(0, f.credentials.choices)
            login.cancelAndJoin()
            assertEquals(GoogleIdentityPhase.WAITING_FOR_PREVIOUS_ATTEMPT, f.phase())
            assertEquals(GoogleIdentityFailure.BUSY, refusal(f.session))
            assertEquals(0, f.credentials.clears)
            processScheduler.runCurrent()
            assertEquals(0, f.credentials.choices)
            assertTrue(f.firebase.attempts.isEmpty())
            assertEquals(1, f.credentials.clears)
            assertEquals(GoogleIdentityPhase.READY, f.phase())
        } finally {
            process.cancel()
            processScheduler.runCurrent()
        }
    }

    @Test fun cancelledProcessBeforeCleanupBodyStartsCannotRemainClearingOrOpenAnotherChooser(): Unit = runTest {
        val lifetime = SupervisorJob()
        val process = CoroutineScope(lifetime + StandardTestDispatcher(testScheduler))
        try {
            val f = Fixture(process)
            val accepted = accept(f, userA)
            f.session.signOut(accepted)
            assertNull(f.firebase.rawIdentity())
            assertEquals(GoogleIdentityPhase.CLEARING_CREDENTIAL_STATE, f.phase())
            // The cleanup launch is queued but has not called the credential provider.
            assertEquals(0, f.credentials.clears)
            lifetime.cancel()
            runCurrent()
            assertEquals(GoogleIdentityPhase.CLEANUP_FAILED, f.phase())
            assertEquals(GoogleIdentityFailure.PROCESS_UNAVAILABLE, f.failure())
            assertNull(f.session.current())
            assertFalse(f.session.retryCredentialCleanup())
            assertEquals(GoogleIdentityFailure.PROCESS_UNAVAILABLE, refusal(f.session))
            assertEquals(1, f.credentials.choices)
            assertEquals(0, f.credentials.clears)
        } finally {
            process.cancel()
            runCurrent()
        }
    }

    @Test fun deadProcessWhileSdkWaitsNeverPublishesLateSuccessfulIdentity(): Unit = runTest {
        val lifetime = SupervisorJob()
        val process = CoroutineScope(lifetime + StandardTestDispatcher(testScheduler))
        try {
            val f = Fixture(process)
            val login = async { runCatching { f.session.login(GOOGLE_LOGIN_KEY) } }
            runCurrent()
            f.credentials.select(checkNotNull(userA.googleSubject))
            runCurrent()
            val sdk = f.firebase.attempts.single()
            lifetime.cancel()
            runCurrent()
            assertNull(f.session.current())
            assertEquals(GoogleIdentityFailure.PROCESS_UNAVAILABLE, refusal(f.session))
            f.firebase.rawIdentityChanged(userA)
            sdk.success(userA)
            runCurrent()
            assertEquals(GoogleIdentityFailure.PROCESS_UNAVAILABLE, failure(login.await()))
            assertNull(f.session.current())
            assertNull(f.firebase.rawIdentity())
            assertEquals(GoogleIdentityPhase.CLEANUP_FAILED, f.phase())
            assertEquals(GoogleIdentityFailure.PROCESS_UNAVAILABLE, f.failure())
        } finally {
            process.cancel()
            runCurrent()
        }
    }

    @Test fun unexpectedRawIdentityDuringChooserKeepsOriginalSlotUntilCallerReturns(): Unit = runTest {
        val f = fixture()
        val original = async { runCatching { f.session.login(GOOGLE_LOGIN_KEY) } }
        runCurrent()
        f.firebase.rawIdentityChanged(userB)
        assertNull(f.session.current())
        assertNull(f.firebase.rawIdentity())
        assertEquals(GoogleIdentityPhase.WAITING_FOR_PREVIOUS_ATTEMPT, f.phase())
        assertEquals(GoogleIdentityFailure.BUSY, refusal(f.session))
        assertEquals(1, f.credentials.choices)
        f.credentials.select(checkNotNull(userA.googleSubject))
        runCurrent()
        assertEquals(GoogleIdentityFailure.SESSION_MISMATCH, failure(original.await()))
        assertTrue(f.firebase.attempts.isEmpty())
        assertEquals(GoogleIdentityPhase.READY, f.phase())
    }

    @Test fun deadlineKeepsSdkSlotUntilLateSuccessAndOldCallbackCannotRevokeFreshAccount(): Unit = runTest {
        val f = fixture()
        val original = async { runCatching { f.session.login(GOOGLE_LOGIN_KEY) } }
        runCurrent()
        f.credentials.select(checkNotNull(userA.googleSubject))
        runCurrent()
        val oldSdk = f.firebase.attempts.single()
        advanceTimeBy(1_001)
        runCurrent()
        assertEquals(GoogleIdentityFailure.AUTH_DEADLINE, failure(original.await()))
        assertEquals(GoogleIdentityPhase.WAITING_FOR_PREVIOUS_ATTEMPT, f.phase())
        assertEquals(GoogleIdentityFailure.BUSY, refusal(f.session))
        assertEquals(1, f.credentials.choices)
        assertEquals(0, f.credentials.clears)

        // Firebase may really sign in after the caller's deadline. The raw user must
        // never publish, and the original SDK terminal callback still owns cleanup.
        f.firebase.rawIdentityChanged(userA)
        assertNull(f.session.current())
        assertNull(f.firebase.rawIdentity())
        oldSdk.success(userA)
        runCurrent()
        assertEquals(GoogleIdentityPhase.READY, f.phase())
        assertEquals(1, f.credentials.clears)

        val fresh = accept(f, userB)
        val signOutCount = f.firebase.signOuts
        oldSdk.replaySettlementCallback()
        f.firebase.signal()
        runCurrent()
        assertEquals(fresh, f.session.current())
        assertEquals(userB, f.firebase.rawIdentity())
        assertEquals(signOutCount, f.firebase.signOuts)
    }

    @Test fun lifecycleCancellationDuringSdkDoesNotReleasePendingAttempt(): Unit = runTest {
        val f = fixture()
        val login = launch { f.session.login(GOOGLE_LOGIN_KEY) }
        runCurrent()
        f.credentials.select(checkNotNull(userA.googleSubject))
        runCurrent()
        val submitted = f.firebase.attempts.single()
        login.cancelAndJoin()
        assertEquals(GoogleIdentityPhase.WAITING_FOR_PREVIOUS_ATTEMPT, f.phase())
        assertEquals(GoogleIdentityFailure.BUSY, refusal(f.session))
        assertEquals(0, f.credentials.clears)
        f.firebase.rawIdentityChanged(userA)
        submitted.success(userA)
        runCurrent()
        assertNull(f.session.current())
        assertNull(f.firebase.rawIdentity())
        assertEquals(GoogleIdentityPhase.READY, f.phase())
        assertEquals(userB.uid, accept(f, userB).uid)
    }

    @Test fun sdkCancellationAndFailureAreExpectedFailuresNotLifecycleCancellation(): Unit = runTest {
        for (reason in listOf(GoogleIdentityFailure.SDK_CANCELLED, GoogleIdentityFailure.AUTH_FAILED)) {
            val f = fixture()
            val login = async { runCatching { f.session.login(GOOGLE_LOGIN_KEY) } }
            runCurrent()
            f.credentials.select(checkNotNull(userA.googleSubject))
            runCurrent()
            f.firebase.attempts.single().failure(reason)
            runCurrent()
            assertEquals(reason, failure(login.await()))
            assertNull(f.session.current())
            assertEquals(GoogleIdentityPhase.READY, f.phase())
        }
    }

    @Test fun mismatchedFirebaseUidGoogleSubjectOrMissingProviderNeverBecomesAccepted(): Unit = runTest {
        val cases = listOf(
            userB to userB,
            userA to RawFirebaseIdentity("different-firebase-uid", userA.googleSubject),
            RawFirebaseIdentity(userA.uid, null) to RawFirebaseIdentity(userA.uid, null),
            userA to RawFirebaseIdentity(userA.uid, userB.googleSubject),
        )
        for ((result, raw) in cases) {
            val f = fixture()
            val login = async { runCatching { f.session.login(GOOGLE_LOGIN_KEY) } }
            runCurrent()
            f.credentials.select(checkNotNull(userA.googleSubject))
            runCurrent()
            val sdk = f.firebase.attempts.single()
            f.firebase.rawIdentityChanged(raw)
            assertNull(f.session.current())
            sdk.success(result)
            runCurrent()
            assertEquals(GoogleIdentityFailure.SESSION_MISMATCH, failure(login.await()))
            assertNull(f.session.current())
            assertNull(f.firebase.rawIdentity())
            assertEquals(GoogleIdentityPhase.READY, f.phase())
        }
    }

    @Test fun foreignRawChangeFencesOldLeaseEvenBeforeNotification(): Unit = runTest {
        val f = fixture()
        val old = accept(f, userA)
        f.firebase.rawIdentityChanged(RawFirebaseIdentity(userA.uid, userB.googleSubject), notify = false)
        assertNull(f.session.current())
        assertNull(f.session.claim())
        f.session.signOut(old)
        f.firebase.signal()
        runCurrent()
        assertNull(f.firebase.rawIdentity())
        assertEquals(GoogleIdentityPhase.READY, f.phase())
        assertNull(f.session.current())
    }

    @Test fun immediateRawMatchingSubjectDuringSdkStartIsNotYetAnAcceptedSession(): Unit = runTest {
        val f = fixture()
        f.firebase.rawDuringStart = userA
        val login = async { f.session.login(GOOGLE_LOGIN_KEY) }
        runCurrent()
        f.credentials.select(checkNotNull(userA.googleSubject))
        runCurrent()
        assertNull(f.session.current())
        assertEquals(GoogleIdentityPhase.EXCHANGING, f.phase())
        f.firebase.attempts.single().success(userA)
        runCurrent()
        assertEquals(userA.uid, login.await().uid)
    }

    @Test fun logoutClearsLocalAuthImmediatelyAndBlocksNewChoiceUntilProviderSettles(): Unit = runTest {
        val f = fixture()
        val current = accept(f, userA)
        val clear = CompletableDeferred<Unit>()
        f.credentials.clearGate = clear
        f.session.signOut(current)
        assertNull(f.session.current())
        assertNull(f.firebase.rawIdentity())
        runCurrent()
        assertEquals(1, f.credentials.clears)
        assertEquals(GoogleIdentityPhase.CLEARING_CREDENTIAL_STATE, f.phase())
        assertEquals(GoogleIdentityFailure.BUSY, refusal(f.session))
        assertEquals(1, f.credentials.choices)
        clear.complete(Unit)
        runCurrent()
        assertEquals(GoogleIdentityPhase.READY, f.phase())
        assertEquals(userB.uid, accept(f, userB).uid)
    }

    @Test fun credentialCleanupFailureIsNotSuccessAndRequiresExplicitRetry(): Unit = runTest {
        val f = fixture()
        val current = accept(f, userA)
        f.credentials.clearFails = true
        f.session.signOut(current)
        runCurrent()
        assertNull(f.session.current())
        assertNull(f.firebase.rawIdentity())
        assertEquals(GoogleIdentityPhase.CLEANUP_FAILED, f.phase())
        assertEquals(GoogleIdentityFailure.CREDENTIAL_CLEAR_FAILED, f.failure())
        assertEquals(GoogleIdentityFailure.CREDENTIAL_CLEAR_FAILED, refusal(f.session))
        assertEquals(1, f.credentials.choices)
        f.firebase.rawIdentityChanged(userB)
        runCurrent()
        assertEquals("No automatic provider cleanup retry", 1, f.credentials.clears)
        assertEquals(GoogleIdentityPhase.CLEANUP_FAILED, f.phase())
        assertNull(f.firebase.rawIdentity())
        f.credentials.clearFails = false
        assertTrue(f.session.retryCredentialCleanup())
        runCurrent()
        assertEquals(2, f.credentials.clears)
        assertEquals(GoogleIdentityPhase.READY, f.phase())
        assertFalse(f.session.retryCredentialCleanup())
        assertEquals(userB.uid, accept(f, userB).uid)
    }

    @Test fun failedFirebaseLocalSignoutRemainsExplicitlyBlockedEvenIfCredentialClearSucceeds(): Unit = runTest {
        val f = fixture()
        val current = accept(f, userA)
        f.firebase.failSignOut = true
        f.session.signOut(current)
        runCurrent()
        assertNull(f.session.current())
        assertEquals(userA, f.firebase.rawIdentity())
        assertEquals(GoogleIdentityPhase.CLEANUP_FAILED, f.phase())
        assertEquals(GoogleIdentityFailure.FIREBASE_SIGN_OUT_FAILED, f.failure())
        assertEquals(GoogleIdentityFailure.FIREBASE_SIGN_OUT_FAILED, refusal(f.session))
        f.firebase.failSignOut = false
        assertTrue(f.session.retryCredentialCleanup())
        runCurrent()
        assertNull(f.firebase.rawIdentity())
        assertEquals(GoogleIdentityPhase.READY, f.phase())
    }

    @Test fun localProjectionBoundaryIsSynchronousForClaimAndObservedRawLoss(): Unit = runTest {
        val revoked = mutableListOf<ClientIdentity>()
        val claimed = mutableListOf<ClientIdentity>()
        val f = Fixture(backgroundScope, revoked = { revoked.add(it) }, claimed = { claimed.add(it) })
        val first = accept(f, userA)
        val next = checkNotNull(f.session.claim())
        assertTrue(next.lease > first.lease)
        // No coroutine/queued observer was run between claim and these assertions.
        assertEquals(listOf(next), claimed)
        assertTrue(revoked.isEmpty())
        f.session.signOut(first)
        assertTrue(revoked.isEmpty())
        f.firebase.rawIdentityChanged(userB, notify = false)
        assertNull(f.session.current())
        assertEquals(listOf(next), revoked)
        // The raw SDK callback is deliberately withheld until the local grant is invalid.
        f.firebase.signal()
        runCurrent()
        assertNull(f.session.current())
        assertTrue(revoked.all { it == next })
    }

    @Test fun detachedObserverDoesNotReceiveQueuedIdentity(): Unit = runTest {
        val f = fixture()
        var notifications = 0
        val observer = f.session.observe { notifications++ }
        observer.close()
        runCurrent()
        accept(f, userA)
        assertEquals(0, notifications)
    }
}
