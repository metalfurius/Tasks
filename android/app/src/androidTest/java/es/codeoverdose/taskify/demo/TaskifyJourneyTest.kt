package es.codeoverdose.taskify.demo

import android.content.Context
import android.graphics.Bitmap
import android.view.KeyEvent
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test

class TaskifyJourneyTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    @Before fun clearSyntheticStore() {
        listOf("", ".bak", ".new").forEach { suffix -> File(context.filesDir, "taskify-demo-v1.json" + suffix).delete() }
    }
    private fun waitFor(tag: String) = compose.waitUntil(10000) {
        compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    }
    private fun scrollTo(matcher: SemanticsMatcher) {
        compose.onNodeWithTag("task-list").performScrollToNode(matcher)
    }
    private fun hideImeIfVisible(scenario: ActivityScenario<MainActivity>) {
        var visible = false
        scenario.onActivity { activity ->
            visible = ViewCompat.getRootWindowInsets(activity.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == true
        }
        if (visible) InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.waitUntil(10000) {
            var hidden = false
            scenario.onActivity { activity ->
                hidden = ViewCompat.getRootWindowInsets(activity.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == false
            }
            hidden
        }
    }

    private fun tapPersistedCheckbox(label: String) {
        val matcher = hasContentDescription(label)
        compose.waitUntil(10000) {
            try {
                scrollTo(matcher)
                val node = compose.onNodeWithContentDescription(label).assertIsDisplayed().assertIsEnabled().fetchSemanticsNode()
                node.boundsInRoot.height >= node.size.height - 1f && node.boundsInRoot.width >= node.size.width - 1f
            } catch (_: AssertionError) { false }
        }
        compose.waitForIdle()
        compose.onNodeWithContentDescription(label).performTouchInput { click() }
    }

    @Test fun actualEntryCreatesCompletesReopensAndSurvivesRecreation() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            compose.waitUntil(10000) {
                compose.onAllNodes(hasTestTag("draft") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
            }
            scrollTo(hasTestTag("empty"))
            waitFor("empty")
            scrollTo(hasText("PRUEBA LOCAL · SIN CUENTA"))
            compose.onNodeWithText("PRUEBA LOCAL · SIN CUENTA").assertIsDisplayed()
            scrollTo(hasTestTag("draft"))
            compose.onNodeWithTag("draft").performTextInput("ab")
            scrollTo(hasTestTag("add"))
            compose.onNodeWithTag("add").performClick()
            scrollTo(hasTestTag("error"))
            waitFor("error")
            compose.onNodeWithTag("error").assertIsDisplayed()
            scrollTo(hasTestTag("draft"))
            compose.onNodeWithTag("draft").performTextClearance()
            val title = "<b>Tarea sintética Android</b>"
            compose.onNodeWithTag("draft").performTextInput(title)
            scrollTo(hasTestTag("add"))
            compose.onNodeWithTag("add").performClick()
            compose.waitUntil(10000) { DemoRepository(AtomicTaskStore(context.filesDir)).list().size == 1 }
            val createdTag = "task-" + DemoRepository(AtomicTaskStore(context.filesDir)).list().single().id
            // A persisted record can precede the Compose acknowledgement clearing the draft.
            // Require that actual acknowledgement before scrolling to the saved row, never a
            // transient editable field with the same text.
            compose.waitUntil(10000) {
                try {
                    scrollTo(hasTestTag("draft"))
                    compose.onNodeWithTag("draft").fetchSemanticsNode().config[SemanticsProperties.EditableText].text.isEmpty()
                } catch (_: AssertionError) { false }
            }
            compose.waitUntil(10000) {
                try {
                    scrollTo(hasTestTag(createdTag))
                    compose.onAllNodesWithTag(createdTag).fetchSemanticsNodes().size == 1 &&
                        compose.onAllNodesWithText(title).fetchSemanticsNodes().size == 1
                } catch (_: AssertionError) { false }
            }
            compose.onNodeWithTag(createdTag).assertIsDisplayed()
            compose.onNodeWithText(title).assertIsDisplayed()
            // The create field can still own the soft keyboard after its ACK. Hide the
            // actual IME and wait for a fully laid-out enabled checkbox before the pointer tap.
            hideImeIfVisible(scenario)
            tapPersistedCheckbox("Completar tarea: " + title)
            try {
                compose.waitUntil(10000) { DemoRepository(AtomicTaskStore(context.filesDir)).list().single().completed }
            } catch (failure: Throwable) {
                compose.onRoot(useUnmergedTree = true).printToLog("NativeDemoCompletionFailure")
                throw failure
            }
            scrollTo(hasTestTag("completed"))
            compose.onNodeWithTag("completed").performClick()
            scrollTo(hasText(title))
            compose.onNodeWithText(title).assertIsDisplayed()
            tapPersistedCheckbox("Volver a pendiente: " + title)
            try {
                compose.waitUntil(10000) { !DemoRepository(AtomicTaskStore(context.filesDir)).list().single().completed }
            } catch (failure: Throwable) {
                compose.onRoot(useUnmergedTree = true).printToLog("NativeDemoReopenFailure")
                throw failure
            }
            scrollTo(hasTestTag("pending"))
            compose.onNodeWithTag("pending").performClick()
            scenario.recreate()
            scrollTo(hasText(title))
            compose.onAllNodesWithText(title).assertCountEquals(1)
            compose.onNodeWithText(title).assertIsDisplayed()
            assertEquals(title, DemoRepository(AtomicTaskStore(context.filesDir)).list().single().text)
            val evidence = File(context.getExternalFilesDir(null), "evidence").apply { mkdirs() }
            val image = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
            checkNotNull(image).let { bitmap ->
                File(evidence, "native-task-journey.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                bitmap.recycle()
            }
        }
    }
    @Test fun corruptLocalDataShowsErrorNotEmptyAndDisallowsReplacement() {
        val file = File(context.filesDir, "taskify-demo-v1.json")
        file.writeText("{invalid")
        ActivityScenario.launch(MainActivity::class.java).use {
            scrollTo(hasTestTag("error"))
            waitFor("error")
            compose.onNodeWithTag("empty").assertDoesNotExist()
            scrollTo(hasTestTag("add"))
            compose.onNodeWithTag("add").assertIsNotEnabled()
            assertEquals("{invalid", file.readText())
        }
    }
}
