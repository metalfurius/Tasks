package es.codeoverdose.taskify.googleidentity

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Parcel
import androidx.credentials.CustomCredential
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.android.gms.tasks.CancellationTokenSource
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.gms.tasks.Tasks
import com.google.android.libraries.identity.googleid.GetGoogleIdOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.AdditionalUserInfo
import com.google.firebase.auth.AuthCredential
import com.google.firebase.auth.AuthResult
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger

/** Only SDK object construction and local Google Tasks. No initialized Firebase project,
 * actual CredentialManager chooser, sign-in call, Google account, or network request. */
@RunWith(AndroidJUnit4::class)
class GoogleSdkConstructionTest {
    // Deliberately synthetic metadata, not a real OAuth client ID or token.
    private val webId = "123456789-" + "synthetic-taskify.apps.googleusercontent.com"
    private val subject = "123456789012345678901"
    private val nonce = "synthetic-request-nonce"

    private fun jwt(payload: JSONObject): String {
        val encoder = Base64.getUrlEncoder().withoutPadding()
        val header = JSONObject().put("alg", "RS256").put("typ", "JWT")
        // An intentionally UNTRUSTED synthetic JWT-shaped document. No private signing
        // key, real credential, signature forgery, or transmission to Firebase.
        return listOf(header.toString(), payload.toString(), "not-a-signature").joinToString(".") {
            encoder.encodeToString(it.toByteArray(Charsets.UTF_8))
        }
    }

    private fun proofCredential(claimNonce: String?): GoogleIdTokenCredential {
        val payload = JSONObject().put("sub", subject).put("iss", "https://accounts.google.com")
            .put("aud", webId).put("email", "synthetic-only@example.invalid")
            .put("iat", java.time.Instant.now().epochSecond - 10).put("exp", java.time.Instant.now().epochSecond + 60)
        if (claimNonce != null) payload.put("nonce", claimNonce)
        return GoogleIdTokenCredential.Builder()
            .setId("synthetic-only@example.invalid")
            .setIdToken(jwt(payload))
            .build()
    }

