package es.codeoverdose.taskify.personal

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.view.accessibility.AccessibilityNodeInfo
import androidx.work.Configuration
import androidx.work.ListenableWorker
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import androidx.work.testing.WorkManagerTestInitHelper
import androidx.work.workDataOf
import es.codeoverdose.taskify.client.ClientIdentity
import es.codeoverdose.taskify.client.PERSONAL_GOOGLE_KEY
import es.codeoverdose.taskify.demo.TaskInstant
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicReference
import org.junit.FixMethodOrder
import org.junit.runners.MethodSorters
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
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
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

    private fun permissionChoice(allow: Boolean) {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val suffix = if (allow) "permission_allow_button" else "permission_deny_button"
        val deadline = android.os.SystemClock.uptimeMillis() + 10_000
        while (android.os.SystemClock.uptimeMillis() < deadline) {
            val root = automation.rootInActiveWindow
            val button = listOf("com.android.permissioncontroller", "com.google.android.permissioncontroller")
                .asSequence().flatMap { pkg -> root?.findAccessibilityNodeInfosByViewId("$pkg:id/$suffix").orEmpty().asSequence() }
                .firstOrNull { it.isEnabled && it.isClickable }
            if (button?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) return
            Thread.sleep(100)
        }
        fail("Actual Android notification permission choice was not presented")
    }

    private fun systemCapture(context: Context, name: String) {
        val bitmap = checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
        val directory = File(context.getExternalFilesDir(null), "evidence").apply { mkdirs() }
        File(directory, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }

    private fun awaitCondition(message: String, test: () -> Boolean) {
        val deadline = android.os.SystemClock.uptimeMillis() + 15_000
        while (android.os.SystemClock.uptimeMillis() < deadline) {
            if (test()) return
            Thread.sleep(100)
        }
        assertTrue(message, test())
    }

    @Test fun explicitPersonalFlowAndTaskEntryRemainSyntheticAndOwnerScoped() {
        val context: Context = ApplicationProvider.getApplicationContext()
        assertEquals(FIXTURE_PACKAGE, context.packageName)
        assertIsolation(context)
        assertIsolation(InstrumentationRegistry.getInstrumentation().context)
        assertTrue(FirebaseApp.getApps(context).isEmpty())
        assertThrows(IllegalArgumentException::class.java) { LiveComposition.obtain(context) }
        assertEquals(0, FixtureProof.opened)
        val quiet = ReminderQuiet()
        val start = (System.currentTimeMillis() / 60_000 + 5) * 60_000
        val expectedDue = (0..23).map { start + it * 60 * 60 * 1000L }
            .first { !quiet.contains(it, ZoneId.systemDefault()) }
        FixtureProof.nextInitialDue = TaskInstant(expectedDue / 1000, 0)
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
            val reminders = (context as PersonalApplication).reminders()
            assertFalse(reminders.state.value.enabled)
            compose.onNodeWithTag("account-menu").performClick()
            ready("reminder-settings")
            compose.onNodeWithTag("reminder-settings").performClick()
            compose.onNodeWithTag("reminder-status").assertTextEquals("Desactivados.")
            compose.onNodeWithTag("reminder-enable").performScrollTo().assertIsEnabled()
            if (!reminders.permissionGranted()) {
                compose.onNodeWithTag("reminder-enable").performClick()
                permissionChoice(false)
                compose.waitUntil(10_000) { reminders.state.value.blocked }
                assertFalse(reminders.state.value.enabled)
                assertFalse(reminders.permissionGranted())
                compose.onNodeWithTag("reminder-enable").performScrollTo().performClick()
                permissionChoice(true)
            } else compose.onNodeWithTag("reminder-enable").performClick()
            compose.waitUntil(10_000) { reminders.state.value.enabled }
            compose.onNodeWithTag("reminder-status").assertTextEquals("Activados · Próximo aviso orientativo preparado.")
            assertEquals(expectedDue, ReminderStorage(context).read().plan?.due)
            assertNotNull(ReminderStorage(context).read().grant)
            compose.waitForIdle()
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            awaitCondition("Rendered reminder settings did not show the prepared local schedule") {
                InstrumentationRegistry.getInstrumentation().uiAutomation.rootInActiveWindow
                    ?.findAccessibilityNodeInfosByText("Próximo aviso orientativo preparado")?.isNotEmpty() == true
            }
            systemCapture(context, "local-reminder-settings.png")
            ready("reminder-close")
            compose.onNodeWithTag("reminder-close").performClick()
            absent("reminder-dialog")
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
            assertFalse((context as PersonalApplication).reminders().state.value.enabled)
            assertNull(ReminderStorage(context).read().grant)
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
    @Test fun workerDispatchUsesOnlyBoundedLocalGrantAndConsumesBeforePosting() {
        val context = ApplicationProvider.getApplicationContext<PersonalApplication>()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val manager = checkNotNull(context.getSystemService(NotificationManager::class.java))
        context.reminders().disable()
        assertTrue("Synthetic permission should have been explicitly granted in the UI journey",
            context.reminders().permissionGranted())
        assertTrue(FirebaseApp.getApps(context).isEmpty())
        val baseline = listOf(FixtureProof.opened, FixtureProof.chooserCalls, FixtureProof.taskFactories)
        val zone = ZoneId.of("Europe/Madrid")
        val anchor = ReminderClock(Instant.parse("2026-12-26T11:00:00Z").toEpochMilli(), 100_000, 42, zone)
        val clock = AtomicReference(anchor)
        val selected = AtomicReference<ReminderController>()
        val factory = object : WorkerFactory() {
            override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters): ListenableWorker? =
                if (workerClassName == LocalReminderWorker::class.java.name)
                    LocalReminderWorker(appContext, workerParameters) { token -> selected.get().deliver(token) }
                else null
        }
        WorkManagerTestInitHelper.initializeTestWorkManager(context,
            Configuration.Builder().setWorkerFactory(factory).build())
        val work = WorkManager.getInstance(context)
        val driver = checkNotNull(WorkManagerTestInitHelper.getTestDriver(context))
        val owner = ClientIdentity("synthetic-personal-owner", PERSONAL_GOOGLE_KEY, 100)
        val controller = ReminderController(context, clock::get, { work })
        selected.set(controller)
        controller.accepted(owner)
        val due = anchor.wall + 60_000
        val taskDue = TaskInstant(due / 1000, 0)
        controller.confirmed(owner, listOf(taskDue, taskDue))
        controller.finishEnable(checkNotNull(controller.beginEnable()), true)
        assertTrue(controller.state.value.enabled)
        val storage = ReminderStorage(context)
        val initial = checkNotNull(storage.read().plan)
        assertEquals(due, initial.due)
        assertFalse(String(ReminderLedgerCodec.encode(storage.read()), Charsets.ISO_8859_1).contains(owner.uid))
        controller.confirmed(owner, listOf(taskDue))
        assertEquals(initial.token, storage.read().plan?.token)
        val queued = work.getWorkInfosForUniqueWork(REMINDER_WORK).get(10, TimeUnit.SECONDS)
            .single { it.state == WorkInfo.State.ENQUEUED }
        // Reconstruct a cold local controller: no accepted lease or runtime lookup.
        // The fake clock advances the domain time; WorkManager's real TestDriver
        // permits the actual Worker dispatch independently of Android's real delay.
        val cold = ReminderController(context, clock::get, { work })
        selected.set(cold)
        clock.set(anchor.copy(wall = due, elapsed = anchor.elapsed + 60_000))
        driver.setInitialDelayMet(queued.id)
        try {
            awaitCondition("Worker did not post an actual local notification") {
                manager.activeNotifications.any { it.id == REMINDER_NOTIFICATION }
            }
            val note = manager.activeNotifications.single { it.id == REMINDER_NOTIFICATION }.notification
            assertEquals(Notification.VISIBILITY_SECRET, note.visibility)
            assertNotEquals(NotificationManager.IMPORTANCE_NONE, manager.getNotificationChannel(REMINDER_CHANNEL).importance)
            assertEquals(context.getString(R.string.reminder_title), note.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
            assertEquals(context.getString(R.string.reminder_body), note.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
            assertEquals(context.getString(R.string.reminder_generic_public), note.publicVersion.extras.getCharSequence(Notification.EXTRA_TEXT).toString())
            assertTrue(note.contentIntent.isImmutable)
            assertEquals(context.packageName, note.contentIntent.creatorPackage)
            assertEquals(due, storage.read().consumedThrough)
            assertNull(storage.read().plan)
            instrumentation.uiAutomation.executeShellCommand("cmd statusbar expand-notifications").use { it.fileDescriptor }
            awaitCondition("Actual notification shade did not display Task0s") {
                instrumentation.uiAutomation.rootInActiveWindow?.findAccessibilityNodeInfosByText("Task0s")?.isNotEmpty() == true
            }
            systemCapture(context, "local-reminder-notification.png")
            instrumentation.uiAutomation.executeShellCommand("cmd statusbar collapse").close()

            // A duplicate dispatch after consuming cannot create another notification.
            manager.cancel(REMINDER_NOTIFICATION)
            fun dispatch(token: String) {
                val duplicate = OneTimeWorkRequestBuilder<LocalReminderWorker>()
                    .setInputData(workDataOf(REMINDER_INPUT to token)).build()
                work.enqueue(duplicate).result.get(10, TimeUnit.SECONDS)
                awaitCondition("Synthetic stale Worker did not finish") {
                    work.getWorkInfoById(duplicate.id).get(5, TimeUnit.SECONDS)?.state == WorkInfo.State.SUCCEEDED
                }
                assertFalse(manager.activeNotifications.any { it.id == REMINDER_NOTIFICATION })
            }
            dispatch(initial.token)
            val next = owner.copy(lease = 101)
            cold.accepted(next)
            val later = TaskInstant(due / 1000 + 60, 0)
            cold.confirmed(next, listOf(later))
            val staleToken = checkNotNull(storage.read().plan).token
            cold.invalidate(next)
            assertNull(storage.read().plan); assertNotNull(storage.read().grant)
            cold.confirmed(next, listOf(later))
            assertNotEquals(staleToken, storage.read().plan?.token)
            dispatch(staleToken)
            val beforeLogout = checkNotNull(storage.read().plan).token
            cold.revoked(owner) // a stale old model cannot revoke a newer lease
            assertNotNull(storage.read().grant)
            cold.revoked(next)
            assertNull(storage.read().grant)
            dispatch(beforeLogout)
            cold.accepted(next)
            cold.confirmed(next, listOf(later))
            val requested = checkNotNull(cold.beginEnable())
            cold.revoked(next)
            cold.finishEnable(requested, true)
            assertNull(storage.read().grant) // late OS grant cannot reauthorize logout
            cold.accepted(next)
            cold.confirmed(next, listOf(later))
            cold.finishEnable(checkNotNull(cold.beginEnable()), true)
            val oldBootToken = checkNotNull(storage.read().plan).token
            clock.set(clock.get().copy(boot = 43))
            val rebooted = ReminderController(context, clock::get, { work })
            selected.set(rebooted)
            assertNull(storage.read().plan); assertNotNull(storage.read().grant)
            dispatch(oldBootToken)
            rebooted.accepted(next)
            rebooted.confirmed(next, listOf(later))
            assertNotNull(storage.read().plan)
            manager.deleteNotificationChannel(REMINDER_CHANNEL)
            rebooted.refresh()
            assertNull(storage.read().grant)
            assertFalse(manager.activeNotifications.any { it.id == REMINDER_NOTIFICATION })
            assertEquals(baseline, listOf(FixtureProof.opened, FixtureProof.chooserCalls, FixtureProof.taskFactories))
            assertTrue(FirebaseApp.getApps(context).isEmpty())
            val evidence = File(context.getExternalFilesDir(null), "evidence").apply { mkdirs() }
            File(evidence, "local-reminder-contract.json").writeText(
                """{"actualWorker":true,"actualNotification":true,"coldLocalOnly":true,"secret":true,"immutableOpener":true,"durableConsume":true,"duplicateSuppressed":true,"staleReplan":true,"leaseRevoked":true,"latePermissionRejected":true,"syntheticBootChangeSuppressed":true,"channelRevoked":true,"firebaseUninitialized":true,"physicalTimingNotProven":true}""")
        } finally {
            instrumentation.uiAutomation.executeShellCommand("cmd statusbar collapse").close()
            selected.get().disable()
            manager.cancel(REMINDER_NOTIFICATION)
        }
    }

}
