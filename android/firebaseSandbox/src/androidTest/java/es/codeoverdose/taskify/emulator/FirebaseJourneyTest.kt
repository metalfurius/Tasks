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
    private fun waitVisible(tag: String) = compose.waitUntil(20000) {
        try {
            scroll(hasTestTag(tag))
            compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        } catch (_: AssertionError) { false }
    }
    private fun waitHistoryReady() = compose.waitUntil(20000) {
        try {
            scroll(hasTestTag("history-retry"))
            compose.onAllNodes(hasTestTag("history-retry") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        } catch (_: AssertionError) { false }
    }
    private fun ready() = compose.waitUntil(20000) {
        // Login/reload is asynchronous; the form may not be composed yet.
        try {
            scroll(hasTestTag("draft"))
            compose.onAllNodes(hasTestTag("draft") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        } catch (_: AssertionError) { false }
    }
    private fun click(tag: String) {
        if (tag != "sign-out") scroll(hasTestTag(tag))
        compose.onNodeWithTag(tag).performClick()
    }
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
            compose.waitForIdle()
            compose.onNodeWithTag("app-header").assertIsDisplayed()
            compose.onNodeWithTag("account").assertIsDisplayed()
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            capture("firebase-native-entry.png")
        }
    }
    @Test fun searchAndThirtyDayHistoryAreOwnerScopedAndVisibleBeyondFive(): Unit = runBlocking {
        val clients = EmulatorBackend.get(context)
        clients.auth.signOut()
        ActivityScenario.launch(EmulatorActivity::class.java).use { scenario ->
            waitFor(hasTestTag("login-A") and isEnabled())
            click("login-A")
            ready()
            // Search is global within the loaded owner dataset, not just visible/first-page items.
            type("search", "  áRbOl 🐉  ")
            scroll(hasTestTag("task-fixture-6"))
            compose.onNodeWithText("ÁRBOL 🐉 <b>literal</b>").assertIsDisplayed()
            scroll(hasTestTag("result-count"))
            compose.onNodeWithTag("result-count").assertTextEquals("1 tarea")
            click("completed")
            scroll(hasTestTag("empty"))
            compose.onNodeWithTag("empty").assertIsDisplayed()
            type("search", "cAfÉ")
            scroll(hasTestTag("task-fixture-3"))
            compose.onNodeWithText("Café FINAL ✨").assertIsDisplayed()
            scenario.recreate()
            scroll(hasTestTag("search"))
            assertEquals("cAfÉ", compose.onNodeWithTag("search").fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
            scroll(hasTestTag("task-fixture-3"))
            compose.onNodeWithText("Café FINAL ✨").assertIsDisplayed()
            click("clear-search")
            click("history")
            // The fixture newest/oldest order and owner/age restrictions are checked against the real SDK.
            val gate = SessionGate()
            val ticket = checkNotNull(gate.change(clients.auth.currentUser?.uid))
            val adapter = FirebaseTaskAdapter(clients.auth, clients.db, gate, clients.writes)
            val rows = adapter.listHistory(ticket, TaskifyViews.cutoff())
            assertTrue(rows.size >= 7)
            val fixtureRows = rows.filter { it.id.startsWith("view-history-a-") }
            assertEquals((7 downTo 1).map { "view-history-a-" + it }, fixtureRows.map { it.id })
            assertTrue(rows.none { it.id == "view-history-old" || it.id == "view-history-b" })
            assertTrue(rows.all { it.userId == ticket.uid })
            try {
                clients.db.collection("history").document("view-history-b").get(Source.SERVER).confirmed()
                fail("Foreign history read must be denied")
            } catch (denied: com.google.firebase.firestore.FirebaseFirestoreException) {
                assertEquals(com.google.firebase.firestore.FirebaseFirestoreException.Code.PERMISSION_DENIED, denied.code)
            }
            waitHistoryReady()
            type("search", "  hÍSTORIA 🐙  ")
            scroll(hasTestTag("history-view-history-a-1"))
            compose.onNodeWithText("Hístoria 🐙 <script>literal</script>").assertIsDisplayed()
            compose.onAllNodesWithText("Actividad privada B").assertCountEquals(0)
            type("search", "actividad vencida")
            scroll(hasTestTag("history-empty"))
            compose.onNodeWithTag("history-empty").assertIsDisplayed()
            click("clear-search")
            // An out-of-band SDK write is observed through confirmed realtime history, without tab refresh.
            clients.db.collection("history").document("history-live-proof").set(mapOf(
                "userId" to ticket.uid, "action" to "Task edited", "taskText" to "Actualización en vivo",
                "timestamp" to com.google.firebase.firestore.FieldValue.serverTimestamp(),
            )).confirmed()
            type("search", "actualización en vivo")
            compose.waitUntil(20000) {
                try {
                    scroll(hasTestTag("history-history-live-proof"))
                    compose.onAllNodesWithText("Actualización en vivo").fetchSemanticsNodes().isNotEmpty()
                } catch (_: AssertionError) { false }
            }
            compose.onNodeWithText("Actualización en vivo").assertIsDisplayed()
            click("clear-search")
            scroll(hasTestTag("history-view-history-a-7"))
            compose.onNodeWithTag("history-view-history-a-7").assertIsDisplayed()
            compose.waitForIdle()
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            val evidence = File(context.getExternalFilesDir(null), "evidence").apply { mkdirs() }
            val bitmap = checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
            File(evidence, "firebase-native-history.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
            type("search", "hístoria") // deliberately leave a nonempty query when changing accounts
            click("sign-out")
            waitFor(hasTestTag("signed-out"))
            compose.onAllNodesWithText("Hístoria 🐙 <script>literal</script>").assertCountEquals(0)
            click("login-B")
            ready()
            click("history")
            waitHistoryReady()
            scroll(hasTestTag("history-view-history-b"))
            compose.onNodeWithText("Actividad privada B").assertIsDisplayed()
            scroll(hasTestTag("search"))
            assertEquals("", compose.onNodeWithTag("search").fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
            type("search", "hístoria")
            scroll(hasTestTag("history-empty"))
            compose.onNodeWithTag("history-empty").assertIsDisplayed()
            click("sign-out")
        }
    }

    @Test fun historyServerErrorIsNotAnEmptySuccessfulSearch(): Unit = runBlocking {
        val clients = EmulatorBackend.get(context)
        clients.auth.signOut()
        clients.auth.signInWithEmailAndPassword(EmulatorBackend.email("A"), EmulatorBackend.TEST_PASSWORD).confirmed()
        try {
            ActivityScenario.launch(EmulatorActivity::class.java).use {
                ready()
                type("search", "no existe esta tarea")
                waitVisible("empty")
                clients.db.disableNetwork().confirmed()
                waitVisible("tasks-stale")
                scroll(hasTestTag("result-count"))
                compose.onNodeWithTag("result-count").assertTextEquals("0 tareas en la última lectura")
                compose.onNodeWithTag("empty").assertDoesNotExist()
                scroll(hasTestTag("save"))
                compose.onNodeWithTag("save").assertIsNotEnabled()
                clients.db.enableNetwork().confirmed()
                ready()
                waitVisible("empty")
                click("clear-search")

                clients.db.disableNetwork().confirmed()
                click("history")
                waitVisible("history-error")
                compose.onNodeWithTag("history-empty").assertDoesNotExist()
                clients.db.enableNetwork().confirmed()
                click("history-retry")
                waitHistoryReady()
                waitVisible("history-view-history-a-7")

                // A previously confirmed history must visibly become stale on a later disconnect.
                clients.db.disableNetwork().confirmed()
                waitVisible("history-stale")
                type("search", "no existe esta actividad")
                scroll(hasTestTag("history-retry"))
                compose.onNodeWithTag("history-stale").assertIsDisplayed()
                compose.onNodeWithTag("history-empty").assertDoesNotExist()
                clients.db.enableNetwork().confirmed()
                waitVisible("history-empty")
            }
        } finally {
            clients.db.enableNetwork().confirmed()
            clients.auth.signOut()
        }
    }

    @Test fun sdkRulesRejectForeignOwnersAndFieldScopedEditsPreserveTimestampAndExtensions(): Unit = runBlocking {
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
    @Test fun unavailableServerIsNotShownAsAnEmptySuccessfulList(): Unit = runBlocking {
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
    @Test fun sdkCancellationIsAnOperationFailureNotLifecycleCancellation(): Unit = runBlocking {
        val token = CancellationTokenSource()
        val source = TaskCompletionSource<String>(token.token)
        token.cancel()
        try { source.task.confirmed(1000); fail("Expected SDK cancellation") }
        catch (_: SdkTaskCancelledException) { }
    }
    @Test fun pendingWriteIsSharedAcrossReplacementAdaptersWithinTheProcess(): Unit = runBlocking {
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
