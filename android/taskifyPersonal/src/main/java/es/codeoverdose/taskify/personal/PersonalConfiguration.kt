package es.codeoverdose.taskify.personal

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import es.codeoverdose.taskify.googleidentity.GoogleOwnerPolicy
import org.json.JSONObject
import java.security.MessageDigest
import java.util.Base64
import java.util.Locale

internal const val PERSONAL_PACKAGE = "es.codeoverdose.taskify"
internal const val FIXTURE_PACKAGE = "es.codeoverdose.taskify.personalfixture"
internal enum class PersonalMode { LIVE, FIXTURE }

internal data class InstalledIdentity(val packageName: String, val signingSha256: String) {
    companion object {
        @Suppress("DEPRECATION")
        fun read(context: Context): InstalledIdentity {
            val pm = context.packageManager
            val name = context.packageName
            val signatures = if (Build.VERSION.SDK_INT >= 28) {
                val information = if (Build.VERSION.SDK_INT >= 33)
                    pm.getPackageInfo(name, PackageManager.PackageInfoFlags.of(PackageManager.GET_SIGNING_CERTIFICATES.toLong()))
                else pm.getPackageInfo(name, PackageManager.GET_SIGNING_CERTIFICATES)
                val signing = checkNotNull(information.signingInfo)
                check(!signing.hasMultipleSigners()) { "Multiple installed signers are not supported" }
                signing.apkContentsSigners
            } else pm.getPackageInfo(name, PackageManager.GET_SIGNATURES).signatures
            val certificate = checkNotNull(signatures).single().toByteArray()
            val digest = MessageDigest.getInstance("SHA-256").digest(certificate)
                .joinToString("") { "%02x".format(Locale.ROOT, it.toInt() and 255) }
            return InstalledIdentity(name, digest)
        }
    }
}

/** Private client metadata, not a substitute for Firebase rules, secure key custody,
 * verification of the registered app/provider, or actual owner consent. No live defaults. */
internal data class PersonalConfiguration private constructor(
    val mode: PersonalMode,
    val applicationId: String,
    val projectId: String,
    val projectNumber: String,
    val firebaseApplicationId: String,
    val webOAuthClientId: String,
    val apiKey: String,
    val owner: GoogleOwnerPolicy,
    val signingSha256: String,
) {
    override fun toString(): String = "PersonalConfiguration(redacted)"

    fun verify(installed: InstalledIdentity): VerifiedPersonalConfiguration {
        val expectedPackage = if (mode == PersonalMode.LIVE) PERSONAL_PACKAGE else FIXTURE_PACKAGE
        check(applicationId == expectedPackage && installed.packageName == expectedPackage &&
            signingSha256.matches(Regex("[a-f0-9]{64}")) &&
            installed.signingSha256.lowercase(Locale.ROOT) == signingSha256) {
            "Installed app identity does not match the private configuration"
        }
        return VerifiedPersonalConfiguration(this)
    }

    companion object {
        private val fields = setOf("schemaVersion", "applicationId", "projectId", "projectNumber",
            "firebaseApplicationId", "webOAuthClientId", "apiKey", "ownerFirebaseUid", "ownerGoogleSubject", "signingSha256")
        fun parsePersonal(encoded: String): PersonalConfiguration {
            require(encoded.length in 1..24_000) { "Invalid private configuration" }
            val decoded = Base64.getDecoder().decode(encoded).toString(Charsets.UTF_8)
            require(decoded.length in 1..16_384)
            val value = JSONObject(decoded)
            require(value.keys().asSequence().toSet() == fields && value.opt("schemaVersion") == 1) { "Invalid private configuration schema" }
            fun field(key: String): String = (value.opt(key) as? String)?.takeIf { it.isNotBlank() && it.none(Char::isISOControl) }
                ?: error("Invalid private configuration field")
            val project = field("projectId")
            val number = field("projectNumber")
            val app = field("firebaseApplicationId")
            val oauth = field("webOAuthClientId")
            val apiKey = field("apiKey")
            val sha = field("signingSha256").lowercase(Locale.ROOT)
            require(field("applicationId") == PERSONAL_PACKAGE &&
                project.matches(Regex("[a-z][a-z0-9-]{4,28}[a-z0-9]")) && !project.startsWith("demo-") &&
                number.matches(Regex("[0-9]{1,30}")) &&
                app.matches(Regex("1:" + number + ":android:[A-Za-z0-9]+")) &&
                oauth.matches(Regex(number + "-[A-Za-z0-9_-]+\\.apps\\.googleusercontent\\.com")) &&
                apiKey.length in 20..256 && apiKey.none(Char::isWhitespace) &&
                sha.matches(Regex("[a-f0-9]{64}"))) { "Private registration fields do not match" }
            return PersonalConfiguration(PersonalMode.LIVE, PERSONAL_PACKAGE, project, number, app, oauth,
                apiKey, GoogleOwnerPolicy(field("ownerFirebaseUid"), field("ownerGoogleSubject")), sha)
        }

        // No network credentials. The fixture can verify its own installed package and certificate,
        // but cannot construct an AndroidPersonalRuntime (mode and exact package are checked again).
        fun fixture(installed: InstalledIdentity): PersonalConfiguration = PersonalConfiguration(
            PersonalMode.FIXTURE, FIXTURE_PACKAGE, "synthetic-fixture", "0", "not-configured",
            "not-configured", "not-configured", GoogleOwnerPolicy("synthetic-personal-owner", "synthetic-google-subject"),
            installed.signingSha256.lowercase(Locale.ROOT),
        )
    }
}

internal class VerifiedPersonalConfiguration internal constructor(val value: PersonalConfiguration) {
    override fun toString(): String = "VerifiedPersonalConfiguration(redacted)"
}
