package es.codeoverdose.taskify.personal

import androidx.compose.ui.test.*
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import android.content.Context
import android.graphics.Bitmap
import android.view.Choreographer
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertTrue
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import es.codeoverdose.taskify.client.*
import es.codeoverdose.taskify.demo.TaskInstant
import es.codeoverdose.taskify.demo.TaskRecord
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

/** Actual Compose save/restore: an identical account/lease in a fresh model is not
 * sufficient to restore a prior editor. Same retained model still restores rotation. */
class PersonalSavedStateTest {
    @get:Rule val compose = createComposeRule()

    private val identity = ClientIdentity("synthetic-restoration-owner", PERSONAL_GOOGLE_KEY, 1)

    private class FixedSession(private val identity: ClientIdentity) : ClientSession {
        override fun current() = identity
        override fun claim() = identity
        override fun observe(changed: (ClientIdentity?) -> Unit): ClientSubscription {
            changed(identity)
            return ClientSubscription {}
        }
        override suspend fun login(key: String): ClientIdentity = error("Only an established fixture lease")
        override fun signOut(expected: ClientIdentity) = Unit
        override fun authStatus() = ClientAuthStatus(ClientAuthPhase.SIGNED_IN)
    }

    private class FixedRows(private val owner: String, title: String) : ClientTaskRepository {
        private val row = TaskRecord("restoration-row", title, false, owner, 1.0, TaskInstant(1, 0), null)
        override fun hasRecovery(ticket: SessionTicket) = false
        override fun recover(ticket: SessionTicket) = false
        override suspend fun list(ticket: SessionTicket) = listOf(row)
        override fun watch(ticket: SessionTicket, changed: (List<TaskRecord>?, Exception?, Boolean) -> Unit) = ClientSubscription {}
        override suspend fun listHistory(ticket: SessionTicket, cutoff: TaskInstant) = emptyList<HistoryRecord>()
        override fun watchHistory(ticket: SessionTicket, cutoff: TaskInstant, changed: (List<HistoryRecord>?, Exception?, Boolean) -> Unit) = ClientSubscription {}
        override suspend fun readHistorySegment(ticket: SessionTicket, window: HistoryWindow, after: HistoryCursor?, limit: Int): HistorySegment {
            check(after == null && validHistorySegmentLimit(limit)); return HistorySegment(emptyList(), false, null)
        }
        override fun watchHistorySegment(ticket: SessionTicket, window: HistoryWindow, after: HistoryCursor?, limit: Int,
            changed: (HistorySegment?, Exception?, Boolean) -> Unit): ClientSubscription {
            check(after == null && validHistorySegmentLimit(limit)); changed(HistorySegment(emptyList(), false, null), null, false); return ClientSubscription {}
        }
        override suspend fun create(ticket: SessionTicket, text: String, due: TaskInstant?): String = error("No writes")
        override suspend fun edit(ticket: SessionTicket, id: String, text: String, due: TaskInstant?, changeDue: Boolean) { error("No writes") }
        override suspend fun setCompleted(ticket: SessionTicket, id: String, completed: Boolean) { error("No writes") }
        override suspend fun reorder(ticket: SessionTicket, plan: PendingOrderPlan) { error("No writes") }
        override suspend fun delete(ticket: SessionTicket, id: String) { error("No writes") }
    }

    private fun makeModel(store: ViewModelStore, title: String = "Tarea sintética original"): TaskifyViewModel = ViewModelProvider.create(store, viewModelFactory {
        initializer {
            TaskifyViewModel(ClientProfile.PERSONAL_FIXTURE, existingBackendFactory = {
                ClientBackend(FixedSession(identity), FixedRows(identity.uid, title))
            }) { error("No cold connection") }
        }
    })[TaskifyViewModel::class]

