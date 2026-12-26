package es.codeoverdose.taskify.personal

import android.content.Context
import android.graphics.Bitmap
import android.view.Choreographer
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import es.codeoverdose.taskify.client.*
import es.codeoverdose.taskify.demo.TaskInstant
import es.codeoverdose.taskify.demo.TaskRecord
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CompletableDeferred
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test

/** Actual projected client UI on API36. Controlled Compose clock and an injected
 * standard haptic recorder distinguish UI intent from physical hardware vibration. */
@OptIn(ExperimentalTestApi::class)
class PersonalMotionTest {
    private class TestScale(override var scaleFactor: Float = 1f) : MotionDurationScale
    private val scale = TestScale()
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>(effectContext = scale)
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val owner = ClientIdentity("synthetic-motion-owner", PERSONAL_GOOGLE_KEY, 1)
    private val title = "Tarea sintética de movimiento"
    private var originalTouch = true
    private var originalTheme = TaskTheme.DARK

    @Before fun resetFixturePreference() {
        originalTouch = TaskThemePreferences.touchFeedback(context)
        originalTheme = TaskThemePreferences.read(context)
        TaskThemePreferences.writeTouchFeedback(context, true)
    }
    @After fun restoreFixturePreference() {
        TaskThemePreferences.writeTouchFeedback(context, originalTouch)
        TaskThemePreferences.write(context, originalTheme)
        compose.mainClock.autoAdvance = true
    }

    private class FixtureSession(initial: ClientIdentity) : ClientSession {
        private var identity: ClientIdentity? = initial
        private val observers = mutableListOf<(ClientIdentity?) -> Unit>()
        override fun current() = identity
        override fun claim() = identity
        override fun observe(changed: (ClientIdentity?) -> Unit): ClientSubscription {
            observers.add(changed); changed(identity)
            return ClientSubscription { observers.remove(changed) }
        }
        override suspend fun login(key: String): ClientIdentity = error("Only a synthetic established lease")
        override fun signOut(expected: ClientIdentity) {
            if (identity == expected) loseOwner()
        }
        fun loseOwner() { identity = null; observers.toList().forEach { it(null) } }
        override fun authStatus() = ClientAuthStatus(if (identity == null) ClientAuthPhase.READY else ClientAuthPhase.SIGNED_IN)
    }

    private class FixtureRows(owner: String, title: String) : ClientTaskRepository {
        private var row = TaskRecord("motion-row", title, false, owner, 1.0, TaskInstant(1, 0), null)
        @Volatile var writes = 0
            private set
        private var pending = CompletableDeferred<Boolean>()
        private var taskObserver: ((List<TaskRecord>?, Exception?, Boolean) -> Unit)? = null
        fun stale() { checkNotNull(taskObserver)(null, null, true) }
        fun fresh() { checkNotNull(taskObserver)(listOf(row), null, false) }
        fun prepare() { pending = CompletableDeferred() }
        fun settle(applied: Boolean) { check(pending.complete(applied)) }
        override fun hasRecovery(ticket: SessionTicket) = false
        override fun recover(ticket: SessionTicket) = false
        override suspend fun list(ticket: SessionTicket) = listOf(row)
        override fun watch(ticket: SessionTicket, changed: (List<TaskRecord>?, Exception?, Boolean) -> Unit): ClientSubscription {
            taskObserver = changed
            return ClientSubscription { if (taskObserver === changed) taskObserver = null }
        }
        override suspend fun listHistory(ticket: SessionTicket, cutoff: TaskInstant) = emptyList<HistoryRecord>()
        override fun watchHistory(ticket: SessionTicket, cutoff: TaskInstant, changed: (List<HistoryRecord>?, Exception?, Boolean) -> Unit) = ClientSubscription {}
        override suspend fun create(ticket: SessionTicket, text: String, due: TaskInstant?): String = error("No create in motion fixture")
        override suspend fun edit(ticket: SessionTicket, id: String, text: String, due: TaskInstant?, changeDue: Boolean) { error("No edit") }
        override suspend fun setCompleted(ticket: SessionTicket, id: String, completed: Boolean) {
            check(id == row.id && ticket.uid == row.userId)
            writes++
            if (pending.await()) row = row.copy(completed = completed)
        }
        override suspend fun reorder(ticket: SessionTicket, plan: PendingOrderPlan) { error("No reorder") }
        override suspend fun delete(ticket: SessionTicket, id: String) { error("No delete") }
    }

