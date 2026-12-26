package es.codeoverdose.taskify.demo

import android.content.Context
import android.graphics.Bitmap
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
            scrollTo(hasContentDescription("Completar tarea: " + title))
            compose.onNodeWithContentDescription("Completar tarea: " + title).performClick()
            compose.waitUntil(10000) { DemoRepository(AtomicTaskStore(context.filesDir)).list().single().completed }
            scrollTo(hasTestTag("completed"))
            compose.onNodeWithTag("completed").performClick()
            scrollTo(hasText(title))
            compose.onNodeWithText(title).assertIsDisplayed()
            scrollTo(hasContentDescription("Volver a pendiente: " + title))
            compose.onNodeWithContentDescription("Volver a pendiente: " + title).performClick()
            compose.waitUntil(10000) { !DemoRepository(AtomicTaskStore(context.filesDir)).list().single().completed }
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
