package es.codeoverdose.taskify.personal

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.view.Choreographer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import androidx.compose.ui.test.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.google.firebase.FirebaseApp
import es.codeoverdose.taskify.client.ClientAuthIssue
import es.codeoverdose.taskify.client.TaskThemePreferences
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalTestApi::class)
class PersonalFixtureJourneyTest {
    @get:Rule val compose = createEmptyComposeRule()

    @Suppress("DEPRECATION")
    private fun assertIsolation(context: Context) {
        assertEquals(PackageManager.PERMISSION_DENIED, context.checkSelfPermission(Manifest.permission.INTERNET))
        assertEquals(PackageManager.PERMISSION_DENIED, context.packageManager.checkPermission(Manifest.permission.INTERNET, context.packageName))
        val providers = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PROVIDERS).providers.orEmpty()
        assertFalse(providers.any { it.name == "com.google.firebase.provider.FirebaseInitProvider" })
    }

    private fun ready(tag: String) {
        compose.waitUntil(20_000) {
            compose.onAllNodes(hasTestTag(tag) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithTag(tag).assertIsDisplayed().assertIsEnabled()
    }

    private fun absent(tag: String) {
        compose.waitUntil(20_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty() }
    }

    private fun capture(context: Context, name: String, requireHome: Boolean = false) {
        compose.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.waitForIdleSync()
        val framed = CountDownLatch(1)
        instrumentation.runOnMainSync {
            Choreographer.getInstance().postFrameCallback {
                Choreographer.getInstance().postFrameCallback { framed.countDown() }
            }
        }
        assertTrue("Rendered fixture frame did not settle", framed.await(5, TimeUnit.SECONDS))
        instrumentation.waitForIdleSync()
        val evidence = File(context.getExternalFilesDir(null), "evidence").apply { mkdirs() }
        // The node capture is the actual current app surface, not a possibly older
        // window-buffer screenshot during the transition from rejected to accepted fixture.
        val image = compose.onRoot().captureToImage()
        if (requireHome) {
            val add = compose.onNodeWithTag("add-task").assertIsDisplayed().assertIsEnabled().fetchSemanticsNode().boundsInRoot
            val sampleX = (add.left + add.width / 4f).toInt()
            val sampleY = (add.top + add.height / 2f).toInt()
            assertEquals("Actual Home capture contains the selected enabled dock button",
                TaskThemePreferences.read(context).palette.primary.toInt(), image.toPixelMap()[sampleX, sampleY].toArgb())
        }
        val bitmap = image.asAndroidBitmap()
        File(evidence, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }

    @Test fun explicitPersonalFlowAndTaskEntryRemainSyntheticAndOwnerScoped() {
        val context: Context = ApplicationProvider.getApplicationContext()
        assertEquals(FIXTURE_PACKAGE, context.packageName)
        assertIsolation(context)
        assertIsolation(InstrumentationRegistry.getInstrumentation().context)
        assertTrue(FirebaseApp.getApps(context).isEmpty())
        assertThrows(IllegalArgumentException::class.java) { LiveComposition.obtain(context) }
        assertEquals(0, FixtureProof.opened)
        ActivityScenario.launch(PersonalActivity::class.java).use { scenario ->
            ready("login-google")
            compose.onNodeWithTag("profile-badge").assertTextEquals("PRUEBA PERSONAL · SIN CUENTA REAL")
            compose.onNodeWithTag("login-google").assertTextEquals("Probar acceso a Google (simulado)")
            compose.onNodeWithTag("login-A").assertDoesNotExist()
            compose.onNodeWithTag("login-B").assertDoesNotExist()
            compose.onNodeWithTag("add-task").assertDoesNotExist()
            compose.runOnIdle {
                assertEquals(0, FixtureProof.opened)
                assertEquals(0, FixtureProof.chooserCalls)
                assertEquals(0, FixtureProof.taskFactories)
                FixtureProof.nextLoginIssue = ClientAuthIssue.WRONG_ACCOUNT
            }
            capture(context, "personal-fixture-signed-out.png")
            compose.onNodeWithTag("login-google").performClick()
            ready("login-google")
            compose.onNodeWithTag("personal-auth-status").assertTextEquals("La identidad no coincide con la cuenta autorizada. Selecciona la cuenta correcta o revisa su vinculación.")
            compose.onNodeWithTag("add-task").assertDoesNotExist()
            compose.runOnIdle {
                assertEquals(1, FixtureProof.opened)
                assertEquals(1, FixtureProof.chooserCalls)
                assertEquals(0, FixtureProof.taskFactories)
            }
            compose.onNodeWithTag("login-google").performClick()
            ready("add-task")
            compose.onNodeWithTag("task-personal-fixture-1").assertIsDisplayed()
            compose.onNodeWithTag("account").assertTextEquals("PRUEBA PERSONAL · SIN CUENTA REAL")
            compose.runOnIdle {
                assertEquals(1, FixtureProof.opened)
                assertEquals(2, FixtureProof.chooserCalls)
                assertEquals(1, FixtureProof.taskFactories)
            }
            compose.onNodeWithTag("login-google").assertDoesNotExist()
            compose.onNodeWithTag("gravity-dock").assertIsDisplayed()
            compose.onNodeWithTag("gravity-focus").assertIsDisplayed()
            compose.onNodeWithTag("app-header").assertTextEquals("Task0s").assertIsDisplayed()
            capture(context, "personal-fixture-home.png", requireHome = true)
            compose.onNodeWithTag("add-task").performClick()
            ready("draft")
            compose.onNodeWithTag("draft").performTextInput("Nueva tarea personal sintética")
            ready("save")
            compose.onNodeWithTag("save").performClick()
            absent("editor-sheet")
            ready("add-task")
            compose.onNodeWithTag("task-personal-task-1").assertIsDisplayed()
            compose.onNodeWithText("Nueva tarea personal sintética").assertIsDisplayed()
            scenario.recreate()
            ready("add-task")
            compose.onNodeWithTag("task-personal-task-1").assertIsDisplayed()
            compose.onNodeWithText("Nueva tarea personal sintética").performClick()
            ready("draft")
            compose.onNodeWithTag("draft").performTextReplacement("Tarea personal editada")
            ready("save")
            compose.onNodeWithTag("save").performClick()
            absent("editor-sheet")
            ready("add-task")
            compose.onNodeWithText("Tarea personal editada").assertIsDisplayed()
            compose.onNodeWithContentDescription("Completar: Tarea personal editada").performClick()
            ready("completed")
            compose.onNodeWithTag("completed").performClick()
            compose.onNodeWithTag("task-personal-task-1").assertIsDisplayed()
            compose.onNodeWithContentDescription("Volver a pendiente: Tarea personal editada").performClick()
            ready("pending")
            compose.onNodeWithTag("pending").performClick()
            compose.onNodeWithTag("task-personal-task-1").assertIsDisplayed()
            compose.onNodeWithTag("task-menu-personal-task-1").performClick()
            ready("delete-personal-task-1")
            compose.onNodeWithTag("delete-personal-task-1").performClick()
            compose.onNodeWithText("¿Eliminar esta tarea sintética?").assertIsDisplayed()
            compose.onNodeWithText("Se eliminará solo de esta prueba local. No afecta a ninguna tarea real.").assertIsDisplayed()
            compose.onNodeWithText("Cancelar").performClick()
            compose.onNodeWithTag("task-personal-task-1").assertIsDisplayed()
            compose.runOnIdle {
                assertEquals(2, FixtureProof.chooserCalls)
                FixtureProof.nextClearFails = true
            }
            compose.onNodeWithTag("account-menu").performClick()
            ready("sign-out")
            compose.onNodeWithTag("sign-out").performClick()
            ready("retry-credential-cleanup")
            compose.onNodeWithTag("login-google").assertIsNotEnabled()
            compose.onNodeWithTag("task-personal-task-1").assertDoesNotExist()
            compose.onNodeWithTag("add-task").assertDoesNotExist()
            compose.onNodeWithTag("retry-credential-cleanup").performClick()
            ready("login-google")
            compose.runOnIdle { assertEquals(2, FixtureProof.chooserCalls) }
            compose.onNodeWithTag("login-google").performClick()
            ready("add-task")
            compose.onNodeWithTag("task-personal-task-1").assertIsDisplayed()
            compose.runOnIdle { assertEquals(3, FixtureProof.chooserCalls) }
            compose.onNodeWithTag("task-menu-personal-task-1").performClick()
            ready("delete-personal-task-1")
            compose.onNodeWithTag("delete-personal-task-1").performClick()
            ready("confirm-delete")
            compose.onNodeWithText("¿Eliminar esta tarea sintética?").assertIsDisplayed()
            compose.onNodeWithTag("confirm-delete").performClick()
            absent("task-personal-task-1")
            ready("add-task")
            compose.onNodeWithTag("account-menu").performClick()
            ready("sign-out")
            compose.onNodeWithTag("sign-out").performClick()
            ready("login-google")
            compose.onNodeWithTag("task-personal-task-1").assertDoesNotExist()
            assertTrue(FirebaseApp.getApps(context).isEmpty())
        }
    }
}