    private class Recorder : HapticFeedback {
        val confirms = AtomicInteger()
        override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
            if (hapticFeedbackType == HapticFeedbackType.Confirm) confirms.incrementAndGet()
        }
    }

    private fun makeModel(store: ViewModelStore, session: FixtureSession, rows: FixtureRows): TaskifyViewModel =
        ViewModelProvider.create(store, viewModelFactory {
            initializer {
                TaskifyViewModel(ClientProfile.PERSONAL_FIXTURE, existingBackendFactory = { ClientBackend(session, rows) }) {
                    error("No cold connection")
                }
            }
        })[TaskifyViewModel::class]

    private fun ready() = compose.waitUntil(20000) {
        compose.onAllNodes(hasTestTag("add-task") and isEnabled()).fetchSemanticsNodes().isNotEmpty() &&
            compose.onAllNodesWithTag("editor-sheet").fetchSemanticsNodes().isEmpty()
    }
    private fun capture(name: String) {
        val folder = File(context.getExternalFilesDir(null), "evidence").apply { mkdirs() }
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        File(folder, "gravity-motion-" + name + ".png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    private fun backgroundPixel(tag: String, xFraction: Float = 0.125f, yFraction: Float = 0.5f): Int {
        val root = compose.onRoot()
        val origin = root.fetchSemanticsNode().boundsInRoot
        val isDockIcon = tag.startsWith("dock-icon-")
        // A decorative icon is intentionally merged under its selectable tab.
        // Assert the actual input target is displayed, then use exact unmerged
        // stable layout bounds. Never infer visibility from hidden accessibility.
        val bounds = if (isDockIcon) {
            val parent = compose.onNodeWithTag(tag.removePrefix("dock-icon-"))
                .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val icon = compose.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
            assertTrue("Decorative probe has positive bounds inside its visible tab",
                icon.width > 0f && icon.height > 0f && icon.left >= parent.left - 1f &&
                    icon.right <= parent.right + 1f && icon.top >= parent.top - 1f && icon.bottom <= parent.bottom + 1f)
            icon
        } else compose.onNodeWithTag(tag).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val image = root.captureToImage()
        assertTrue("Actual icon region is fully inside the captured root",
            bounds.left >= origin.left - 1f && bounds.top >= origin.top - 1f &&
                bounds.right <= origin.left + image.width + 1f && bounds.bottom <= origin.top + image.height + 1f)
        val x = (bounds.left - origin.left + bounds.width * xFraction).toInt()
        val y = (bounds.top - origin.top + bounds.height * yFraction).toInt()
        assertTrue(x in 0 until image.width && y in 0 until image.height)
        return image.toPixelMap()[x, y].toArgb()
    }

    private fun uncheckedOutline(expected: Int): Int {
        val root = compose.onRoot(); val origin = root.fetchSemanticsNode().boundsInRoot
        val bounds = compose.onNodeWithContentDescription("Completar: " + title).fetchSemanticsNode().boundsInRoot
        val image = root.captureToImage(); val pixels = image.toPixelMap()
        var count = 0
        val left = (bounds.left - origin.left).toInt().coerceAtLeast(0)
        val top = (bounds.top - origin.top).toInt().coerceAtLeast(0)
        val right = (bounds.right - origin.left).toInt().coerceAtMost(image.width)
        val bottom = (bounds.bottom - origin.top).toInt().coerceAtMost(image.height)
        for (y in top until bottom) for (x in left until right)
            if (pixels[x, y].toArgb() == expected) count++
        assertTrue("Actual circular unchecked outline uses solid current-theme pixels", count > 20)
        return expected
    }
    private fun contrast(a: Int, b: Int): Double {
        fun luminance(color: Int): Double {
            fun channel(shift: Int): Double {
                val c = (color ushr shift and 255) / 255.0
                return if (c <= 0.04045) c / 12.92 else Math.pow((c + 0.055) / 1.055, 2.4)
            }
            return channel(16) * 0.2126 + channel(8) * 0.7152 + channel(0) * 0.0722
        }
        val one = luminance(a); val two = luminance(b)
        return (maxOf(one, two) + 0.05) / (minOf(one, two) + 0.05)
    }

    private fun switchThemeAtFrame(nextTheme: TaskTheme, evidenceName: String) {
        compose.mainClock.autoAdvance = true
        compose.onNodeWithTag("account-menu").performClick()
        compose.onNodeWithTag("appearance-settings").performClick()
        val themeOption = compose.onNodeWithTag("theme-" + nextTheme.id).performScrollTo()
        compose.mainClock.autoAdvance = false
        themeOption.performSemanticsAction(SemanticsActions.OnClick)
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeByFrame()
        compose.onNodeWithTag("visual-theme-" + nextTheme.id).assertExists()
        val palette = nextTheme.palette
        assertTrue("Current wordmark is readable on the actual new gradient immediately",
            contrast(palette.onSurface.toInt(), backgroundPixel("gravity-header-region", 0.5f, 0.15f)) >= 4.5)
        assertEquals("Current selected dock icon uses contrasting new accent immediately",
            nextTheme.gravityPalette().onDock.toInt(), backgroundPixel("dock-icon-pending", 0.5f, 0.5f))
        compose.onNodeWithTag("pending").assertIsSelected()
        compose.onNodeWithTag("completed").assertIsNotSelected()
        assertEquals("Actual unchecked task border already uses contrasting new theme",
            nextTheme.gravityPalette().secondaryInk.toInt(), uncheckedOutline(nextTheme.gravityPalette().secondaryInk.toInt()))
        capture(evidenceName)
    }
    private fun plusPixels(): Int {
        val root = compose.onRoot(); val origin = root.fetchSemanticsNode().boundsInRoot
        val bounds = compose.onNodeWithTag("add-task").fetchSemanticsNode().boundsInRoot
        val image = root.captureToImage(); val pixels = image.toPixelMap()
        val palette = TaskThemePreferences.read(context).palette
        val ink = palette.onPrimary.toInt()
        val surface = palette.primary.toInt()
        fun distance(a: Int, b: Int): Int = listOf(16, 8, 0).sumOf { shift ->
            val difference = (a shr shift and 255) - (b shr shift and 255)
            difference * difference
        }
        var count = 0
        // Only the glyph's central region, classifying pixels by nearer color.
        // The real press ripple may tint both colors; it cannot count as glyph scale.
        val left = (bounds.left - origin.left + bounds.width / 4).toInt()
        val top = (bounds.top - origin.top + bounds.height / 4).toInt()
        val right = (bounds.left - origin.left + bounds.width * 3 / 4).toInt()
        val bottom = (bounds.top - origin.top + bounds.height * 3 / 4).toInt()
        for (y in top until bottom) for (x in left until right) {
                val pixel = pixels[x, y].toArgb()
                if (distance(pixel, ink) < distance(pixel, surface)) count++
            }
        return count
    }

    @Test fun decorativeSelectionAndPressUseActualFramesAndZeroScaleSnapsWithoutDelayedTruth() {
        val store = ViewModelStore()
        lateinit var model: TaskifyViewModel
        val rows = FixtureRows(owner.uid, title)
        compose.runOnIdle { model = makeModel(store, FixtureSession(owner), rows) }
        try {
            compose.setContent { TaskifyApp(model) }
            ready()
            compose.onNodeWithTag("pending").assertIsSelected().assertIsDisplayed()
            compose.onNodeWithTag("history").assertIsNotSelected().assertIsDisplayed()
            val before = backgroundPixel("dock-icon-history", 0.5f, 0.5f)
            assertEquals("Actual unselected icon is the current secondary ink",
                originalTheme.gravityPalette().secondaryInk.toInt(), before)
            capture("selection-before")
            compose.mainClock.autoAdvance = false
            compose.onNodeWithTag("history").performSemanticsAction(SemanticsActions.OnClick)
            compose.mainClock.advanceTimeByFrame()
            compose.mainClock.advanceTimeByFrame()
            compose.onNodeWithTag("history").assertIsSelected()
            compose.onNodeWithTag("pending").assertIsNotSelected()
            compose.mainClock.advanceTimeBy(64)
            val intermediate = backgroundPixel("dock-icon-history", 0.5f, 0.5f)
            capture("selection-intermediate")
            compose.mainClock.advanceTimeBy(240)
            val settled = backgroundPixel("dock-icon-history", 0.5f, 0.5f)
            assertEquals("Actual settled icon is the exact current selected ink",
                originalTheme.gravityPalette().onDock.toInt(), settled)
            capture("selection-settled")
            assertNotEquals("Actual history tint changes", before, settled)
            assertNotEquals("Actual 1x intermediate frame differs from start", before, intermediate)
            assertNotEquals("Actual 1x intermediate frame differs from end", settled, intermediate)
            scale.scaleFactor = 0f
            compose.onNodeWithTag("pending").performSemanticsAction(SemanticsActions.OnClick)
            // First frame recomposes; subsequent frame is zero-duration end.
            compose.mainClock.advanceTimeByFrame()
            compose.mainClock.advanceTimeByFrame()
            compose.mainClock.advanceTimeByFrame()
            compose.onNodeWithTag("pending").assertIsSelected()
            compose.onNodeWithTag("pending").assertExists()
            val reduced = backgroundPixel("dock-icon-history", 0.5f, 0.5f)
            capture("selection-zero-scale")
            assertEquals("Zero-scale decorative tint already reached target", before, reduced)
            compose.mainClock.advanceTimeBy(240)
            assertEquals(reduced, backgroundPixel("dock-icon-history", 0.5f, 0.5f))
            scale.scaleFactor = 1f
            // Check rendered first-frame palette contrast in both directions
            // while duration scale is normal, including M3 header/checkbox.
            switchThemeAtFrame(if (originalTheme.dark) TaskTheme.LIGHT else TaskTheme.DARK, "theme-snap")
            switchThemeAtFrame(originalTheme, "theme-snap-reverse")
            val add = compose.onNodeWithTag("add-task")
            val bounds = add.fetchSemanticsNode().boundsInRoot
            val normalInk = plusPixels()
            assertTrue("Rendered centered plus glyph exists", normalInk > 20)
            add.performTouchInput { down(center) }
            compose.mainClock.advanceTimeBy(160)
            val pressedInk = plusPixels()
            assertEquals("Press keeps actual touch bounds", bounds, add.fetchSemanticsNode().boundsInRoot)
            assertTrue("Only inner plus contracts on the actual pressed frame", pressedInk in 1 until normalInk)
            capture("pressed")
            add.performTouchInput { cancel() }
            compose.mainClock.advanceTimeBy(240)
            assertEquals(bounds, add.fetchSemanticsNode().boundsInRoot)
            assertTrue(kotlin.math.abs(normalInk - plusPixels()) <= maxOf(4, normalInk / 20))
            compose.onNodeWithTag("editor-sheet").assertDoesNotExist()
            assertEquals(0, rows.writes)
            File(File(context.getExternalFilesDir(null), "evidence").apply { mkdirs() }, "gravity-motion-contract.json").writeText(
                "{\"actualIntermediateColor\":true,\"zeroScaleSnaps\":true,\"themeContrastSnaps\":true,\"headerAndCheckboxSnapBothDirections\":true,\"immediateSelection\":true,\"pressInnerGlyphOnly\":true,\"beforeArgb\":\""+before.toUInt().toString(16)+"\",\"intermediateArgb\":\""+intermediate.toUInt().toString(16)+"\",\"settledArgb\":\""+settled.toUInt().toString(16)+"\",\"normalInk\":"+normalInk+",\"pressedInk\":"+pressedInk+",\"writes\":0}")
        } finally {
            compose.mainClock.autoAdvance = true
            compose.runOnIdle { store.clear() }
        }
    }

    private fun tapRow(completed: Boolean) {
        val description = (if (completed) "Volver a pendiente: " else "Completar: ") + title
        compose.onNodeWithTag("firebase-list").performScrollToNode(hasContentDescription(description))
        compose.onNodeWithContentDescription(description).assertIsDisplayed().assertIsEnabled().performClick()
    }

    private fun changeTouch(enabled: Boolean) {
        compose.onNodeWithTag("account-menu").performClick()
        compose.onNodeWithTag("appearance-settings").assertIsDisplayed().performClick()
        val toggle = compose.onNodeWithTag("touch-feedback").performScrollTo()
        if (enabled) toggle.assertIsOff() else toggle.assertIsOn()
        toggle.performClick()
        if (enabled) toggle.assertIsOn() else toggle.assertIsOff()
        compose.onNodeWithTag("appearance-close").performClick()
        val preferences = File(context.applicationInfo.dataDir, "shared_prefs/taskify_visual_v1.xml")
        compose.waitUntil(20000) { runCatching { preferences.readText().contains("name=\"touch_feedback\" value=\"" + enabled + "\"") }.getOrDefault(false) }
        assertEquals(enabled, TaskThemePreferences.touchFeedback(context))
    }

    @Test fun onlyAppliedForegroundReceiptConfirmsOnceAndOptOutOrStaleOwnerNeverReplays() {
        val store = ViewModelStore()
        val session = FixtureSession(owner)
        val rows = FixtureRows(owner.uid, title)
        val recorder = Recorder()
        lateinit var model: TaskifyViewModel
        compose.runOnIdle { model = makeModel(store, session, rows) }
        val restoration = StateRestorationTester(compose)
        try {
            restoration.setContent {
                CompositionLocalProvider(LocalHapticFeedback provides recorder) { TaskifyApp(model) }
            }
            ready()
            tapRow(false)
            compose.waitUntil(20000) { model.state.value.saving && rows.writes == 1 }
            assertEquals(0, recorder.confirms.get())
            assertNull(model.state.value.feedback)
            compose.runOnIdle { rows.settle(true) }
            compose.waitUntil(20000) { recorder.confirms.get() == 1 && !model.state.value.saving }
            compose.onNodeWithTag("personality-feedback").assertIsDisplayed()
            restoration.emulateSavedInstanceStateRestore()
            ready()
            assertEquals(1, recorder.confirms.get())
            compose.onNodeWithTag("personality-feedback").assertDoesNotExist()

            // App-private opt-out is real, does not change the actual task operation,
            // and turning it on again cannot replay the previous acknowledgment.
            changeTouch(false)
            changeTouch(true)
            compose.onNodeWithTag("completed").performClick()
            compose.runOnIdle { rows.prepare() }
            tapRow(true)
            compose.waitUntil(20000) { model.state.value.saving && rows.writes == 2 }
            // Another UI can persist an opt-out after the operation was armed.
            // The actual preference is authoritative at emission, not stale composition.
            compose.runOnUiThread { TaskThemePreferences.writeTouchFeedback(context, false); rows.settle(true) }
            ready()
            compose.onNodeWithTag("personality-feedback").assertIsDisplayed()
            assertEquals(1, recorder.confirms.get())
            changeTouch(true)
            assertEquals(1, recorder.confirms.get())

            // An off→on pair before a frame also invalidates the earlier tactile arm,
            // despite the authoritative preference being on again at emission.
            compose.onNodeWithTag("pending").performClick()
            compose.runOnIdle { rows.prepare() }
            tapRow(false)
            compose.waitUntil(20000) { model.state.value.saving && rows.writes == 3 }
            compose.mainClock.autoAdvance = false
            compose.runOnUiThread {
                TaskThemePreferences.writeTouchFeedback(context, false)
                TaskThemePreferences.writeTouchFeedback(context, true)
                rows.settle(true)
            }
            compose.mainClock.autoAdvance = true
            ready()
            assertTrue(model.state.value.tasks.single().completed)
            assertTrue(TaskThemePreferences.touchFeedback(context))
            assertEquals(1, recorder.confirms.get())

            // A known SDK-like completion with a contradicting read-back gets no success.
            compose.onNodeWithTag("completed").performClick()
            compose.runOnIdle { rows.prepare() }
            tapRow(true)
            compose.waitUntil(20000) { model.state.value.saving && rows.writes == 4 }
            compose.runOnIdle { rows.settle(false) }
            ready()
            assertNotNull(model.state.value.error)
            assertFalse(model.state.value.confirmed)
            compose.onNodeWithTag("personality-feedback").assertDoesNotExist()
            assertEquals(1, recorder.confirms.get())

            // An acknowledged write whose receipt became stale before the first applied
            // frame cannot buzz. A later fresh read may display the current receipt silently.
            compose.runOnIdle { rows.prepare() }
            tapRow(true)
            compose.waitUntil(20000) { model.state.value.saving && rows.writes == 5 }
            compose.mainClock.autoAdvance = false
            compose.runOnUiThread { rows.settle(true) }
            compose.waitUntil(20000) { !model.state.value.saving && model.state.value.feedback != null }
            compose.runOnUiThread { rows.stale() }
            compose.mainClock.advanceTimeBy(100)
            compose.onNodeWithTag("personality-feedback").assertDoesNotExist()
            compose.onNodeWithTag("add-task").assertIsNotEnabled()
            compose.runOnUiThread { rows.fresh() }
            compose.mainClock.autoAdvance = true
            ready()
            assertFalse(model.state.value.tasks.single().completed)
            assertEquals(1, recorder.confirms.get())

            // A stale→fresh pair can be conflated into a single StateFlow render.
            // The VM's exact tactile freshness fence, not a visual effect, must disarm it.
            compose.onNodeWithTag("pending").performClick()
            compose.runOnIdle { rows.prepare() }
            tapRow(false)
            compose.waitUntil(20000) { model.state.value.saving && rows.writes == 6 }
            compose.mainClock.autoAdvance = false
            compose.runOnUiThread { rows.settle(true) }
            compose.waitUntil(20000) { !model.state.value.saving && model.state.value.feedback != null }
            compose.runOnUiThread { rows.stale(); rows.fresh() }
            compose.mainClock.autoAdvance = true
            ready()
            assertTrue(model.state.value.tasks.single().completed)
            assertTrue(model.state.value.confirmed)
            assertEquals(1, recorder.confirms.get())

            // A real Activity pause while an otherwise successful action is unresolved
            // disarms touch feedback. Resuming may show current data, not a replay buzz.
            compose.onNodeWithTag("completed").performClick()
            compose.runOnIdle { rows.prepare() }
            tapRow(true)
            compose.waitUntil(20000) { model.state.value.saving && rows.writes == 7 }
            compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
            compose.runOnUiThread { rows.settle(true) }
            compose.waitUntil(20000) { !model.state.value.saving && model.state.value.feedback != null }
            assertEquals(1, recorder.confirms.get())
            compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            ready()
            assertFalse(model.state.value.tasks.single().completed)
            assertEquals(1, recorder.confirms.get())

            // A newer/absent accepted owner invalidates the old pending receipt.
            compose.onNodeWithTag("pending").performClick()
            compose.runOnIdle { rows.prepare() }
            tapRow(false)
            compose.waitUntil(20000) { model.state.value.saving && rows.writes == 8 }
            compose.runOnIdle { session.loseOwner(); rows.settle(true) }
            compose.waitUntil(20000) { compose.onAllNodesWithTag("signed-out").fetchSemanticsNodes().isNotEmpty() }
            compose.onNodeWithTag("personality-feedback").assertDoesNotExist()
            compose.onNodeWithTag("gravity-dock").assertDoesNotExist()
            assertEquals(1, recorder.confirms.get())
            File(File(context.getExternalFilesDir(null), "evidence").apply { mkdirs() }, "gravity-haptics-contract.json").writeText(
                "{\"normalConfirmedRequests\":1,\"noReplayRestore\":true,\"optOutPersists\":true,\"conflatedOptOutSilent\":true,\"mismatchSilent\":true,\"staleSilent\":true,\"conflatedStaleSilent\":true,\"pauseSilent\":true,\"ownerSwitchSilent\":true,\"physicalMotorTested\":false}")
        } finally {
            compose.mainClock.autoAdvance = true
            compose.runOnIdle { store.clear() }
        }
    }
    /** Actual IME window state; Compose idleness alone does not synchronize
     * system keyboard animation or the resulting scroll viewport. */
    private fun waitSearchIme(visible: Boolean) {
        compose.waitUntil(20000) {
            var matched = false
            compose.activityRule.scenario.onActivity { activity ->
                val ime = WindowInsetsCompat.Type.ime()
                val insets = ViewCompat.getRootWindowInsets(activity.window.decorView)
                matched = insets != null && insets.isVisible(ime) == visible &&
                    (if (visible) insets.getInsets(ime).bottom > 0 else insets.getInsets(ime).bottom == 0)
            }
            matched
        }
        compose.waitForIdle()
    }

    private fun captureSearchWindow(name: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.waitForIdleSync()
        val rendered = CountDownLatch(1)
        instrumentation.runOnMainSync {
            Choreographer.getInstance().postFrameCallback {
                Choreographer.getInstance().postFrameCallback { rendered.countDown() }
            }
        }
        assertTrue("Actual search window did not render", rendered.await(5, TimeUnit.SECONDS))
        instrumentation.waitForIdleSync()
        val bitmap = checkNotNull(instrumentation.uiAutomation.takeScreenshot())
        val folder = File(context.getExternalFilesDir(null), "evidence").apply { mkdirs() }
        try {
            File(folder, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } finally { bitmap.recycle() }
    }

    @Test fun searchedTaskReceiptIsVisibleAndConsumedBeforeQueryClearAndRestore() {
        val store = ViewModelStore(); val rows = FixtureRows(owner.uid, title); val recorder = Recorder()
        lateinit var model: TaskifyViewModel
        compose.runOnIdle { model = makeModel(store, FixtureSession(owner), rows) }
        val restoration = StateRestorationTester(compose)
        var density = 0f
        try {
            restoration.setContent {
                DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(DpSize(320.dp, 640.dp)) then
                    DeviceConfigurationOverride.FontScale(1.5f)) {
                    val actualDensity = LocalDensity.current.density
                    SideEffect { density = actualDensity }
                    CompositionLocalProvider(LocalHapticFeedback provides recorder) { TaskifyApp(model) }
                }
            }
            ready()
            // Idle decoration yields compact space, never a real applied ACK.
            compose.onNodeWithTag("personality-workload", useUnmergedTree = true).assertDoesNotExist()
            compose.onNodeWithTag("toggle-search").performClick()
            val search = compose.onNodeWithTag("search")
            search.performTextInput("movimiento")
            waitSearchIme(true)
            assertEquals("movimiento", search.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
            captureSearchWindow("gravity-motion-search-ime-shown.png")
            // Use the actual Search editor action, just as a user does. At 320dp
            // / 150% a still-open keyboard can obscure an otherwise composed row.
            // Do not tap that clipped node, synthesize a write or clear the query.
            search.performImeAction()
            waitSearchIme(false)
            assertEquals("movimiento", search.fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
            assertEquals(0, rows.writes)
            assertEquals(0, recorder.confirms.get())
            assertFalse(model.state.value.saving)

            val description = "Completar: " + title
            val list = compose.onNodeWithTag("firebase-list")
            list.performScrollToNode(hasContentDescription(description))
            compose.onAllNodesWithContentDescription(description).assertCountEquals(1)
            val checkbox = compose.onNodeWithContentDescription(description).assertIsDisplayed().assertIsEnabled()
            val node = checkbox.fetchSemanticsNode()
            val bounds = node.boundsInRoot
            val viewport = list.fetchSemanticsNode().boundsInRoot
            val dockTop = compose.onNodeWithTag("gravity-dock").fetchSemanticsNode().boundsInRoot.top
            assertTrue("Measured density", density > 0f)
            assertTrue("Full, unobstructed 48dp checkbox in the actual list viewport",
                bounds.width >= 48 * density - 1 && bounds.height >= 48 * density - 1 &&
                    bounds.width >= node.size.width - 1 && bounds.height >= node.size.height - 1 &&
                    bounds.left >= viewport.left - 1 && bounds.right <= viewport.right + 1 &&
                    bounds.top >= viewport.top - 1 && bounds.bottom <= minOf(viewport.bottom, dockTop) + 1)
            captureSearchWindow("gravity-motion-search-ime-hidden.png")
            // Physical pointer input on the visible control, never a direct model
            // call or a semantic action that could activate an obscured node.
            checkbox.performTouchInput { click(center) }
            compose.waitUntil(20000) { model.state.value.saving && rows.writes == 1 }
            compose.runOnIdle { rows.settle(true) }
            compose.waitUntil(20000) { recorder.confirms.get() == 1 && !model.state.value.saving }
            compose.onNodeWithTag("personality-feedback").assertIsDisplayed()
            compose.onNodeWithText("Tarea completada. Estadísticamente improbable, pero confirmado.").assertIsDisplayed()
            capture("searched-feedback")
            compose.onNodeWithTag("dismiss-feedback").assertIsDisplayed().performClick()
            compose.onNodeWithTag("personality-feedback").assertDoesNotExist()
            compose.onNodeWithTag("clear-search").performClick()
            ready()
            assertEquals(1, recorder.confirms.get())
            restoration.emulateSavedInstanceStateRestore()
            ready()
            compose.onNodeWithTag("personality-feedback").assertDoesNotExist()
            assertEquals(1, recorder.confirms.get())
            assertEquals(1, rows.writes)
            File(File(context.getExternalFilesDir(null), "evidence").apply { mkdirs() }, "gravity-search-ime-contract.json").writeText(
                "{\"actualImeShown\":true,\"searchActionDismissedIme\":true,\"queryPreserved\":true,\"full48dpUnobstructed\":true,\"physicalPointer\":true,\"preTapWrites\":0,\"postTapWrites\":1,\"singleAppliedConfirm\":true,\"noReplayAfterRestore\":true,\"physicalDevice\":false}")
        } finally { compose.runOnIdle { store.clear() } }
    }

}