    @Test fun coldModelWithIdenticalUidAndLeaseCannotConsumeSavedEditor() {
        val firstStore = ViewModelStore()
        val nextStore = ViewModelStore()
        lateinit var first: TaskifyViewModel
        lateinit var next: TaskifyViewModel
        compose.runOnIdle {
            first = makeModel(firstStore)
            next = makeModel(nextStore)
        }
        var chosen = first // Deliberately not observable: switch only on forced restoration.
        val restoration = StateRestorationTester(compose)
        try {
            restoration.setContent { TaskifyApp(chosen) }
            compose.waitUntil(20_000) { compose.onAllNodes(hasTestTag("add-task") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            compose.runOnIdle {
                assertEquals(first.state.value.uid, next.state.value.uid)
                assertEquals(first.state.value.sessionLease, next.state.value.sessionLease)
            }
            compose.onNodeWithTag("add-task").performClick()
            compose.onNodeWithTag("draft").performTextInput("Borrador sintético anterior")
            restoration.emulateSavedInstanceStateRestore()
            compose.onNodeWithTag("draft").assertTextContains("Borrador sintético anterior")
            compose.runOnIdle { chosen = next }
            restoration.emulateSavedInstanceStateRestore()
            compose.onNodeWithTag("editor-sheet").assertDoesNotExist()
            compose.onNodeWithTag("draft").assertDoesNotExist()
            compose.onNodeWithTag("task-restoration-row").assertIsDisplayed()
            compose.onNodeWithTag("add-task").performClick()
            compose.onNodeWithTag("draft").assertExists()
            compose.onNodeWithText("Borrador sintético anterior").assertDoesNotExist()
        } finally {
            compose.runOnIdle { firstStore.clear(); nextStore.clear() }
        }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test fun gravityControlsAt320DpAndLargeTextRemainAccessibleAndTaskEditingIsLiteral() {
        val store = ViewModelStore()
        val title = "Tarea sintética extensa con texto literal ÁRBOL 🐉 <b>sin formato</b> y varias palabras " + "para comprobar el acceso al editor completo. ".repeat(5)
        lateinit var model: TaskifyViewModel
        compose.runOnIdle { model = makeModel(store, title) }
        var density = 0f
        try {
            compose.setContent {
                DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(DpSize(320.dp, 640.dp)) then
                    DeviceConfigurationOverride.FontScale(1.5f)) {
                    val scale = LocalDensity.current.density
                    SideEffect { density = scale }
                    TaskifyApp(model)
                }
            }
            compose.waitUntil(20_000) { compose.onAllNodes(hasTestTag("add-task") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("app-header").assertTextEquals("Task0s").assertIsDisplayed()
            val noDue = compose.onNodeWithTag("gravity-focus-title", useUnmergedTree = true)
                .assertTextEquals("Sin próximos vencimientos").assertIsDisplayed().fetchSemanticsNode()
            assertTrue("No-future status wraps rather than being visually shortened", noDue.boundsInRoot.height >= density * 42)
            // The idle quip is decorative and must not consume the fixed
            // compact viewport. Actual applied ACK has its own tested exception.
            compose.onNodeWithTag("personality-workload", useUnmergedTree = true).assertDoesNotExist()
            fun touchTarget(tag: String) {
                val node = compose.onNodeWithTag(tag).assertIsDisplayed().fetchSemanticsNode()
                val bounds = node.boundsInRoot
                assertTrue(tag + " visible touch width", bounds.width >= density * 48 - 1)
                assertTrue(tag + " visible touch height", bounds.height >= density * 48 - 1)
            }
            for (tag in listOf("toggle-search", "account-menu", "pending", "completed", "add-task", "history")) touchTarget(tag)
            compose.onAllNodesWithTag("add-task").assertCountEquals(1)
            compose.onNodeWithTag("firebase-list").performScrollToNode(hasTestTag("task-restoration-row"))
            touchTarget("task-menu-restoration-row")
            val checkbox = compose.onNodeWithContentDescription("Completar: " + title).assertIsDisplayed().fetchSemanticsNode()
            assertTrue(checkbox.boundsInRoot.width >= density * 48 - 1 && checkbox.boundsInRoot.height >= density * 48 - 1)
            compose.waitForIdle()
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            instrumentation.waitForIdleSync()
            val frame = CountDownLatch(1)
            instrumentation.runOnMainSync {
                Choreographer.getInstance().postFrameCallback {
                    Choreographer.getInstance().postFrameCallback { frame.countDown() }
                }
            }
            assertTrue(frame.await(5, TimeUnit.SECONDS))
            val context: Context = ApplicationProvider.getApplicationContext()
            val evidence = File(context.getExternalFilesDir(null), "evidence").apply { mkdirs() }
            val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
            File(evidence, "gravity-320-font.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
            compose.onNodeWithTag("task-menu-restoration-row").performClick()
            compose.onNodeWithTag("edit-restoration-row").assertIsDisplayed().performClick()
            compose.onNodeWithTag("draft").assertIsDisplayed()
            assertEquals(title, compose.onNodeWithTag("draft").fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
            compose.onNodeWithTag("cancel-editor").performClick()
            compose.waitUntil(20_000) { compose.onAllNodesWithTag("editor-sheet").fetchSemanticsNodes().isEmpty() }
            compose.onNodeWithTag("history").performClick()
            compose.waitUntil(20_000) { compose.onAllNodesWithTag("history-empty").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("history").assertIsSelected()
            compose.onNodeWithTag("pending").assertIsNotSelected()
            compose.onNodeWithTag("completed").assertIsNotSelected()
            compose.onAllNodesWithTag("add-task").assertCountEquals(1)
            compose.onNodeWithTag("pending").performClick()
            compose.onNodeWithTag("firebase-list").performScrollToNode(hasTestTag("task-restoration-row"))
            compose.onNodeWithTag("task-restoration-row").assertIsDisplayed()
        } finally {
            compose.runOnIdle { store.clear() }
        }
    }

}
