package es.codeoverdose.taskify.personal

import android.Manifest
import android.app.KeyguardManager
import android.app.LocaleManager
import android.app.LocaleConfig
import android.os.LocaleList
import android.accessibilityservice.AccessibilityServiceInfo
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import android.app.Notification
import android.app.NotificationManager
import android.view.accessibility.AccessibilityNodeInfo
import androidx.work.Configuration
import androidx.work.ExistingWorkPolicy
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
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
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
            val sampled = image.toPixelMap()[sampleX, sampleY].toArgb()
            val base = TaskThemePreferences.read(context).palette.primary.toInt()
            for (shift in listOf(16, 8, 0)) {
                val actual = sampled ushr shift and 255; val original = base ushr shift and 255
                assertTrue("Actual enabled floating button has the approved bounded luminous tint", actual in original..minOf(255, original + 42))
            }
            compose.onNodeWithTag("app-header").assertTextEquals("Task0s").assertIsDisplayed()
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

    private fun captureReminderDialog(context: Context) {
        compose.onNodeWithTag("reminder-status").performScrollTo().assertIsDisplayed()
            .assertTextEquals("Activados · Próximo aviso orientativo preparado.")
        compose.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.waitForIdleSync()
        val framed = CountDownLatch(1)
        instrumentation.runOnMainSync {
            Choreographer.getInstance().postFrameCallback {
                Choreographer.getInstance().postFrameCallback { framed.countDown() }
            }
        }
        assertTrue("Rendered reminder dialog frame did not settle", framed.await(5, TimeUnit.SECONDS))
        instrumentation.waitForIdleSync()
        compose.onNodeWithTag("reminder-status").assertIsDisplayed()
        val bitmap = compose.onNodeWithTag("reminder-dialog").assertIsDisplayed().captureToImage().asAndroidBitmap()
        val directory = File(context.getExternalFilesDir(null), "evidence").apply { mkdirs() }
        File(directory, "local-reminder-settings.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        systemCapture(context, "local-reminder-settings-window.png")
    }

    private fun shell(command: String): String {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        return ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command))
            .bufferedReader().use { it.readText() }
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
        @Suppress("DEPRECATION")
        val permissions = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS).requestedPermissions.orEmpty()
        assertTrue(Manifest.permission.POST_NOTIFICATIONS in permissions)
        assertFalse(permissions.any { it.contains("EXACT_ALARM") || it.contains("FOREGROUND_SERVICE") ||
            it.contains("FULL_SCREEN_INTENT") || it.contains("IGNORE_BATTERY_OPTIMIZATIONS") })
        assertEquals(PackageManager.PERMISSION_DENIED, context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS))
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
            // The real signed-out language entry launches Android's own per-app
            // Settings activity. No test intent interception or custom selector.
            compose.onNodeWithTag("firebase-list").performScrollToNode(hasTestTag("language-settings"))
            ready("language-settings")
            compose.onNodeWithTag("language-settings").assertTextEquals("Idioma").performClick()
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            awaitCondition("Android app language settings opened") {
                instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString() == "com.android.settings"
            }
            instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            awaitCondition("Returned from language settings to the fixture") {
                instrumentation.uiAutomation.rootInActiveWindow?.packageName?.toString() == context.packageName
            }
            compose.waitUntil(20_000) { compose.onAllNodesWithTag("firebase-list").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("firebase-list").performScrollToNode(hasTestTag("login-google"))
            ready("login-google")
            compose.runOnIdle {
                assertEquals(0, FixtureProof.opened)
                assertEquals(0, FixtureProof.chooserCalls)
                assertEquals(0, FixtureProof.taskFactories)
            }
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
            assertFalse(reminders.permissionGranted())
            compose.onNodeWithTag("reminder-enable").performClick()
            permissionChoice(false)
            compose.waitUntil(10_000) { reminders.state.value.blocked }
            assertFalse(reminders.state.value.enabled)
            assertFalse(reminders.permissionGranted())
            compose.onNodeWithTag("reminder-enable").performScrollTo().performClick()
            permissionChoice(true)
            compose.waitUntil(15_000) { reminders.state.value.enabled && reminders.state.value.scheduled }
            compose.onNodeWithTag("reminder-status").assertTextEquals("Activados · Próximo aviso orientativo preparado.")
            assertEquals(expectedDue, ReminderStorage(context).read().plan?.due)
            assertNotNull(ReminderStorage(context).read().grant)
            captureReminderDialog(context)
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
            verifyPlatformLocales(context, scenario)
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
    /** This is the genuine Android 13+ app-language service, not a replaced resource context.
     * Existing synthetic account and task remain accepted through configuration recreation. */
    private fun verifyPlatformLocales(context: Context, scenario: ActivityScenario<PersonalActivity>) {
        check(android.os.Build.VERSION.SDK_INT >= 33) { "The platform locale test requires Android 13+" }
        val manager = checkNotNull(context.getSystemService(LocaleManager::class.java))
        val initial = manager.applicationLocales
        val packaged = LocaleConfig(context)
        assertEquals(LocaleConfig.STATUS_SUCCESS, packaged.status)
        val supported = checkNotNull(packaged.supportedLocales)
        val declaredTags = List(supported.size()) { supported[it].toLanguageTag() }
        assertEquals("Exactly the three supported locale choices", setOf("es", "en", "fr"), declaredTags.toSet())
        assertEquals(3, declaredTags.size)
        val baseline = listOf(FixtureProof.opened, FixtureProof.chooserCalls, FixtureProof.taskFactories)
        val notifications = checkNotNull(context.getSystemService(NotificationManager::class.java))
        val channel = checkNotNull(notifications.getNotificationChannel(REMINDER_CHANNEL))
        val grant = checkNotNull(ReminderStorage(context).read().grant)
        fun select(language: String, pending: String, completed: String, history: String, menu: String, settings: String,
            channelName: String, channelDetail: String) {
            lateinit var previous: PersonalActivity
            scenario.onActivity { activity ->
                previous = activity
                checkNotNull(activity.getSystemService(LocaleManager::class.java)).applicationLocales = LocaleList.forLanguageTags(language)
            }
            // The platform applies locales asynchronously. Wait for the real replacement
            // Activity before asking Compose for roots (the old hierarchy may be gone).
            awaitCondition("The launcher must recreate for $language") {
                var recreated = false
                try {
                    scenario.onActivity { activity ->
                        recreated = activity !== previous && activity.resources.configuration.locales[0]?.language == language
                    }
                } catch (_: IllegalStateException) { /* ActivityScenario between real lifecycle instances. */ }
                recreated
            }
            compose.waitUntil(20_000) {
                compose.onAllNodes(hasTestTag("pending") and hasContentDescription(pending)).fetchSemanticsNodes().isNotEmpty()
            }
            scenario.onActivity { activity ->
                assertNotSame("Locale change must recreate the real launcher", previous, activity)
                assertEquals(language, checkNotNull(activity.getSystemService(LocaleManager::class.java)).applicationLocales[0]?.language)
                assertEquals(language, activity.resources.configuration.locales[0]?.language)
            }
            ready("add-task")
            awaitCondition("The existing notification channel must use $language copy") {
                val current = notifications.getNotificationChannel(REMINDER_CHANNEL)
                current != null && current.name.toString() == channelName && current.description == channelDetail
            }
            val localized = checkNotNull(notifications.getNotificationChannel(REMINDER_CHANNEL))
            assertEquals(channel.id, localized.id)
            assertEquals(channel.importance, localized.importance)
            assertEquals(channel.canShowBadge(), localized.canShowBadge())
            assertEquals(grant, ReminderStorage(context).read().grant)
            compose.onNodeWithTag("pending").assertContentDescriptionEquals(pending).assertIsDisplayed()
            compose.onNodeWithTag("completed").assertContentDescriptionEquals(completed).assertIsDisplayed()
            compose.onNodeWithTag("history").assertContentDescriptionEquals(history).assertIsDisplayed()
            compose.onNodeWithTag("account-menu").assertContentDescriptionEquals(menu).performClick()
            ready("language-settings")
            compose.onNodeWithTag("language-settings").assertTextEquals(settings).assertIsDisplayed()
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            compose.waitUntil(20_000) { compose.onAllNodesWithTag("language-settings").fetchSemanticsNodes().isEmpty() }
            compose.onNodeWithTag("login-google").assertDoesNotExist()
            compose.onNodeWithTag("task-personal-task-1").assertIsDisplayed()
            compose.onAllNodesWithText("Nueva tarea personal sintética").assertCountEquals(1)
            compose.onNodeWithText("Nueva tarea personal sintética").assertIsDisplayed()
            compose.runOnIdle {
                assertEquals(baseline, listOf(FixtureProof.opened, FixtureProof.chooserCalls, FixtureProof.taskFactories))
            }
        }
        assertEquals("es", initial[0]?.language)
        try {
            select("en", "Pending", "Completed", "History", "Account menu", "Language",
                "Task0s local reminders", "Advisory reminders from your last confirmed list")
            select("fr", "À faire", "Terminées", "Historique", "Menu du compte", "Langue",
                "Rappels locaux de Task0s", "Rappels indicatifs basés sur votre dernière liste confirmée")
            select("es", "Pendientes", "Completadas", "Historial", "Menú de cuenta", "Idioma",
                "Avisos locales de Task0s", "Recordatorios orientativos de tu última lista confirmada")
            scenario.recreate()
            ready("add-task")
            assertEquals("es", manager.applicationLocales[0]?.language)
            compose.onNodeWithTag("task-personal-task-1").assertIsDisplayed()
            compose.onNodeWithTag("history").performClick()
            compose.waitUntil(20_000) {
                compose.onAllNodesWithTag("history-scope").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("firebase-list").performScrollToNode(hasTestTag("history-personal-history-2"))
            compose.onNodeWithTag("history-personal-history-2").assertIsDisplayed()
            compose.onNodeWithText("Tarea creada").assertIsDisplayed()
            compose.onNodeWithText("Nueva tarea personal sintética").assertIsDisplayed()
            compose.onNodeWithTag("firebase-list").performScrollToNode(hasTestTag("history-scope"))
            compose.onNodeWithTag("history-scope").assertTextEquals("Tramo 1 · Cargados: 1")
            compose.onNodeWithTag("pending").performClick()
            ready("add-task")
            compose.onNodeWithTag("task-personal-task-1").assertIsDisplayed()
            compose.runOnIdle {
                assertEquals(baseline, listOf(FixtureProof.opened, FixtureProof.chooserCalls, FixtureProof.taskFactories))
            }
            File(context.getExternalFilesDir(null), "evidence").apply { mkdirs() }
                .resolve("locale-platform-contract.json")
                .writeText("""{"platformLocaleManager":true,"compiledLocaleConfigExact":["es","en","fr"],"declaredLocaleTags":"${declaredTags.sorted().joinToString(",")}","systemLanguageSettingsOpened":true,"languages":["es","en","fr","es"],"realActivityRecreated":true,"selectionSurvivedRecreate":true,"sameAcceptedAccount":true,"literalTaskRetained":true,"historyExactlyOneCreation":true,"existingReminderChannelLocalized":true,"reminderGrantAndChannelSettingsPreserved":true}""")
        } finally {
            if (manager.applicationLocales != initial) manager.applicationLocales = initial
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
        val expireAfterReads = AtomicInteger(-1)
        val readClock = {
            val remaining = expireAfterReads.get()
            if (remaining >= 0 && expireAfterReads.getAndDecrement() == 0) {
                val old = clock.get()
                clock.set(old.copy(wall = old.wall + 2 * 60 * 60 * 1000L + 1,
                    elapsed = old.elapsed + 2 * 60 * 60 * 1000L + 1))
            }
            clock.get()
        }
        val defaultProbe = AtomicBoolean(false)
        val selected = AtomicReference<ReminderController>()
        val factory = object : WorkerFactory() {
            override fun createWorker(appContext: Context, workerClassName: String, workerParameters: WorkerParameters): ListenableWorker? =
                if (workerClassName == LocalReminderWorker::class.java.name && !defaultProbe.getAndSet(false))
                    LocalReminderWorker(appContext, workerParameters) { token -> selected.get().deliver(token) }
                else null
        }
        WorkManagerTestInitHelper.initializeTestWorkManager(context,
            Configuration.Builder().setWorkerFactory(factory).build())
        val work = WorkManager.getInstance(context)
        val driver = checkNotNull(WorkManagerTestInitHelper.getTestDriver(context))
        val owner = ClientIdentity("synthetic-personal-owner", PERSONAL_GOOGLE_KEY, 100)
        val controller = ReminderController(context, readClock, { work })
        selected.set(controller)
        controller.accepted(owner)
        val due = anchor.wall + 60_000
        val taskDue = TaskInstant(due / 1000, 0)
        controller.confirmed(owner, listOf(taskDue, taskDue))
        controller.finishEnable(checkNotNull(controller.beginEnable()), true)
        awaitCondition("Exact WorkManager receipt was not verified") { controller.state.value.enabled && controller.state.value.scheduled }
        val storage = ReminderStorage(context)
        val initial = checkNotNull(storage.read().plan)
        assertEquals(due, initial.due)
        assertFalse(String(ReminderLedgerCodec.encode(storage.read()), Charsets.ISO_8859_1).contains(owner.uid))
        controller.confirmed(owner, listOf(taskDue))
        assertEquals(initial.token, storage.read().plan?.token)
        fun activeExact(token: String): WorkInfo? =
            work.getWorkInfosForUniqueWork(REMINDER_WORK).get(10, TimeUnit.SECONDS)
                .singleOrNull { it.state == WorkInfo.State.ENQUEUED && REMINDER_TAG + token in it.tags }
        val originalWork = checkNotNull(activeExact(initial.token))
        // Simulate interruption after durable ledger commit with no active request.
        work.cancelUniqueWork(REMINDER_WORK).result.get(10, TimeUnit.SECONDS)
        assertEquals(initial.token, storage.read().plan?.token)
        controller.refresh()
        awaitCondition("Orphaned ledger was not repaired") {
            controller.state.value.scheduled && activeExact(initial.token)?.id?.let { it != originalWork.id } == true
        }
        val repaired = checkNotNull(activeExact(initial.token))
        val wrong = reminderToken()
        val wrongWork = OneTimeWorkRequestBuilder<LocalReminderWorker>()
            .setInputData(workDataOf(REMINDER_INPUT to wrong)).addTag(REMINDER_TAG + wrong)
            .setInitialDelay(60_000, TimeUnit.MILLISECONDS).build()
        work.enqueueUniqueWork(REMINDER_WORK, ExistingWorkPolicy.REPLACE, wrongWork).result.get(10, TimeUnit.SECONDS)
        controller.confirmed(owner, listOf(taskDue))
        awaitCondition("Wrong token scheduler state was not replaced") {
            controller.state.value.scheduled && activeExact(initial.token)?.id?.let { it != repaired.id && it != wrongWork.id } == true
        }
        val queued = checkNotNull(activeExact(initial.token))
        // Reconstruct a cold local controller: no accepted lease or runtime lookup.
        // The fake clock advances the domain time; WorkManager's real TestDriver
        // permits the actual Worker dispatch independently of Android's real delay.
        val cold = ReminderController(context, readClock, { work })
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
            assertTrue(note.timeoutAfter in 1..(2 * 60 * 60 * 1000L))
            assertEquals(due, storage.read().consumedThrough)
            assertNull(storage.read().plan)
            val automation = instrumentation.uiAutomation
            val info = automation.serviceInfo
            info.flags = info.flags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS or
                AccessibilityServiceInfo.FLAG_REPORT_VIEW_IDS or AccessibilityServiceInfo.FLAG_INCLUDE_NOT_IMPORTANT_VIEWS
            automation.serviceInfo = info
            // This touches only the synthetic emulator. A SECRET notification is
            // deliberately hidden on a secure lock screen; verify the actual
            // unlocked notification shade rather than querying the launcher root.
            shell("input keyevent KEYCODE_WAKEUP")
            shell("wm dismiss-keyguard")
            val keyguard = checkNotNull(context.getSystemService(KeyguardManager::class.java))
            awaitCondition("Synthetic device remained locked") { !keyguard.isDeviceLocked }
            shell("cmd statusbar expand-notifications")
            val expectedTitle = context.getString(R.string.reminder_title)
            val expectedBody = "El reloj ha hecho su parte."
            fun shade(): Triple<Boolean, Boolean, Boolean> {
                val roots = automation.windows.mapNotNull { it.root } + listOfNotNull(automation.rootInActiveWindow)
                var expanded = false
                var visibleStack = false
                var exact = false
                var traversed = 0
                for (root in roots) {
                    if (root.packageName?.toString() != "com.android.systemui") continue
                    val bounds = Rect(); root.getBoundsInScreen(bounds)
                    if (bounds.height() >= context.resources.displayMetrics.heightPixels / 2) expanded = true
                    val nodes = java.util.ArrayDeque<AccessibilityNodeInfo>(); nodes.add(root)
                    while (nodes.isNotEmpty() && traversed++ < 2000) {
                        val node = nodes.removeFirst()
                        if (node.isVisibleToUser) {
                            val id = node.viewIdResourceName.orEmpty()
                            val kind = node.className?.toString().orEmpty()
                            if (id.contains("notification_stack_scroller") || id.contains("notification_stack_scroll_layout") ||
                                id.contains("notification_row") || id.contains("notification_children_container") ||
                                kind.contains("NotificationStackScrollLayout") || kind.contains("ExpandableNotificationRow")) visibleStack = true
                        }
                        if (node.isVisibleToUser && listOf(node.text, node.contentDescription).any {
                                val value = it?.toString().orEmpty()
                                value.contains(expectedTitle) || value.contains(expectedBody)
                            }) exact = true
                        for (i in 0 until node.childCount) node.getChild(i)?.let(nodes::addLast)
                    }
                }
                return Triple(expanded, visibleStack, exact)
            }
            try {
                fun actualNoteStillActive() = manager.activeNotifications.any { it.id == REMINDER_NOTIFICATION &&
                    it.notification.extras.getCharSequence(Notification.EXTRA_TITLE).toString() == expectedTitle }
                awaitCondition("Actual SystemUI notification shade did not expand") {
                    assertTrue("Actual Task0s notification disappeared while expanding the shade", actualNoteStillActive())
                    val observed = shade()
                    observed.first && (observed.second || observed.third)
                }
                runCatching { automation.waitForIdle(500, 5000) }
                assertTrue("Actual Task0s notification disappeared while shade settled", actualNoteStillActive())
                systemCapture(context, "local-reminder-notification.png")
                // The exact active payload is verified above and again here. Some
                // SystemUI versions expose a merged or redacted accessibility node;
                // the independently reviewed real shade screenshot is the visual gate.
                assertTrue("Actual Task0s notification disappeared before shade capture",
                    actualNoteStillActive())
                println("Synthetic shade capture: expanded/visible notification stack/exact accessible text = " + shade())
            } catch (failure: Throwable) {
                systemCapture(context, "local-reminder-notification-diagnostic.png")
                throw failure
            } finally { shell("cmd statusbar collapse") }

            // A duplicate dispatch while the exact grant remains enabled must not
            // post a replacement. Then an explicit revocation removes the already
            // posted notification before returning (reverse race ordering).
            val originalPost = manager.activeNotifications.single { it.id == REMINDER_NOTIFICATION }.postTime
            fun dispatch(token: String, expectNoPost: Boolean = true) {
                val duplicate = OneTimeWorkRequestBuilder<LocalReminderWorker>()
                    .setInputData(workDataOf(REMINDER_INPUT to token)).build()
                work.enqueue(duplicate).result.get(10, TimeUnit.SECONDS)
                awaitCondition("Synthetic stale Worker did not finish") {
                    work.getWorkInfoById(duplicate.id).get(5, TimeUnit.SECONDS)?.state == WorkInfo.State.SUCCEEDED
                }
                if (expectNoPost) assertFalse(manager.activeNotifications.any { it.id == REMINDER_NOTIFICATION })
            }
            dispatch(initial.token, expectNoPost = false)
            assertEquals(originalPost, manager.activeNotifications.single { it.id == REMINDER_NOTIFICATION }.postTime)
            cold.revoked(owner)
            awaitCondition("Explicit revoke did not remove the posted notification") {
                manager.activeNotifications.none { it.id == REMINDER_NOTIFICATION }
            }
            assertNull(storage.read().grant)
            // Also exercise default reflective Worker construction through the real
            // PersonalApplication controller; old token is revoked, no SDK opens.
            defaultProbe.set(true)
            dispatch(initial.token)
            assertFalse(defaultProbe.get())
            val next = owner.copy(lease = 101)
            cold.accepted(next)
            val later = TaskInstant(due / 1000 + 60, 0)
            cold.confirmed(next, listOf(later))
            cold.finishEnable(checkNotNull(cold.beginEnable()), true)
            val staleToken = checkNotNull(storage.read().plan).token
            cold.invalidate(next)
            assertNull(storage.read().plan); assertNotNull(storage.read().grant)
            cold.confirmed(next, listOf(later))
            assertNotEquals(staleToken, storage.read().plan?.token)
            dispatch(staleToken)
            val beforeLogout = checkNotNull(storage.read().plan).token
            cold.revoked(owner) // a stale old model cannot revoke a newer lease
            assertNotNull(storage.read().grant)
            // Hold an about-to-deliver token immediately before the real controller
            // lock. Revocation must win; releasing it cannot post.
            val waiting = CountDownLatch(1)
            val release = CountDownLatch(1)
            val racing = Thread {
                waiting.countDown()
                if (release.await(5, TimeUnit.SECONDS)) cold.deliver(beforeLogout)
            }
            racing.start()
            assertTrue(waiting.await(5, TimeUnit.SECONDS))
            cold.revoked(next)
            release.countDown()
            racing.join(5000)
            assertFalse(racing.isAlive)
            assertNull(storage.read().grant)
            assertFalse(manager.activeNotifications.any { it.id == REMINDER_NOTIFICATION })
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
            awaitCondition("Boot test plan was not durably queued") { cold.state.value.scheduled }
            val oldBootToken = checkNotNull(storage.read().plan).token
            clock.set(clock.get().copy(boot = 43))
            val rebooted = ReminderController(context, readClock, { work })
            selected.set(rebooted)
            assertNull(storage.read().plan); assertNotNull(storage.read().grant)
            dispatch(oldBootToken)
            rebooted.accepted(next)
            rebooted.confirmed(next, listOf(later))
            awaitCondition("Final gate test plan was not durably queued") { rebooted.state.value.scheduled }
            val currentPlan = checkNotNull(storage.read().plan)
            val finalGate = ReminderController(context, readClock, { work })
            selected.set(finalGate)
            val old = clock.get()
            clock.set(old.copy(wall = currentPlan.due, elapsed = old.elapsed + currentPlan.due - old.wall))
            // With no in-memory projection, reads are refresh, pre-consume, final
            // post check. Expire only at that exact final check after durable claim.
            expireAfterReads.set(2)
            dispatch(currentPlan.token)
            assertEquals(currentPlan.due, storage.read().consumedThrough)
            assertNull(storage.read().plan)
            assertEquals(-1, expireAfterReads.get())
            finalGate.accepted(next)
            val future = TaskInstant(clock.get().wall / 1000 + 60, 0)
            finalGate.confirmed(next, listOf(future))
            assertNotNull(storage.read().plan)
            manager.deleteNotificationChannel(REMINDER_CHANNEL)
            finalGate.refresh()
            assertNull(storage.read().grant)
            assertTrue(finalGate.state.value.canEnable) // exact projection retained; no automatic regrant
            assertFalse(manager.activeNotifications.any { it.id == REMINDER_NOTIFICATION })
            finalGate.finishEnable(checkNotNull(finalGate.beginEnable()), true)
            assertNotNull(storage.read().grant)
            assertNotNull(storage.read().plan)
            finalGate.disable()
            assertEquals(baseline, listOf(FixtureProof.opened, FixtureProof.chooserCalls, FixtureProof.taskFactories))
            assertTrue(FirebaseApp.getApps(context).isEmpty())
            val evidence = File(context.getExternalFilesDir(null), "evidence").apply { mkdirs() }
            File(evidence, "local-reminder-contract.json").writeText(
                """{"actualWorker":true,"actualNotification":true,"syntheticDomainClock":true,"coldController":true,"defaultRevokedWorker":true,"permissionDenyAllow":true,"secret":true,"immutableOpener":true,"durableConsume":true,"duplicateSuppressed":true,"orphanRepaired":true,"wrongSchedulerTokenReplaced":true,"staleReplan":true,"leaseRevoked":true,"revocationRace":true,"latePermissionRejected":true,"syntheticBootChangeSuppressed":true,"finalClockFence":true,"channelRevoked":true,"channelExplicitRecovery":true,"firebaseUninitialized":true,"physicalTimingNotProven":true}""")
        } finally {
            shell("cmd statusbar collapse")
            selected.get().disable()
            manager.cancel(REMINDER_NOTIFICATION)
        }
    }

}
