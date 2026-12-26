package es.codeoverdose.taskify.emulator

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.google.firebase.firestore.Source
import com.google.android.gms.tasks.CancellationTokenSource
import com.google.android.gms.tasks.TaskCompletionSource
import es.codeoverdose.taskify.demo.TaskInstant
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class FirebaseJourneyTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private fun scroll(matcher: SemanticsMatcher) = compose.onNodeWithTag("firebase-list").performScrollToNode(matcher)
    private fun waitFor(matcher: SemanticsMatcher) = compose.waitUntil(20000) {
        compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
    }
    private fun ready() = compose.waitUntil(20000) {
        // Login/reload is asynchronous; the form may not be composed yet.
        try {
            scroll(hasTestTag("draft"))
            compose.onAllNodes(hasTestTag("draft") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        } catch (_: AssertionError) { false }
    }
    private fun click(tag: String) { scroll(hasTestTag(tag)); compose.onNodeWithTag(tag).performClick() }
    private fun type(tag: String, text: String) {
        scroll(hasTestTag(tag))
        compose.onNodeWithTag(tag).performTextClearance()
        compose.onNodeWithTag(tag).performTextInput(text)
    }
    private fun list() = runBlocking {
        val clients = EmulatorBackend.get(context)
        val uid = checkNotNull(clients.auth.currentUser?.uid)
        clients.db.collection("tasks").whereEqualTo("userId", uid).get(Source.SERVER).confirmed().documents
    }
    @Test fun nativeUiAuthenticatesCrudAndAccountSwitchesAgainstActualLocalSdk() {
        val clients = EmulatorBackend.get(context)
        clients.auth.signOut()
        ActivityScenario.launch(EmulatorActivity::class.java).use { scenario ->
            waitFor(hasTestTag("login-A") and isEnabled())
            click("login-A")
            ready()
            scroll(hasText("Tarea web compatible"))
            compose.onNodeWithText("Tarea web compatible").assertIsDisplayed()
            // Listener is not limited to the original five-item web pagination.
            compose.waitUntil(20000) { list().size == 7 }
            scroll(hasText("<b>Texto literal</b>"))
            compose.onNodeWithText("<b>Texto literal</b>").assertIsDisplayed()
            // Editing text must preserve an unchanged overdue dueDate, including sub-minute precision.
            val overdue = list().single { it.id == "fixture-2" }.getTimestamp("dueDate")
            assertNotNull(overdue)
            click("edit-fixture-2")
            type("draft", "Tarea vencida editada sin perder precisión")
            click("save")
            compose.waitUntil(20000) { list().single { it.id == "fixture-2" }.getString("text") == "Tarea vencida editada sin perder precisión" }
            ready()
            assertEquals(overdue, list().single { it.id == "fixture-2" }.getTimestamp("dueDate"))
            // Validation, create with no date, confirmed server timestamp and shared schema.
            type("draft", "ab")
            click("save")
            scroll(hasTestTag("error"))
            compose.onNodeWithTag("error").assertIsDisplayed()
            val title = "<b>Android Firebase sintético</b>"
            type("draft", title)
            assertEquals(title, compose.onNodeWithTag("draft").fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
            assertEquals("", compose.onNodeWithTag("date").fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
            compose.onNodeWithTag("save").assertTextEquals("Añadir tarea")
            click("save")
            // Recreate immediately, while the asynchronous SDK transaction/confirmation may still be pending.
            scenario.recreate()
            try {
                compose.waitUntil(20000) { list().any { it.getString("text") == title } }
            } catch (failure: Exception) {
                compose.onRoot(useUnmergedTree = true).printToLog("TaskifyNativeFailure")
                throw failure
            }
            ready()
            assertEquals("", compose.onNodeWithTag("draft").fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
            type("draft", "Borrador nuevo sin enviar")
            scenario.recreate()
            ready()
            assertEquals("Borrador nuevo sin enviar", compose.onNodeWithTag("draft").fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
            type("draft", "")
            val created = list().single { it.getString("text") == title }
            assertNull(created.get("dueDate"))
            assertNotNull(created.getTimestamp("timestamp"))
            val originalTime = created.getTimestamp("timestamp")
            val id = created.id
            click("edit-" + id)
            type("draft", "Android editado y sincronizado")
            click("save")
            compose.waitUntil(20000) { list().single { it.id == id }.getString("text") == "Android editado y sincronizado" }
            ready()
            scroll(hasContentDescription("Completar: Android editado y sincronizado"))
            compose.onNodeWithContentDescription("Completar: Android editado y sincronizado").performClick()
            compose.waitUntil(20000) { list().single { it.id == id }.getBoolean("completed") == true }
            ready()
            click("completed")
            scroll(hasContentDescription("Volver a pendiente: Android editado y sincronizado"))
            compose.onNodeWithContentDescription("Volver a pendiente: Android editado y sincronizado").performClick()
            compose.waitUntil(20000) { list().single { it.id == id }.getBoolean("completed") == false }
            ready()
            click("pending")
            assertEquals(originalTime, list().single { it.id == id }.getTimestamp("timestamp"))
            scenario.recreate()
            ready()
            scroll(hasText("Android editado y sincronizado"))
            compose.onAllNodesWithText("Android editado y sincronizado").assertCountEquals(1)
            // Delete is deliberate, with a confirmation; create another record for cross-client verification.
            click("delete-" + id)
            waitFor(hasTestTag("confirm-delete"))
            compose.onNodeWithTag("confirm-delete").performClick()
            compose.waitUntil(20000) { list().none { it.id == id } }
            ready()
            type("draft", "Android round trip retained")
            click("save")
            compose.waitUntil(20000) { list().any { it.getString("text") == "Android round trip retained" } }
            ready()
            click("sign-out")
            waitFor(hasTestTag("signed-out"))
            compose.onAllNodesWithText("Android round trip retained").assertCountEquals(0)
            click("login-B")
            ready()
            compose.waitUntil(20000) { list().size == 1 }
            scroll(hasText("Tarea de otra cuenta sintética"))
            compose.onNodeWithText("Tarea de otra cuenta sintética").assertIsDisplayed()
            compose.onAllNodesWithText("Android round trip retained").assertCountEquals(0)
            click("sign-out")
            waitFor(hasTestTag("signed-out"))
            click("login-A")
            ready()
            scroll(hasText("Android round trip retained"))
            compose.onNodeWithText("Android round trip retained").assertIsDisplayed()
            val evidence = File(context.getExternalFilesDir(null), "evidence").apply { mkdirs() }
            fun capture(name: String) {
                val bitmap = checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
                File(evidence, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                bitmap.recycle()
            }
            capture("firebase-native-journey.png")
            compose.onNodeWithTag("firebase-list").performScrollToIndex(0)
            capture("firebase-native-entry.png")
        }
    }
    @Test fun sdkRulesRejectForeignOwnersAndFieldScopedEditsPreserveTimestampAndExtensions() = runBlocking {
        val clients = EmulatorBackend.get(context)
        clients.auth.signOut()
        clients.auth.signInWithEmailAndPassword(EmulatorBackend.email("A"), EmulatorBackend.TEST_PASSWORD).confirmed()
        val gate = SessionGate()
        val ticket = checkNotNull(gate.change(clients.auth.currentUser?.uid))
        val adapter = FirebaseTaskAdapter(clients.auth, clients.db, gate, clients.writes)
        try {
            try {
                clients.db.collection("tasks").document("fixture-foreign").get(Source.SERVER).confirmed()
                fail("Foreign read must be denied by local rules")
            } catch (denied: com.google.firebase.firestore.FirebaseFirestoreException) {
                assertEquals(com.google.firebase.firestore.FirebaseFirestoreException.Code.PERMISSION_DENIED, denied.code)
            }
            try {
                clients.db.collection("tasks").document("fixture-foreign").update("text", "Forbidden foreign edit").confirmed()
                fail("Foreign update must be denied by local rules")
            } catch (denied: com.google.firebase.firestore.FirebaseFirestoreException) {
                assertEquals(com.google.firebase.firestore.FirebaseFirestoreException.Code.PERMISSION_DENIED, denied.code)
            }
            // Owner-only rules intentionally reveal nothing about a not-yet-created document.
            // Native create must therefore write atomically without reading that missing path first.
            try {
                clients.db.collection("tasks").document("never-created-owner-only").get(Source.SERVER).confirmed()
                fail("Missing-document read must not bypass owner-only rules")
            } catch (denied: com.google.firebase.firestore.FirebaseFirestoreException) {
                assertEquals(com.google.firebase.firestore.FirebaseFirestoreException.Code.PERMISSION_DENIED, denied.code)
            }
            val before = clients.db.collection("tasks").document("fixture-7").get(Source.SERVER).confirmed()
            adapter.edit(ticket, "fixture-7", "<b>Texto literal</b>", TaskInstant(1798758900, 0))
            adapter.setCompleted(ticket, "fixture-7", true)
            adapter.setCompleted(ticket, "fixture-7", false)
            val after = clients.db.collection("tasks").document("fixture-7").get(Source.SERVER).confirmed()
            assertEquals(before.getTimestamp("timestamp"), after.getTimestamp("timestamp"))
            assertEquals("preserve-me", after.getString("extensionMarker"))
            assertEquals(1798758900L, after.getTimestamp("dueDate")?.seconds)
            clients.auth.signOut()
            gate.change(null)
            try {
                adapter.list(ticket)
                fail("Stale ticket accepted")
            } catch (_: IllegalStateException) { /* fenced before query */ }
        } finally { clients.auth.signOut() }
    }
    @Test fun unavailableServerIsNotShownAsAnEmptySuccessfulList() = runBlocking {
        val clients = EmulatorBackend.get(context)
        clients.auth.signOut()
        clients.auth.signInWithEmailAndPassword(EmulatorBackend.email("A"), EmulatorBackend.TEST_PASSWORD).confirmed()
        clients.db.disableNetwork().confirmed()
        try {
            ActivityScenario.launch(EmulatorActivity::class.java).use {
                waitFor(hasTestTag("error"))
                compose.onNodeWithTag("empty").assertDoesNotExist()
                scroll(hasTestTag("save"))
                compose.onNodeWithTag("save").assertIsNotEnabled()
                clients.db.enableNetwork().confirmed()
                click("retry")
                ready()
            }
        } finally {
            clients.db.enableNetwork().confirmed()
            clients.auth.signOut()
        }
    }
    // The SDK token implementation requires Android's real main Looper.
    @Test fun sdkCancellationIsAnOperationFailureNotLifecycleCancellation() = runBlocking {
        val token = CancellationTokenSource()
        val source = TaskCompletionSource<String>(token.token)
        token.cancel()
        try { source.task.confirmed(1000); fail("Expected SDK cancellation") }
        catch (_: SdkTaskCancelledException) { }
    }
    @Test fun pendingWriteIsSharedAcrossReplacementAdaptersWithinTheProcess() = runBlocking {
        val clients = EmulatorBackend.get(context)
        clients.auth.signOut()
        clients.auth.signInWithEmailAndPassword(EmulatorBackend.email("A"), EmulatorBackend.TEST_PASSWORD).confirmed()
        val uid = checkNotNull(clients.auth.currentUser?.uid)
        val gate = SessionGate()
        val ticket = checkNotNull(gate.change(uid))
        val original = FirebaseTaskAdapter(clients.auth, clients.db, gate, clients.writes)
        val replacement = FirebaseTaskAdapter(clients.auth, clients.db, gate, clients.writes)
        val pending = com.google.android.gms.tasks.TaskCompletionSource<String>()
        clients.writes.start(uid) { pending.task }
        try {
            assertTrue(original.hasRecovery(ticket))
            assertTrue(replacement.hasRecovery(ticket))
            try { replacement.list(ticket); fail("Replacement adapter lost pending write fence") }
            catch (_: WriteStillPendingException) { }
            pending.setResult("synthetic late acknowledgement")
            replacement.list(ticket)
            assertTrue(replacement.recover(ticket))
            assertFalse(original.hasRecovery(ticket))
        } finally {
            if (!pending.task.isComplete) pending.setException(IllegalStateException("synthetic cleanup"))
            clients.writes.recover(uid)
            clients.auth.signOut()
        }
    }
}
