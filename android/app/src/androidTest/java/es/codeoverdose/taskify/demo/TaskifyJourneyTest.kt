package es.codeoverdose.taskify.demo

import android.content.Context
import android.graphics.Bitmap
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.compose.ui.geometry.Rect
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.compose.ui.test.*
import androidx.compose.ui.semantics.SemanticsActions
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
    private fun imeHidden(scenario: ActivityScenario<MainActivity>): Boolean {
        var hidden = false
        scenario.onActivity { activity ->
            val insets = ViewCompat.getRootWindowInsets(activity.window.decorView)
            hidden = insets != null && !insets.isVisible(WindowInsetsCompat.Type.ime()) &&
                insets.getInsets(WindowInsetsCompat.Type.ime()).bottom == 0
        }
        return hidden
    }
    private fun hideImeForCheckbox(scenario: ActivityScenario<MainActivity>, label: String) {
        // Android decor focus is not the Compose focus owner: the actual draft
        // can keep requesting IME after decor.requestFocus(). Transfer focus to
        // the real non-text checkbox, without invoking its click/toggle action.
        scrollTo(hasContentDescription(label))
        compose.onNodeWithContentDescription(label).assertIsDisplayed().assertIsEnabled()
            .performSemanticsAction(SemanticsActions.RequestFocus) { request -> assertTrue(request()) }
        scenario.onActivity { activity ->
            WindowCompat.getInsetsController(activity.window, activity.window.decorView)
                .hide(WindowInsetsCompat.Type.ime())
        }
        try {
            compose.waitUntil(10000) { imeHidden(scenario) }
        } catch (failure: Throwable) {
            compose.onRoot(useUnmergedTree = true).printToLog("NativeDemoImeFocusFailure")
            scenario.onActivity { activity ->
                val insets = ViewCompat.getRootWindowInsets(activity.window.decorView)
                android.util.Log.e("NativeDemoImeFocusFailure", "imeVisible=" +
                    insets?.isVisible(WindowInsetsCompat.Type.ime()) + " imeBottom=" +
                    insets?.getInsets(WindowInsetsCompat.Type.ime())?.bottom)
            }
            throw failure
        }
    }

    private fun tapPersistedCheckbox(scenario: ActivityScenario<MainActivity>, label: String) {
        val beforeFocus = DemoRepository(AtomicTaskStore(context.filesDir)).list().single()
        hideImeForCheckbox(scenario, label)
        val matcher = hasContentDescription(label)
        fun geometry(): Pair<Rect, Rect>? {
            if (!imeHidden(scenario)) return null
            val viewport = compose.onNodeWithTag("task-list").fetchSemanticsNode().boundsInRoot
            val node = compose.onNodeWithContentDescription(label).assertIsDisplayed().assertIsEnabled().fetchSemanticsNode()
            val bounds = node.boundsInRoot
            return if (bounds.height >= node.size.height - 1f && bounds.width >= node.size.width - 1f &&
                bounds.left >= viewport.left - 1f && bounds.right <= viewport.right + 1f &&
                bounds.top >= viewport.top - 1f && bounds.bottom <= viewport.bottom + 1f) viewport to bounds else null
        }
        var settled: Pair<Rect, Rect>? = null
        compose.waitUntil(10000) {
            try {
                scrollTo(matcher)
                compose.waitForIdle()
                val current = geometry()
                val stable = current != null && current == settled
                settled = current
                stable
            } catch (_: AssertionError) { settled = null; false }
        }
        // Re-prove the exact real, full target inside the settled viewport at the
        // point of physical input. Never fall back to a semantic click or a retry.
        compose.waitForIdle()
        assertNotNull(settled)
        assertEquals(settled, geometry())
        assertEquals(beforeFocus, DemoRepository(AtomicTaskStore(context.filesDir)).list().single())
        compose.onNodeWithContentDescription(label).performTouchInput { click(center) }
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
            tapPersistedCheckbox(scenario, "Completar tarea: " + title)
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
            tapPersistedCheckbox(scenario, "Volver a pendiente: " + title)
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
