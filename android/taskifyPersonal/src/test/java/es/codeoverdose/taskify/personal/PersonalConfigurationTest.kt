package es.codeoverdose.taskify.personal

import es.codeoverdose.taskify.client.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class PersonalConfigurationTest {
    private val signer = "ab".repeat(32)
    private val installed = InstalledIdentity(PERSONAL_PACKAGE, signer)
    private fun json() = JSONObject()
        .put("schemaVersion", 1).put("applicationId", PERSONAL_PACKAGE)
        .put("projectId", "synthetic-test-project").put("projectNumber", "123456")
        .put("firebaseApplicationId", "1:123456:android:synthetic123")
        .put("webOAuthClientId", "123456-synthetic.apps.googleusercontent.com")
        .put("apiKey", "synthetic-placeholder-only-not-a-key")
        .put("ownerFirebaseUid", "synthetic-uid").put("ownerGoogleSubject", "synthetic-subject")
        .put("signingSha256", signer)
    private fun parse(fields: JSONObject = json()) =
        PersonalConfiguration.parsePersonal(fields.toString().toByteArray(Charsets.UTF_8))

    @Test fun fullRegistrationMetadataAndExactInstalledSignerAreRequired() {
        val config = parse()
        assertEquals(PersonalMode.LIVE, config.mode)
        assertEquals("synthetic-uid", config.verify(installed).value.owner.firebaseUid)
        assertEquals("synthetic-subject", config.owner.googleSubject)
        assertThrows(IllegalStateException::class.java) { config.verify(InstalledIdentity(FIXTURE_PACKAGE, signer)) }
        assertThrows(IllegalStateException::class.java) { config.verify(installed.copy(signingSha256 = "cd".repeat(32))) }
        assertFalse(config.toString().contains("synthetic"))
        assertFalse(config.verify(installed).toString().contains("synthetic"))
    }

    @Test fun absentMixedOrMismatchingMetadataNeverCreatesALiveConfiguration() {
        assertThrows(IllegalArgumentException::class.java) { PersonalConfiguration.parsePersonal(ByteArray(0)) }
        listOf(
            json().put("applicationId", FIXTURE_PACKAGE),
            json().put("projectId", "demo-synthetic"),
            json().put("firebaseApplicationId", "1:999:android:synthetic"),
            json().put("webOAuthClientId", "999-test.apps.googleusercontent.com"),
            json().put("schemaVersion", 2),
            json().put("unknown", true),
            json().put("signingSha256", "ab"),
        ).forEach { fields -> assertThrows(IllegalArgumentException::class.java) { parse(fields) } }
        val missing = json().also { it.remove("ownerGoogleSubject") }
        assertThrows(IllegalArgumentException::class.java) { parse(missing) }
        val fixture = PersonalConfiguration.fixture(InstalledIdentity(FIXTURE_PACKAGE, signer))
        assertEquals(PersonalMode.FIXTURE, fixture.verify(InstalledIdentity(FIXTURE_PACKAGE, signer)).value.mode)
        assertThrows(IllegalStateException::class.java) { fixture.verify(installed) }
    }

    @Test fun strictFlatJsonRejectsDuplicateTrailingMalformedAndWrongTypesWithoutEchoing() {
        val valid = json().toString()
        val cases = listOf(
            valid.dropLast(1) + ",\"projectId\":\"synthetic-other\"}",
            valid.dropLast(1) + ",\"pr\\u006fjectId\":\"synthetic-other\"}",
            valid + "{}",
            valid.replace("\"schemaVersion\":1", "\"schemaVersion\":1.0"),
            valid.replace("\"schemaVersion\":1", "\"schemaVersion\":\"1\""),
            valid.replace("\"schemaVersion\":1", "\"schemaVersion\":true"),
            valid.replace("\"projectId\":", "projectId:"),
            valid.replace("synthetic-test-project", "synthetic\nproject"),
            valid.replace("synthetic-test-project", "\\uD800"),
            valid.dropLast(1) + ",}",
            "\uFEFF" + valid,
        )
        for (raw in cases) {
            val failure = assertThrows(IllegalArgumentException::class.java) {
                PersonalConfiguration.parsePersonal(raw.toByteArray(Charsets.UTF_8))
            }
            assertFalse(failure.toString().contains("synthetic"))
            assertNull(failure.cause)
        }
        assertThrows(IllegalArgumentException::class.java) {
            PersonalConfiguration.parsePersonal(byteArrayOf(0xC0.toByte(), 0xAF.toByte()))
        }
        assertThrows(IllegalArgumentException::class.java) {
            PersonalConfiguration.parsePersonal(ByteArray(16_385) { 32 })
        }
        assertEquals(parse(), PersonalConfiguration.parsePersonal((" \\n" + valid + "\t").replace("\\n", "\n").toByteArray(Charsets.UTF_8)))
    }

    @Test fun transportFactoryIsNeverCalledForWrongOwnerOrWrongLease() {
        val gate = SessionGate()
        var current: ClientIdentity? = null
        val session = object : ClientSession {
            override fun current() = current
            override fun claim() = current
            override fun observe(changed: (ClientIdentity?) -> Unit) = ClientSubscription {}
            override suspend fun login(key: String): ClientIdentity = error("Must not log in")
            override fun signOut(expected: ClientIdentity) = Unit
        }
        var factories = 0
        val boundary = GuardedLazyTasks("synthetic-uid", session, gate) {
            factories++
            error("synthetic delegate reached")
        }
        val correct = ClientIdentity("synthetic-uid", PERSONAL_GOOGLE_KEY, 1)
        val ticket = checkNotNull(gate.change(correct))
        assertThrows(IllegalStateException::class.java) { boundary.hasRecovery(ticket) }
        current = correct.copy(lease = 2)
        assertThrows(IllegalStateException::class.java) { boundary.hasRecovery(ticket) }
        current = ClientIdentity("other", PERSONAL_GOOGLE_KEY, 3)
        val foreign = checkNotNull(gate.change(current))
        assertThrows(IllegalStateException::class.java) { boundary.hasRecovery(foreign) }
        assertEquals(0, factories)
        current = correct.copy(lease = 4)
        val accepted = checkNotNull(gate.change(current))
        val reached = assertThrows(IllegalStateException::class.java) { boundary.hasRecovery(accepted) }
        assertEquals("synthetic delegate reached", reached.message)
        assertEquals(1, factories)
    }
}
