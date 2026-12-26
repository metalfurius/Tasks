package es.codeoverdose.taskify.personal

import android.content.Context
import android.graphics.Bitmap
import android.view.KeyEvent
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.platform.app.InstrumentationRegistry
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ApplicationProvider
import es.codeoverdose.taskify.client.*
import es.codeoverdose.taskify.demo.TaskInstant
import es.codeoverdose.taskify.demo.TaskRecord
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File

/** Actual Compose entry and recovery controls, synthetic repository, no network or durable tasks. */
@OptIn(ExperimentalTestApi::class)
class PersonalReadContinuityTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val owner = ClientIdentity("synthetic-read-owner", PERSONAL_GOOGLE_KEY, 1)
    private class Session(initial: ClientIdentity) : ClientSession {
        private var value: ClientIdentity? = initial
        private val observers = mutableListOf<(ClientIdentity?) -> Unit>()
        override fun current() = value
        override fun claim() = value
        override fun observe(changed: (ClientIdentity?) -> Unit): ClientSubscription {
            observers += changed; changed(value); return ClientSubscription { observers.remove(changed) }
        }
        override suspend fun login(key: String): ClientIdentity = error("No provider in read fixture")
        override fun signOut(expected: ClientIdentity) {
            if (value == expected) { value = null; observers.toList().forEach { it(null) } }
        }
    }
    private class Rows(private val owner: String) : ClientTaskRepository {
        var records = listOf(TaskRecord("last-known", "Última tarea <b>literal</b>", false, owner, 1.0, TaskInstant(1, 0), TaskInstant(1_900_000_000, 123456789)))
        var failRead = false; var failAfterCreate = false; var failAfterDelete = false; var pending = false; var writes = 0
        private var watcher: ((List<TaskRecord>?, Exception?, Boolean) -> Unit)? = null
        fun error() { checkNotNull(watcher)(null, IllegalStateException("Synthetic read failure"), false) }
        fun staleThenFresh() {
            val current = checkNotNull(watcher)
            current(records, null, true); current(records, null, false)
        }
        override fun hasRecovery(ticket: SessionTicket) = pending
        override fun recover(ticket: SessionTicket) = pending.also { pending = false }
        override suspend fun list(ticket: SessionTicket): List<TaskRecord> {
            check(ticket.uid == owner); if (failRead) kotlin.error("Synthetic server unavailable"); return records
        }
        override fun watch(ticket: SessionTicket, changed: (List<TaskRecord>?, Exception?, Boolean) -> Unit): ClientSubscription {
            watcher = changed; return ClientSubscription { if (watcher === changed) watcher = null }
        }
        override suspend fun listHistory(ticket: SessionTicket, cutoff: TaskInstant) = emptyList<HistoryRecord>()
        override fun watchHistory(ticket: SessionTicket, cutoff: TaskInstant, changed: (List<HistoryRecord>?, Exception?, Boolean) -> Unit) = ClientSubscription {}
        override suspend fun create(ticket: SessionTicket, text: String, due: TaskInstant?): String {
            writes++; records = records + TaskRecord("created", text.trim(), false, owner, 2.0, TaskInstant(2, 0), due)
            if (failAfterCreate) { failRead = true; pending = true }
            return "created"
        }
        override suspend fun edit(ticket: SessionTicket, id: String, text: String, due: TaskInstant?, changeDue: Boolean) { writes++ }
        override suspend fun setCompleted(ticket: SessionTicket, id: String, completed: Boolean) { writes++ }
        override suspend fun reorder(ticket: SessionTicket, plan: PendingOrderPlan) { writes++ }
        override suspend fun delete(ticket: SessionTicket, id: String) {
            writes++; records = records.filterNot { it.id == id }
            if (failAfterDelete) { failRead = true; pending = true }
        }
    }
    private fun wait(tag: String) = compose.waitUntil(20_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    private fun assertDraft(expected: String) = assertEquals(expected,
        compose.onNodeWithTag("draft").fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
    private fun ready() = compose.waitUntil(20_000) {
        compose.onAllNodes(hasTestTag("add-task") and isEnabled()).fetchSemanticsNodes().isNotEmpty() &&
            compose.onAllNodesWithTag("editor-sheet").fetchSemanticsNodes().isEmpty()
    }
    private fun hideActualEditorIme() {
        compose.waitUntil(20_000) {
            ViewCompat.getRootWindowInsets(compose.activity.window.decorView)
                ?.isVisible(WindowInsetsCompat.Type.ime()) == true
        }
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.waitUntil(20_000) {
            val insets = ViewCompat.getRootWindowInsets(compose.activity.window.decorView)
            insets != null && !insets.isVisible(WindowInsetsCompat.Type.ime()) &&
                insets.getInsets(WindowInsetsCompat.Type.ime()).bottom == 0
        }
    }
    private fun capture(name: String) {
        compose.waitForIdle()
        val editor = compose.onAllNodesWithTag("editor-sheet").fetchSemanticsNodes().isNotEmpty()
        val bitmap = (if (editor) compose.onNodeWithTag("editor-sheet") else compose.onRoot()).captureToImage().asAndroidBitmap()
        val folder = File(context.getExternalFilesDir(null), "evidence").apply { mkdirs() }
        File(folder, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    @Test fun staleOrUncertainDeleteClosesOldConfirmationAndNeverReplaysAfterRetry() {
        val store = ViewModelStore(); val session = Session(owner); val rows = Rows(owner.uid)
        lateinit var model: TaskifyViewModel
        compose.runOnUiThread {
            model = ViewModelProvider.create(store, viewModelFactory { initializer {
                TaskifyViewModel(ClientProfile.PERSONAL_FIXTURE,
                    existingBackendFactory = { ClientBackend(session, rows) }) { error("No cold connection") }
            } })[TaskifyViewModel::class]
        }
        try {
            val restoration = StateRestorationTester(compose)
            restoration.setContent { TaskifyApp(model) }
            ready()
            fun confirmDialog() {
                compose.onNodeWithTag("firebase-list").performScrollToNode(hasTestTag("task-menu-last-known"))
                compose.onNodeWithTag("task-menu-last-known").performClick()
                compose.onNodeWithTag("delete-last-known").performClick()
                wait("confirm-delete")
                compose.onNodeWithTag("confirm-delete").assertIsDisplayed()
            }
            confirmDialog()
            val priorReadEpoch = model.state.value.readInvalidationEpoch
            compose.runOnUiThread { rows.staleThenFresh() } // One dispatch, no stale Compose frame.
            compose.waitUntil(20_000) { compose.onAllNodesWithTag("confirm-delete").fetchSemanticsNodes().isEmpty() }
            assertTrue(model.state.value.loaded); assertFalse(model.state.value.tasksStale)
            assertTrue(model.state.value.readInvalidationEpoch > priorReadEpoch); assertEquals(0, rows.writes)
            restoration.emulateSavedInstanceStateRestore()
            compose.onNodeWithTag("confirm-delete").assertDoesNotExist()
            confirmDialog()
            compose.runOnUiThread { rows.failRead = true; rows.error() }
            compose.waitUntil(20_000) { compose.onAllNodesWithTag("confirm-delete").fetchSemanticsNodes().isEmpty() }
            assertEquals(0, rows.writes)
            compose.runOnUiThread { rows.failRead = false }
            compose.onNodeWithTag("firebase-list").performScrollToNode(hasTestTag("retry"))
            compose.onNodeWithTag("retry").performClick(); ready()
            compose.onNodeWithTag("confirm-delete").assertDoesNotExist()
            confirmDialog() // New conscious confirmation, never a revived prior prompt.
            compose.runOnUiThread { rows.failAfterDelete = true }
            compose.onNodeWithTag("confirm-delete").performClick()
            compose.waitUntil(20_000) { model.state.value.error != null && !model.state.value.saving }
            compose.waitUntil(20_000) { compose.onAllNodesWithTag("confirm-delete").fetchSemanticsNodes().isEmpty() }
            assertEquals(1, rows.writes); assertEquals(1, model.state.value.tasks.size)
            assertFalse(model.state.value.loaded); assertTrue(model.state.value.tasksStale)
            restoration.emulateSavedInstanceStateRestore()
            compose.onNodeWithTag("confirm-delete").assertDoesNotExist()
            compose.onNodeWithTag("firebase-list").performScrollToNode(hasTestTag("retry"))
            capture("read-continuity-delete.png")
            compose.runOnUiThread { rows.failRead = false }
            compose.onNodeWithTag("retry").performClick(); ready()
            assertEquals(1, rows.writes); assertTrue(model.state.value.tasks.isEmpty())
            assertEquals(1L, model.state.value.deleteReset)
            compose.onNodeWithTag("confirm-delete").assertDoesNotExist()
            val folder = File(context.getExternalFilesDir(null), "evidence").apply { mkdirs() }
            File(folder, "read-continuity-delete-contract.json").writeText("""{"sameTurnStaleFreshRetiresIntent":true,"staleConfirmationClosed":true,"freshIntentRequired":true,"uncertainDeleteRetainsReadOnly":true,"noDialogResurrection":true,"oneDeleteNoReplay":true}""")
        } finally { compose.runOnUiThread { store.clear() } }
    }

    @Test fun sameProcessReadFailureKeepsLiteralSnapshotAndDraftWithoutUnlockingRecoveryOrReplay() {
        val store = ViewModelStore(); val session = Session(owner); val rows = Rows(owner.uid)
        val originalTheme = TaskThemePreferences.read(context)
        TaskThemePreferences.write(context, TaskTheme.DARK)
        lateinit var model: TaskifyViewModel
        compose.runOnUiThread {
            model = ViewModelProvider.create(store, viewModelFactory { initializer {
                TaskifyViewModel(ClientProfile.PERSONAL_FIXTURE,
                    existingBackendFactory = { ClientBackend(session, rows) }) { error("No cold connection") }
            } })[TaskifyViewModel::class]
        }
        try {
            val restoration = StateRestorationTester(compose)
            restoration.setContent {
                DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(DpSize(320.dp, 640.dp)) then
                    DeviceConfigurationOverride.FontScale(1.5f)) { TaskifyApp(model) }
            }
            ready()
            val old = model.state.value.tasks; val stamp = checkNotNull(model.state.value.lastConfirmedAt)
            compose.onNodeWithTag("add-task").performClick(); wait("draft")
            compose.onNodeWithTag("draft").performTextInput("Borrador literal sin conexión")
            hideActualEditorIme()
            compose.runOnUiThread { rows.failRead = true; rows.error() }
            wait("editor-error")
            assertDraft("Borrador literal sin conexión")
            compose.onNodeWithTag("save").assertIsNotEnabled()
            compose.onNodeWithTag("editor-last-confirmed").performScrollTo().assertTextContains("Solo lectura", substring = true)
            restoration.emulateSavedInstanceStateRestore()
            wait("draft")
            assertDraft("Borrador literal sin conexión")
            compose.onNodeWithTag("save").assertIsNotEnabled()
            assertEquals(old, model.state.value.tasks); assertEquals(stamp, model.state.value.lastConfirmedAt)
            assertFalse(model.state.value.loaded); assertEquals(0, rows.writes)
            capture("read-continuity-editor.png")
            compose.onNodeWithTag("cancel-editor").performScrollTo().assertIsEnabled().performClick()
            compose.waitUntil(20_000) { compose.onAllNodesWithTag("editor-sheet").fetchSemanticsNodes().isEmpty() }
            compose.onNodeWithTag("add-task").assertIsNotEnabled()
            compose.onNodeWithTag("gravity-focus").assertDoesNotExist()
            compose.onNodeWithTag("firebase-list").performScrollToNode(hasTestTag("task-last-known"))
            compose.onNodeWithText("Última tarea <b>literal</b>").assertIsDisplayed()
            compose.onNodeWithContentDescription("Completar: Última tarea <b>literal</b>").assertIsNotEnabled()
            compose.onNodeWithTag("task-menu-last-known").assertIsNotEnabled()
            compose.onNodeWithTag("firebase-list").performScrollToNode(hasTestTag("last-confirmed"))
            compose.onNodeWithTag("last-confirmed").assertTextContains("Solo lectura", substring = true)
            capture("read-continuity-last-known.png")
            compose.runOnUiThread { model.create("Blocked replay", "") }
            assertEquals(0, rows.writes)
            compose.runOnUiThread { rows.failRead = false }
            compose.onNodeWithTag("retry").performScrollTo().assertIsEnabled().performClick()
            ready(); assertFalse(model.state.value.tasksStale)
            compose.onNodeWithTag("last-confirmed").assertDoesNotExist()

            // An acknowledged create followed by a failed read keeps the prior
            // view but must NOT unlock submitted-editor cancellation or duplicate save.
            compose.runOnUiThread { rows.failAfterCreate = true }
            compose.onNodeWithTag("add-task").performClick(); wait("draft")
            compose.onNodeWithTag("draft").performTextInput("Una sola creación recuperada")
            compose.onNodeWithTag("save").performScrollTo().assertIsEnabled().performClick()
            wait("editor-error")
            assertDraft("Una sola creación recuperada")
            compose.onNodeWithTag("save").assertIsNotEnabled(); compose.onNodeWithTag("cancel-editor").assertIsNotEnabled()
            assertEquals(1, rows.writes); assertEquals(old, model.state.value.tasks)
            assertFalse(model.state.value.loaded); assertEquals(0L, model.state.value.formReset)
            compose.runOnUiThread { model.create("Must not replay", ""); rows.failRead = false }
            assertEquals(1, rows.writes)
            compose.onNodeWithTag("editor-retry").performScrollTo().assertIsEnabled().performClick()
            ready(); assertEquals(1, rows.writes); assertEquals(1, model.state.value.tasks.count { it.id == "created" })
            assertEquals(1L, model.state.value.formReset); assertNull(model.state.value.feedback)
            capture("read-continuity-recovered.png")
            compose.runOnUiThread { rows.records = listOf(old.single().copy(completed = true)); model.reload() }
            ready()
            compose.onNodeWithTag("firebase-list").performScrollToNode(hasTestTag("empty"))
            compose.onNodeWithTag("empty").assertIsDisplayed()
            compose.runOnUiThread { rows.error() }
            compose.waitUntil(20_000) { model.state.value.error != null }
            compose.onNodeWithTag("empty").assertDoesNotExist()
            compose.onNodeWithTag("firebase-list").performScrollToNode(hasTestTag("last-known-empty"))
            compose.onNodeWithTag("last-known-empty").assertIsDisplayed()
                .assertTextContains("El estado actual no está disponible", substring = true)
            compose.onNodeWithTag("add-task").assertIsNotEnabled()
            assertEquals(1, rows.writes)
            compose.onNodeWithTag("completed").performClick()
            compose.onNodeWithTag("firebase-list").performScrollToNode(hasTestTag("task-last-known"))
            compose.onNodeWithText("Última tarea <b>literal</b>").assertIsDisplayed()
            compose.onNodeWithContentDescription("Volver a pendiente: Última tarea <b>literal</b>").assertIsNotEnabled()
            compose.onNodeWithTag("last-known-empty").assertDoesNotExist()
            compose.runOnUiThread { rows.records = emptyList(); model.reload() }
            ready()
            compose.runOnUiThread { rows.error() }
            compose.waitUntil(20_000) { model.state.value.error != null }
            compose.onNodeWithTag("empty").assertDoesNotExist()
            compose.onNodeWithTag("firebase-list").performScrollToNode(hasTestTag("last-known-empty"))
            compose.onNodeWithTag("last-known-empty").assertIsDisplayed()
            compose.runOnUiThread { model.signOut() }
            wait("signed-out")
            assertNull(model.state.value.lastConfirmedAt); assertTrue(model.state.value.tasks.isEmpty())
            compose.onAllNodesWithText("Última tarea <b>literal</b>").assertCountEquals(0)
            val folder = File(context.getExternalFilesDir(null), "evidence").apply { mkdirs() }
            File(folder, "read-continuity-contract.json").writeText("""{"sameModelOnly":true,"literalSnapshotRetained":true,"confirmedEmptyIsHistorical":true,"draftRestoredSameLease":true,"readOnlyControls":true,"lastConfirmedTimestamp":true,"noReplay":true,"uncertainEditorBlocked":true,"singleRecoveryWrite":true,"ownerCleared":true,"durableOffline":false,"productionData":false}""")
        } finally {
            compose.runOnUiThread { store.clear() }
            TaskThemePreferences.write(context, originalTheme)
        }
    }
}
