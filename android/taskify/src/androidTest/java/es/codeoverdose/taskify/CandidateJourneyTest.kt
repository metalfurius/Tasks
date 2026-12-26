package es.codeoverdose.taskify

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.view.Choreographer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class CandidateJourneyTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun launcherIsExplicitlyUnconfiguredAcrossRecreationAndCannotOfferAuthenticationOrTasks() {
        val context: Context = ApplicationProvider.getApplicationContext()
        assertEquals("es.codeoverdose.taskify", context.packageName)
        assertEquals(PackageManager.PERMISSION_DENIED, context.checkSelfPermission(Manifest.permission.INTERNET))
        ActivityScenario.launch(TaskifyActivity::class.java).use { scenario ->
            fun assertClosed() {
                compose.onNodeWithTag("app-header").assertIsDisplayed().assertTextEquals("Task0s")
                compose.onNodeWithTag("configuration-required").assertIsDisplayed()
                compose.onNodeWithText("Conexión pendiente").assertIsDisplayed()
                compose.onNodeWithText("CANDIDATO ANDROID · SIN CONFIGURAR").assertIsDisplayed()
                for (tag in listOf("login-A", "login-B", "login-google", "sign-out", "draft", "search", "save", "history", "pending", "completed", "empty", "add-task", "editor-sheet", "account-menu", "toggle-search", "personality-feedback", "personality-welcome", "appearance-settings", "calendar-picker", "time-picker-dialog", "gravity-dock", "gravity-focus", "dock-tasks")) {
                    compose.onNodeWithTag(tag).assertDoesNotExist()
                }
            }
            assertClosed()
            scenario.recreate()
            assertClosed()
            compose.waitForIdle()
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            instrumentation.waitForIdleSync()
            val framed = CountDownLatch(1)
            instrumentation.runOnMainSync {
                Choreographer.getInstance().postFrameCallback {
                    Choreographer.getInstance().postFrameCallback { framed.countDown() }
                }
            }
            assertTrue("Rendered frame did not settle", framed.await(5, TimeUnit.SECONDS))
            assertClosed()
            instrumentation.waitForIdleSync()
            val evidence = File(context.getExternalFilesDir(null), "evidence").apply { mkdirs() }
            val bitmap = checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
            File(evidence, "candidate-unconfigured.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
    }
}