    @Test fun syntheticTestProcessHasNoInternetPermissionOrConfiguredFirebaseApp() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        for (context in listOf(instrumentation.targetContext, instrumentation.context).distinctBy { it.packageName }) {
            assertEquals(PackageManager.PERMISSION_DENIED, context.checkSelfPermission(Manifest.permission.INTERNET))
            val pkg = if (Build.VERSION.SDK_INT >= 33) {
                context.packageManager.getPackageInfo(context.packageName,
                    PackageManager.PackageInfoFlags.of(PackageManager.GET_PROVIDERS.toLong()))
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PROVIDERS)
            }
            assertTrue("No auto-initialising Firebase provider in the installed synthetic APK",
                pkg.providers.orEmpty().none { it.name == "com.google.firebase.provider.FirebaseInitProvider" })
            assertTrue(FirebaseApp.getApps(context).isEmpty())
        }
    }

    @Test fun actualGooglePickerRequestHasOneExplicitOptionFreshNonceAndNoAutoSelect() {
        val first = GoogleCredentialCodec.freshNonce()
        val second = GoogleCredentialCodec.freshNonce()
        assertNotEquals(first, second)
        assertEquals(32, Base64.getUrlDecoder().decode(first).size)
        val request = GoogleCredentialCodec.request(webId, first)
        val option = request.credentialOptions.single() as GetGoogleIdOption
        assertEquals(webId, option.serverClientId)
        assertEquals(first, option.nonce)
        assertEquals(GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL, option.type)
        assertFalse(option.isAutoSelectAllowed)
        assertFalse(option.autoSelectEnabled)
        assertFalse(option.filterByAuthorizedAccounts)
        assertFalse(option.requestVerifiedPhoneNumber)
        assertNull(option.linkedServiceId)
    }

    @Test fun actualGoogleIdSdkUniqueSubjectAndNonceFeedLocalGoogleAuthCredentialNotEmail() {
        val proof = GoogleCredentialCodec.decode(proofCredential(nonce), nonce)
        assertEquals(subject, proof.subject)
        assertEquals("SelectedGoogleProof(redacted)", proof.toString())
        // Construct only: this cannot authenticate a fake token and is NEVER submitted.
        val credential = GoogleCredentialCodec.firebaseCredential(proof)
        assertEquals(GoogleAuthProvider.PROVIDER_ID, credential.provider)
        assertEquals(GoogleAuthProvider.GOOGLE_SIGN_IN_METHOD, credential.signInMethod)
    }

    @Test fun wrongTypeMalformedOrDifferentNonceCannotReachFirebaseExchange() {
        val invalidType = CustomCredential("synthetic-invalid-type", Bundle())
        val malformed = CustomCredential(GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL, Bundle())
        for (credential in listOf(invalidType, malformed, proofCredential("wrong-nonce"), proofCredential(null))) {
            assertEquals(GoogleIdentityFailure.INVALID_CREDENTIAL,
                assertThrows(GoogleIdentityException::class.java) {
                    GoogleCredentialCodec.decode(credential, nonce)
                }.failure)
        }
    }

    @Test fun deploymentMetadataIsExplicitAndHostWithoutCurrentActivityCannotOpenProvider() {
        val config = GoogleIdentityConfiguration("synthetic-project-only", "1:123456789:android:abcd", webId)
        assertEquals("GoogleIdentityConfiguration(redacted)", config.toString())
        assertEquals(GoogleIdentityFailure.CONFIGURATION_MISMATCH,
            assertThrows(GoogleIdentityException::class.java) {
                GoogleIdentityConfiguration("demo-local-only", "1:123456789:android:abcd", webId)
            }.failure)
        assertEquals(GoogleIdentityFailure.CONFIGURATION_MISMATCH,
            assertThrows(GoogleIdentityException::class.java) {
                GoogleIdentityConfiguration("synthetic-project-only", "", "")
            }.failure)
        assertEquals(GoogleIdentityFailure.NO_ACTIVE_ACTIVITY,
            assertThrows(GoogleIdentityException::class.java) {
                GoogleLoginHost().requireForegroundActivity()
            }.failure)
    }

    @Test fun actualGoogleTaskTerminalCallbackSurvivesCallerCancellation(): Unit = runBlocking {
        val source = TaskCompletionSource<AuthResult>()
        val attempt = AndroidFirebaseAttempt(source.task)
        val settled = AtomicInteger()
        attempt.whenSettled { settled.incrementAndGet() }
        val waiting = launch { attempt.awaitUser() }
        yield()
        waiting.cancelAndJoin()
        assertFalse(attempt.isSettled)
        assertEquals(0, settled.get())
        source.setException(IllegalStateException("synthetic SDK failure"))
        assertTrue(attempt.isSettled)
        assertEquals(1, settled.get())
        val failure = runCatching { attempt.awaitUser() }.exceptionOrNull() as GoogleIdentityException
        assertEquals(GoogleIdentityFailure.AUTH_FAILED, failure.failure)
    }

    @Test fun actualCancelledSdkTaskIsTypedFailureAndNotCoroutineLifecycle(): Unit = runBlocking {
        val cancellation = CancellationTokenSource()
        val task = TaskCompletionSource<AuthResult>(cancellation.token)
        val attempt = AndroidFirebaseAttempt(task.task)
        cancellation.cancel()
        val failure = runCatching { withTimeout(5_000) { attempt.awaitUser() } }.exceptionOrNull() as GoogleIdentityException
        assertEquals(GoogleIdentityFailure.SDK_CANCELLED, failure.failure)
        assertTrue(attempt.isSettled)
    }

    private class EmptyAuthResult : AuthResult {
        override fun getUser(): FirebaseUser? = null
        override fun getAdditionalUserInfo(): AdditionalUserInfo? = null
        override fun getCredential(): AuthCredential? = null
        override fun describeContents(): Int = 0
        override fun writeToParcel(dest: Parcel, flags: Int) = Unit
    }

    @Test fun successfulSdkTaskWithoutGoogleProviderAndUserIsNotAConfirmedIdentity(): Unit = runBlocking {
        val task = Tasks.forResult<AuthResult>(EmptyAuthResult())
        val failure = runCatching { AndroidFirebaseAttempt(task).awaitUser() }.exceptionOrNull() as GoogleIdentityException
        assertEquals(GoogleIdentityFailure.SESSION_MISMATCH, failure.failure)
    }
}
