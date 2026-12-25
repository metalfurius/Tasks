package es.codeoverdose.taskify.demo

import android.content.Context
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Invoked twice by CI around force-stop + adb install -r, with one ephemeral debug signing identity. */
class UpgradeSmokeTest {
    @get:Rule val compose = createEmptyComposeRule()
    @Test fun syntheticStateSurvivesProcessDeathAndInPlaceApkUpgrade() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val phase = InstrumentationRegistry.getArguments().getString("phase")
        val repository = DemoRepository(AtomicTaskStore(context.filesDir), newId = { "upgrade-fixture" })
        if (phase == "seed") {
            repository.create("Persistencia entre APK de prueba")
            repository.setCompleted("upgrade-fixture", true)
        } else {
            assertEquals("verify", phase)
            assertTrue(repository.list().single { it.id == "upgrade-fixture" }.completed)
        }
        ActivityScenario.launch(MainActivity::class.java).use {
            compose.waitUntil(10000) { compose.onAllNodesWithTag("completed").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("completed").performScrollTo().performClick()
            compose.waitUntil(10000) {
                compose.onAllNodesWithText("Persistencia entre APK de prueba").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("Persistencia entre APK de prueba").performScrollTo().assertIsDisplayed()
        }
    }
}
