package es.codeoverdose.taskify.demo

import android.content.Context
import android.graphics.Bitmap
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.compose.ui.test.*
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
    @Test fun actualEntryCreatesCompletesReopensAndSurvivesRecreation() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            waitFor("empty")
            compose.onNodeWithText("PRUEBA LOCAL · SIN CUENTA").assertExists()
            compose.onNodeWithTag("draft").performTextInput("ab")
            compose.onNodeWithTag("add").performScrollTo().performClick()
            waitFor("error")
            compose.onNodeWithTag("draft").performTextClearance()
            val title = "<b>Tarea sintética Android</b>"
            compose.onNodeWithTag("draft").performTextInput(title)
            compose.onNodeWithTag("add").performScrollTo().performClick()
            compose.waitUntil(10000) { DemoRepository(AtomicTaskStore(context.filesDir)).list().size == 1 }
            compose.onNodeWithText(title).performScrollTo().assertIsDisplayed()
            compose.onNodeWithContentDescription("Completar tarea: " + title).performScrollTo().performClick()
            compose.waitUntil(10000) { DemoRepository(AtomicTaskStore(context.filesDir)).list().single().completed }
            compose.onNodeWithTag("completed").performScrollTo().performClick()
            compose.onNodeWithText(title).performScrollTo().assertIsDisplayed()
            compose.onNodeWithContentDescription("Volver a pendiente: " + title).performScrollTo().performClick()
            compose.waitUntil(10000) { !DemoRepository(AtomicTaskStore(context.filesDir)).list().single().completed }
            compose.onNodeWithTag("pending").performScrollTo().performClick()
            scenario.recreate()
            compose.waitUntil(10000) { compose.onAllNodesWithText(title).fetchSemanticsNodes().size == 1 }
            compose.onNodeWithText(title).performScrollTo().assertIsDisplayed()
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
            waitFor("error")
            compose.onNodeWithTag("empty").assertDoesNotExist()
            compose.onNodeWithTag("add").assertIsNotEnabled()
            assertEquals("{invalid", file.readText())
        }
    }
}
