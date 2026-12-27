package es.codeoverdose.taskify.emulator

import es.codeoverdose.taskify.client.*
import es.codeoverdose.taskify.firebase.*

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.SystemClock
import android.view.KeyEvent
import android.view.Choreographer
import androidx.compose.ui.test.*
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.geometry.Rect
import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ActivityScenario
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.google.firebase.firestore.Source
import com.google.android.gms.tasks.CancellationTokenSource
import com.google.android.gms.tasks.TaskCompletionSource
import es.codeoverdose.taskify.demo.TaskInstant
import es.codeoverdose.taskify.demo.TaskRecord
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale
import kotlin.math.abs
import kotlin.math.pow
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class FirebaseJourneyTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private fun scroll(matcher: SemanticsMatcher) = compose.onNodeWithTag("firebase-list").performScrollToNode(matcher)
    private fun waitFor(matcher: SemanticsMatcher) = compose.waitUntil(20000) {
        compose.onAllNodes(matcher).fetchSemanticsNodes().isNotEmpty()
    }
    private fun waitVisible(tag: String) = compose.waitUntil(20000) {
        try {
            scroll(hasTestTag(tag))
            compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        } catch (_: AssertionError) { false }
    }
    private fun waitHistoryReady() = compose.waitUntil(20000) {
        try {
            scroll(hasTestTag("history-retry"))
            compose.onAllNodes(hasTestTag("history-retry") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
        } catch (_: AssertionError) { false }
    }
    private fun ready() = compose.waitUntil(20000) {
        // A confirmed save must have consumed the acknowledgement and closed its sheet.
        compose.onAllNodesWithTag("editor-sheet").fetchSemanticsNodes().isEmpty() &&
            compose.onAllNodes(hasTestTag("add-task") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
    }
    /** One deliberate UI retry only after the local SDK reports an actual signed-out error. */
    private fun login(account: String) {
        val tag = "login-" + account
        val clients = EmulatorBackend.get(context)
        repeat(2) { attempt ->
            waitFor(hasTestTag(tag) and isEnabled())
            click(tag)
            try {
                compose.waitUntil(25000) {
                    compose.onAllNodes(hasTestTag("add-task") and isEnabled()).fetchSemanticsNodes().isNotEmpty() ||
                        (compose.onAllNodesWithTag("signed-out").fetchSemanticsNodes().isNotEmpty() &&
                            compose.onAllNodes(hasTestTag("error") and hasText(context.getString(es.codeoverdose.taskify.client.R.string.auth_error))).fetchSemanticsNodes().isNotEmpty() &&
                            compose.onAllNodes(hasTestTag(tag) and isEnabled()).fetchSemanticsNodes().isNotEmpty())
                }
            } catch (failure: Throwable) {
                runCatching { compose.onRoot(useUnmergedTree = true).printToLog("TaskifyLoginFailure") }
                throw failure
            }
            if (compose.onAllNodes(hasTestTag("add-task") and isEnabled()).fetchSemanticsNodes().isNotEmpty()) {
                assertEquals(account, checkNotNull(clients.session.current()).loginKey)
                ready()
                return
            }
            scroll(hasTestTag("error"))
            compose.onNodeWithTag("error").assertIsDisplayed().assertTextEquals(context.getString(es.codeoverdose.taskify.client.R.string.auth_error))
            assertNull(clients.session.current())
            assertNull(clients.auth.currentUser)
            compose.onNodeWithTag("add-task").assertDoesNotExist()
            if (attempt == 1) fail("Local authentication remained unavailable after explicit retry")
            android.util.Log.w("TaskifyLogin", "Local SDK rejected synthetic sign-in; observed signed-out error before one deliberate retry.")
            scroll(hasTestTag(tag))
        }
    }
    private fun openTaskMenu(id: String) {
        val tag = "task-menu-" + id
        scroll(hasTestTag(tag))
        // A semantic node may be clipped by the dock. Verify actual
        // unobstructed geometry and enabled state before a real pointer click.
        compose.waitUntil(20000) {
            try {
                val menu = compose.onNodeWithTag(tag)
                val node = menu.fetchSemanticsNode()
                val rect = node.boundsInRoot
                val dock = compose.onAllNodesWithTag("gravity-dock").fetchSemanticsNodes().singleOrNull()?.boundsInRoot
                val covered = dock != null && rect.bottom > dock.top && rect.top < dock.bottom
                if (covered) {
                    compose.onNodeWithTag("firebase-list").performTouchInput {
                        swipeUp(startY = height * 0.72f, endY = height * 0.42f)
                    }
                    false
                } else {
                    menu.assertIsDisplayed().assertIsEnabled()
                    rect.height >= node.size.height - 1f && rect.width >= node.size.width - 1f
                }
            } catch (_: AssertionError) {
                try { scroll(hasTestTag(tag)) } catch (_: AssertionError) { }
                false
            }
        }
        compose.waitForIdle()
        compose.onNodeWithTag(tag).performTouchInput { click() }
        try {
            waitFor(hasTestTag("edit-" + id))
            compose.onNodeWithTag("edit-" + id).assertIsDisplayed()
        } catch (failure: Throwable) {
            runCatching { compose.onRoot(useUnmergedTree = true).printToLog("TaskifyMenuFailure") }
            throw failure
        }
    }
    private fun closeMenu() {
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.waitForIdle()
    }
    private fun openSearch() {
        if (compose.onAllNodesWithTag("search").fetchSemanticsNodes().isEmpty()) {
            compose.onNodeWithTag("toggle-search").performClick()
            waitFor(hasTestTag("search"))
        }
        scroll(hasTestTag("search"))
    }
    private fun click(tag: String) {
        when {
            tag == "sign-out" -> {
                compose.onNodeWithTag("account-menu").performClick()
                waitFor(hasTestTag("sign-out"))
            }
            tag in setOf("add-task", "toggle-search", "account-menu", "confirm-delete", "history", "pending", "completed") -> waitFor(hasTestTag(tag))
            tag in setOf("date-next", "cancel-date-picker", "cancel-time-picker", "toggle-time-input", "apply-date", "time-back", "appearance-settings") -> waitFor(hasTestTag(tag))
            tag == "view-mode" -> {
                if (compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty()) scroll(hasTestTag(tag))
                compose.onNodeWithTag(tag).assertIsDisplayed().assertIsEnabled()
            }
            tag.startsWith("view-") || tag.startsWith("calendar-jump-") -> waitFor(hasTestTag(tag))
            tag == "order-mode" -> {
                // The real Vistas menu owns List/Calendar/full-list ordering.
                if (compose.onAllNodesWithTag("view-mode").fetchSemanticsNodes().isEmpty()) scroll(hasTestTag("view-mode"))
                compose.onNodeWithTag("view-mode").assertIsDisplayed().performClick()
                waitFor(hasTestTag(tag))
                compose.onNodeWithTag(tag).assertIsDisplayed().assertIsEnabled()
            }
            tag in setOf("save", "cancel-editor", "editor-retry", "date", "clear-date") -> {
                waitFor(hasTestTag(tag))
                compose.onNodeWithTag(tag).performScrollTo()
            }
            listOf("edit-", "delete-", "move-up-", "move-down-").any { tag.startsWith(it) } -> {
                val prefix = listOf("move-up-", "move-down-", "edit-", "delete-").first { tag.startsWith(it) }
                if (compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isEmpty()) openTaskMenu(tag.removePrefix(prefix))
            }
            else -> scroll(hasTestTag(tag))
        }
        compose.onNodeWithTag(tag).performClick()
    }
    private fun type(tag: String, text: String) {
        if (tag == "search") openSearch()
        else if (tag == "draft") {
            if (compose.onAllNodesWithTag("editor-sheet").fetchSemanticsNodes().isEmpty()) click("add-task")
            waitFor(hasTestTag(tag))
            compose.onNodeWithTag(tag).performScrollTo()
        } else scroll(hasTestTag(tag))
        compose.onNodeWithTag(tag).performTextClearance()
        compose.onNodeWithTag(tag).performTextInput(text)
    }
    private fun waitImeHidden(scenario: ActivityScenario<EmulatorActivity>) = compose.waitUntil(20000) {
        var hidden = false
        scenario.onActivity { activity ->
            hidden = ViewCompat.getRootWindowInsets(activity.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == false
        }
        hidden
    }
    /** Capture a completed display frame, not an earlier surface buffer after semantics advance. */
    private fun captureFrame(): Bitmap {
        compose.waitForIdle()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        instrumentation.waitForIdleSync()
        val framed = CountDownLatch(1)
        instrumentation.runOnMainSync {
            Choreographer.getInstance().postFrameCallback {
                Choreographer.getInstance().postFrameCallback { framed.countDown() }
            }
        }
        assertTrue("Two real display frames did not complete", framed.await(5, TimeUnit.SECONDS))
        instrumentation.waitForIdleSync()
        return checkNotNull(instrumentation.uiAutomation.takeScreenshot())
    }

    private fun saveEvidence(name: String, bitmap: Bitmap) {
        val evidence = File(context.getExternalFilesDir(null), "evidence").apply { mkdirs() }
        File(evidence, name).outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    private fun captureEvidence(name: String) {
        val bitmap = captureFrame()
        try { saveEvidence(name, bitmap) } finally { bitmap.recycle() }
    }

    private fun captureCurrentRootEvidence(name: String, requiredTag: String) {
        compose.waitForIdle()
        compose.onNodeWithTag(requiredTag).assertIsDisplayed()
        // A system window buffer may still show the immediately previous saving
        // surface. This is the actual settled current Compose root; separate
        // editor/SystemUI captures retain real keyboard/bar evidence.
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        try { saveEvidence(name, bitmap) } finally { bitmap.recycle() }
    }

    private fun luminance(color: Int): Double {
        fun linear(value: Int): Double {
            val s = value / 255.0
            return if (s <= 0.04045) s / 12.92 else ((s + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * linear(Color.red(color)) + 0.7152 * linear(Color.green(color)) + 0.0722 * linear(Color.blue(color))
    }

    private data class BarPixels(val background: Int, val contrasted: Int, val total: Int) {
        val readable: Boolean get() = background > total * 3 / 4 && contrasted >= maxOf(20, total / 500)
    }

    private fun checkBarPixels(bitmap: Bitmap, x0: Int, x1: Int, y0: Int, y1: Int,
        theme: TaskTheme, navigation: Boolean = false): BarPixels {
        val g = theme.gravityPalette()
        // Actual inset surfaces are gradients now. Count background only inside
        // the complete palette endpoint interval, then demand icon contrast
        // against its worst possible endpoint (not a convenient sampled pixel).
        // This cannot mistake a gradient for an icon and also rejects an old
        // opposite-theme SystemUI surface, which has no background coverage.
        val surfaces = if (navigation) listOf(g.dockStart, g.dockEnd)
            else listOf(theme.palette.background, g.backgroundEnd, g.glow)
        val values = surfaces.map { luminance(it.toInt()) }
        val low = checkNotNull(values.minOrNull()); val high = checkNotNull(values.maxOrNull())
        val worst = if (theme.dark) high else low
        var background = 0; var contrasted = 0
        val width = x1 - x0; val height = y1 - y0
        val pixels = IntArray(width * height)
        bitmap.getPixels(pixels, 0, width, x0, y0, width, height)
        for (pixel in pixels) {
            val value = luminance(pixel)
            if (value >= low - 0.015 && value <= high + 0.015) background++
            val contrast = (maxOf(value, worst) + 0.05) / (minOf(value, worst) + 0.05)
            if (contrast >= 3.0 && (if (theme.dark) value > worst else value < worst)) contrasted++
        }
        return BarPixels(background, contrasted, pixels.size)
    }

    /** SystemUI has its own surface timing. Capture only a real palette + legible bar frame,
     * not a requested controller flag. The two regions are actual system insets, not app text. */
    private fun captureThemeEvidence(name: String, theme: TaskTheme, scenario: ActivityScenario<EmulatorActivity>) {
        var statusHeight = 0
        var navHeight = 0
        scenario.onActivity { activity ->
            val insets = checkNotNull(ViewCompat.getRootWindowInsets(activity.window.decorView))
            statusHeight = insets.getInsets(WindowInsetsCompat.Type.statusBars()).top
            navHeight = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
        }
        assertTrue("Expected visible top status bar and bottom gesture/navigation bar", statusHeight > 0 && navHeight > 0)
        val deadline = SystemClock.elapsedRealtime() + 10000
        var last = ""
        do {
            val bitmap = captureFrame()
            try {
                val status = checkBarPixels(bitmap, 0, bitmap.width, 0, statusHeight, theme)
                val nav = checkBarPixels(bitmap, bitmap.width / 5, bitmap.width * 4 / 5,
                    bitmap.height - navHeight, bitmap.height, theme, navigation = true)
                last = "status=" + status + ", navigation=" + nav
                if (status.readable && nav.readable) {
                    saveEvidence(name, bitmap)
                    return
                }
                if (SystemClock.elapsedRealtime() >= deadline) {
                    saveEvidence(name.removeSuffix(".png") + "-bars-failure.png", bitmap)
                }
            } finally { bitmap.recycle() }
        } while (SystemClock.elapsedRealtime() < deadline)
        fail("Rendered " + theme.id + " system bars did not reach 3:1 icon contrast: " + last)
    }

    private fun assertDateSummary(expected: String) {
        compose.onNodeWithTag("selected-date", useUnmergedTree = true).assertTextEquals(expected)
    }

    @OptIn(ExperimentalMaterial3Api::class)
    private fun selectNativeDue(
        day: LocalDate, hour: Int, minute: Int, scenario: ActivityScenario<EmulatorActivity>? = null,
        exerciseInvalidInput: Boolean = false,
    ): String {
        click("date")
        waitFor(hasTestTag("calendar-picker"))
        // AndroidX Material3 Day semantics expose the full localized date, not the painted
        // day number. Use its native accessible formatter to target the actual calendar cell.
        val description = checkNotNull(DatePickerDefaults.dateFormatter().formatDate(
            TaskDatePolicy.pickerDayMillis(day), Locale.getDefault(), forContentDescription = true))
        val cell = (hasText(description, substring = true) or hasContentDescription(description, substring = true)) and
            hasClickAction() and hasAnyAncestor(hasTestTag("calendar-picker"))
        try {
            // At a month boundary, move forward only if the exact target isn't already
            // present in the actual displayed month; never select the default today instead.
            if (compose.onAllNodes(cell).fetchSemanticsNodes().isEmpty() && day.month != LocalDate.now().month) {
                compose.onNodeWithContentDescription("mes siguiente", substring = true, ignoreCase = true).assertIsDisplayed().assertIsEnabled().performClick()
            }
            waitFor(cell)
            compose.onAllNodes(cell).assertCountEquals(1)
            compose.onNode(cell).assertIsDisplayed().assertIsEnabled().performTouchInput { click() }
            compose.onNode(cell).assertIsSelected()
            if (scenario != null) {
                scenario.recreate()
                waitFor(hasTestTag("calendar-picker"))
                compose.onNode(cell).assertIsSelected()
            }
        } catch (failure: Throwable) {
            runCatching { compose.onNodeWithTag("calendar-picker", useUnmergedTree = true).printToLog("TaskifyDateCell") }
            throw failure
        }
        click("date-next")
        waitFor(hasTestTag("time-clock"))
        compose.onNodeWithTag("time-date-summary").assertIsDisplayed().assertTextEquals(
            TaskDatePolicy.summarize(TaskDatePolicy.pickerCivil(TaskDatePolicy.pickerDayMillis(day), 0, 0)).substringBefore(" · "))
        click("toggle-time-input")
        waitFor(hasTestTag("time-input"))
        val fieldMatcher = hasSetTextAction() and hasAnyAncestor(hasTestTag("time-input"))
        val fields = compose.onAllNodes(fieldMatcher, useUnmergedTree = true)
        fields.assertCountEquals(2)
        val positions = fields.fetchSemanticsNodes().map { it.boundsInRoot.left }
        assertTrue("Hour field must precede minute field in 24h TimeInput", positions[0] < positions[1])
        if (exerciseInvalidInput) {
            fields[0].performTextClearance()
            fields[0].performTextInput("99")
            val shown = fields[0].fetchSemanticsNode().config[SemanticsProperties.EditableText].text
            // A native input may filter impossible digits or retain invalid input; in neither
            // case may the user Apply an impossible 24-hour value.
            if (shown == "99") compose.onNodeWithTag("apply-date").assertIsNotEnabled()
        }
        val hourText = hour.toString().padStart(2, '0')
        val minuteText = minute.toString().padStart(2, '0')
        fields[0].performTextClearance()
        fields[0].performTextInput(hourText)
        fields[1].performTextClearance()
        fields[1].performTextInput(minuteText)
        if (scenario != null) {
            scenario.recreate()
            waitFor(hasTestTag("time-input"))
            val restored = compose.onAllNodes(fieldMatcher, useUnmergedTree = true)
            restored.assertCountEquals(2)
            assertEquals(hour, restored[0].fetchSemanticsNode().config[SemanticsProperties.EditableText].text.toInt())
            assertEquals(minute, restored[1].fetchSemanticsNode().config[SemanticsProperties.EditableText].text.toInt())
            assertTrue(list().none { it.getString("text") == "Android round trip retained" })
        }
        waitFor(hasTestTag("apply-date") and isEnabled())
        compose.onNodeWithTag("apply-date").assertIsDisplayed().performClick()
        val canonical = TaskDatePolicy.pickerCivil(TaskDatePolicy.pickerDayMillis(day), hour, minute)
        val expectedSummary = TaskDatePolicy.summarize(canonical)
        try {
            // The selected-date Text is a child of the OutlinedButton and is merged into
            // that button for accessibility. Await the actual dialog closure plus the
            // exact updated child summary in the unmerged tree, not merely an old tag.
            compose.waitUntil(20000) {
                compose.onAllNodesWithTag("apply-date").fetchSemanticsNodes().isEmpty() &&
                    compose.onAllNodesWithTag("time-picker-dialog", useUnmergedTree = true).fetchSemanticsNodes().isEmpty() &&
                    compose.onAllNodesWithTag("editor-sheet").fetchSemanticsNodes().size == 1 &&
                    compose.onAllNodes(hasTestTag("selected-date") and hasText(expectedSummary), useUnmergedTree = true)
                        .fetchSemanticsNodes().size == 1
            }
            compose.onNodeWithTag("date").performScrollTo().assertIsDisplayed()
            compose.onNodeWithTag("selected-date", useUnmergedTree = true).assertIsDisplayed().assertTextEquals(expectedSummary)
        } catch (failure: Throwable) {
            runCatching { compose.onRoot(useUnmergedTree = true).printToLog("TaskifyDateApply") }
            throw failure
        }
        return canonical
    }

    private fun EmulatorBackend.signOutAccepted() { session.current()?.let(session::signOut) }
    private fun list() = runBlocking {
        val clients = EmulatorBackend.get(context)
        val uid = checkNotNull(clients.auth.currentUser?.uid)
        clients.db.collection("tasks").whereEqualTo("userId", uid).get(Source.SERVER).confirmed().documents
    }
    @Test fun nativeUiAuthenticatesCrudAndAccountSwitchesAgainstActualLocalSdk() {
        val clients = EmulatorBackend.get(context)
        clients.signOutAccepted()
        ActivityScenario.launch(EmulatorActivity::class.java).use { scenario ->
            login("A")
            scroll(hasText("Tarea web compatible"))
            compose.onNodeWithText("Tarea web compatible").assertIsDisplayed()
            // Listener is not limited to the original five-item web pagination.
            compose.waitUntil(20000) { list().size == 7 }
            val literalTag = "task-fixture-7"
            scroll(hasTestTag(literalTag))
            compose.onNodeWithTag(literalTag).assertIsDisplayed()
            compose.onNode(hasText("<b>Texto literal</b>") and
                (hasTestTag(literalTag) or hasAnyAncestor(hasTestTag(literalTag))), useUnmergedTree = true).assertIsDisplayed()
            // Editing text must preserve an unchanged overdue dueDate, including sub-minute precision.
            val overdue = list().single { it.id == "fixture-2" }.getTimestamp("dueDate")
            assertNotNull(overdue)
            click("edit-fixture-2")
            waitFor(hasTestTag("date"))
            val exactOverdue = checkNotNull(overdue)
            val originalDateLabel = TaskDatePolicy.summarize(TaskDatePolicy.format(TaskInstant(exactOverdue.seconds, exactOverdue.nanoseconds)))
            assertDateSummary(originalDateLabel)
            // The existing overdue date is displayed but is not silently replaced by the
            // picker's default today. Cancelling the native calendar leaves the original exact value.
            click("date")
            waitFor(hasTestTag("calendar-picker"))
            captureEvidence("firebase-native-date-picker.png")
            click("cancel-date-picker")
            assertDateSummary(originalDateLabel)
            type("draft", "Tarea vencida editada sin perder precisión")
            click("save")
            compose.waitUntil(20000) { list().single { it.id == "fixture-2" }.getString("text") == "Tarea vencida editada sin perder precisión" }
            ready()
            try {
                waitFor(hasTestTag("personality-feedback"))
                compose.onNodeWithText("Tarea actualizada. Ajustar expectativas es un arte.").assertIsDisplayed()
            } catch (failure: Throwable) {
                compose.onRoot(useUnmergedTree = true).printToLog("TaskifyFeedbackFailure")
                throw failure
            }
            captureCurrentRootEvidence("firebase-native-feedback.png", "personality-feedback")
            compose.onNodeWithTag("personality-feedback").assertIsDisplayed()
            assertEquals(overdue, list().single { it.id == "fixture-2" }.getTimestamp("dueDate"))
            // A confirmed action appears once; recreating the current screen must not replay it.
            scenario.recreate()
            ready()
            compose.onNodeWithTag("personality-feedback").assertDoesNotExist()
            // Validation, create with no date, confirmed server timestamp and shared schema.
            type("draft", "ab")
            click("save")
            compose.onNodeWithTag("editor-error").performScrollTo().assertIsDisplayed()
            assertEquals("ab", compose.onNodeWithTag("draft").fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
            val title = "<b>Android Firebase sintético</b>"
            type("draft", title)
            assertEquals(title, compose.onNodeWithTag("draft").fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
            assertDateSummary("Sin fecha")
            compose.onNodeWithTag("save").assertTextEquals("Añadir tarea")
            click("save")
            // Recreate immediately, while the asynchronous SDK transaction/confirmation may still be pending.
            scenario.recreate()
            try {
                compose.waitUntil(20000) { list().any { it.getString("text") == title } }
            } catch (failure: Exception) {
                compose.onRoot(useUnmergedTree = true).printToLog("TaskifyNativeFailure")
                throw failure
            }
            ready()
            compose.onNodeWithTag("editor-sheet").assertDoesNotExist()
            click("add-task")
            waitFor(hasTestTag("draft"))
            assertEquals("", compose.onNodeWithTag("draft").fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
            type("draft", "Borrador nuevo sin enviar")
            // The first Back hides the keyboard; a second hardware Back cannot discard a dirty sheet.
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            compose.waitUntil(20000) { compose.onAllNodesWithTag("editor-ime-visible").fetchSemanticsNodes().isEmpty() }
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            compose.waitForIdle()
            compose.onNodeWithTag("editor-sheet").assertIsDisplayed()
            assertEquals("Borrador nuevo sin enviar", compose.onNodeWithTag("draft").fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
            scenario.recreate()
            waitFor(hasTestTag("save") and isEnabled())
            assertEquals("Borrador nuevo sin enviar", compose.onNodeWithTag("draft").fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
            type("draft", "")
            click("cancel-editor")
            ready()
            waitImeHidden(scenario)
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            val created = list().single { it.getString("text") == title }
            assertNull(created.get("dueDate"))
            assertNotNull(created.getTimestamp("timestamp"))
            val originalTime = created.getTimestamp("timestamp")
            val id = created.id
            // Both actions on the newly created row are usable: its real menu is unobstructed,
            // and its large title target opens the same editor without going through that menu.
            openTaskMenu(id)
            compose.onNodeWithTag("delete-" + id).assertIsDisplayed()
            closeMenu()
            scroll(hasText(title))
            compose.onNodeWithText(title).assertIsDisplayed().performTouchInput { click() }
            waitFor(hasTestTag("draft"))
            type("draft", "Android editado y sincronizado")
            click("save")
            compose.waitUntil(20000) { list().single { it.id == id }.getString("text") == "Android editado y sincronizado" }
            ready()
            scroll(hasContentDescription("Completar: Android editado y sincronizado"))
            compose.onNodeWithContentDescription("Completar: Android editado y sincronizado").performClick()
            compose.waitUntil(20000) { list().single { it.id == id }.getBoolean("completed") == true }
            ready()
            click("completed")
            scroll(hasContentDescription("Volver a pendiente: Android editado y sincronizado"))
            compose.onNodeWithContentDescription("Volver a pendiente: Android editado y sincronizado").performClick()
            compose.waitUntil(20000) { list().single { it.id == id }.getBoolean("completed") == false }
            ready()
            click("pending")
            assertEquals(originalTime, list().single { it.id == id }.getTimestamp("timestamp"))
            scenario.recreate()
            ready()
            scroll(hasText("Android editado y sincronizado"))
            compose.onAllNodesWithText("Android editado y sincronizado").assertCountEquals(1)
            // Delete is deliberate, with a confirmation; create another record for cross-client verification.
            click("delete-" + id)
            waitFor(hasTestTag("confirm-delete"))
            compose.onNodeWithTag("confirm-delete").performClick()
            compose.waitUntil(20000) { list().none { it.id == id } }
            ready()
            type("draft", "Android round trip retained")
            val zone = ZoneId.systemDefault()
            val today = LocalDate.now(zone)
            // Always select a non-default calendar day, including the end of a month/year.
            val day = today.plusDays(1)
            click("date")
            waitFor(hasTestTag("calendar-picker"))
            scenario.recreate()
            waitFor(hasTestTag("calendar-picker"))
            click("date-next")
            waitFor(hasTestTag("time-clock"))
            captureEvidence("firebase-native-time-picker.png")
            click("cancel-time-picker")
            assertDateSummary("Sin fecha")
            assertEquals("Android round trip retained", compose.onNodeWithTag("draft").fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
            val firstDueText = selectNativeDue(day, 12, 34, scenario, exerciseInvalidInput = true)
            assertEquals("Android round trip retained", compose.onNodeWithTag("draft").fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
            assertTrue(list().none { it.getString("text") == "Android round trip retained" })
            click("clear-date")
            assertDateSummary("Sin fecha")
            assertEquals("Android round trip retained", compose.onNodeWithTag("draft").fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
            assertEquals(firstDueText, selectNativeDue(day, 12, 34))
            captureEvidence("firebase-native-date-selected.png")
            click("save")
            compose.waitUntil(20000) { list().any { it.getString("text") == "Android round trip retained" } }
            ready()
            val withDate = list().single { it.getString("text") == "Android round trip retained" }
            val firstDue = checkNotNull(TaskDatePolicy.parseDue(firstDueText, zone))
            assertEquals(firstDue.seconds, withDate.getTimestamp("dueDate")?.seconds)
            assertEquals(firstDue.nanoseconds, withDate.getTimestamp("dueDate")?.nanoseconds)
            val retainedCreatedTime = withDate.getTimestamp("timestamp")
            click("edit-" + withDate.id)
            assertDateSummary(TaskDatePolicy.summarize(firstDueText))
            click("clear-date")
            assertDateSummary("Sin fecha")
            click("save")
            compose.waitUntil(20000) { list().single { it.id == withDate.id }.get("dueDate") == null }
            ready()
            val clearedDate = list().single { it.id == withDate.id }
            assertNull(clearedDate.get("dueDate"))
            assertEquals(retainedCreatedTime, clearedDate.getTimestamp("timestamp"))
            assertEquals("Android round trip retained", clearedDate.getString("text"))
            assertEquals(clients.auth.currentUser?.uid, clearedDate.getString("userId"))
            click("edit-" + withDate.id)
            assertDateSummary("Sin fecha")
            val editedDueText = selectNativeDue(day, 13, 45)
            click("save")
            val editedDue = checkNotNull(TaskDatePolicy.parseDue(editedDueText, zone))
            compose.waitUntil(20000) {
                list().single { it.id == withDate.id }.getTimestamp("dueDate")?.seconds == editedDue.seconds
            }
            ready()
            val changedDate = list().single { it.id == withDate.id }
            assertEquals(editedDue.nanoseconds, changedDate.getTimestamp("dueDate")?.nanoseconds)
            assertEquals(retainedCreatedTime, changedDate.getTimestamp("timestamp"))
            assertEquals("Android round trip retained", changedDate.getString("text"))
            val dateEvidence = org.json.JSONObject().put("id", withDate.id).put("zone", zone.id)
                .put("civil", editedDueText).put("seconds", editedDue.seconds).put("nanoseconds", editedDue.nanoseconds)
                .put("persistedClear", true).put("provisionalRotation", true)
            File(File(context.getExternalFilesDir(null), "evidence").apply { mkdirs() }, "firebase-native-date-contract.json").writeText(dateEvidence.toString())
            click("sign-out")
            waitFor(hasTestTag("signed-out"))
            compose.onAllNodesWithText("Android round trip retained").assertCountEquals(0)
            login("B")
            compose.waitUntil(20000) { list().size == 5 }
            scroll(hasText("Tarea de otra cuenta sintética"))
            compose.onNodeWithText("Tarea de otra cuenta sintética").assertIsDisplayed()
            compose.onAllNodesWithText("Android round trip retained").assertCountEquals(0)
            click("sign-out")
            waitFor(hasTestTag("signed-out"))
            login("A")
            type("search", "Android round trip retained")
            compose.onNodeWithTag("search").performImeAction()
            waitImeHidden(scenario)
            assertEquals("Android round trip retained",
                compose.onNodeWithTag("search").fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
            val retained = list().single { it.getString("text") == "Android round trip retained" }
            assertEquals(clients.auth.currentUser?.uid, retained.getString("userId"))
            val retainedTag = "task-" + retained.id
            // The search query intentionally equals the title. Target its persisted task row,
            // not the other matching editable-text node in the active search field.
            scroll(hasTestTag(retainedTag))
            compose.onNodeWithTag(retainedTag).assertIsDisplayed()
            compose.onNode(hasText("Android round trip retained") and (hasTestTag(retainedTag) or hasAnyAncestor(hasTestTag(retainedTag))),
                useUnmergedTree = true).assertIsDisplayed()
            val evidence = File(context.getExternalFilesDir(null), "evidence").apply { mkdirs() }
            captureEvidence("firebase-native-journey.png")
            click("clear-search")
            compose.onNodeWithTag("firebase-list").performScrollToIndex(0)
            compose.waitForIdle()
            compose.onNodeWithTag("app-header").assertIsDisplayed().assertTextEquals("Task0s")
            compose.onNodeWithTag("account").assertIsDisplayed()
            compose.onNodeWithTag("personality-workload", useUnmergedTree = true).assertIsDisplayed()
            compose.onNodeWithTag("gravity-focus").assertIsDisplayed()
            compose.onNodeWithTag("gravity-dock").assertIsDisplayed()
            compose.onNodeWithTag("pending").assertIsDisplayed().assertIsSelected()
            compose.onNodeWithTag("history").assertIsDisplayed()
            compose.onAllNodesWithTag("add-task").assertCountEquals(1)
            compose.onNodeWithTag("add-task").assertIsDisplayed()
            val dockTop = compose.onNodeWithTag("gravity-dock").fetchSemanticsNode().boundsInRoot.top
            // Measure actual un-clipped regular task rows in the same API36 home viewport.
            val fullyVisible = list().count { row ->
                if (row.getBoolean("completed") != false) false else {
                    val nodes = compose.onAllNodesWithTag("task-" + row.id).fetchSemanticsNodes()
                    nodes.size == 1 && nodes.single().let { node ->
                        val bounds = node.boundsInRoot
                        bounds.height >= node.size.height - 1f && bounds.width >= node.size.width - 1f && bounds.bottom <= dockTop
                    }
                }
            }
            assertTrue("Gravity Home must display at least five complete task rows above the dock; got " + fullyVisible, fullyVisible >= 5)
            File(evidence, "firebase-native-home-density.json").writeText("{\"fullyVisibleRows\":" + fullyVisible + "}")
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            captureEvidence("firebase-native-entry.png")
            // The featured card IS the sole canonical task. Entering the explicit
            // full-list order view changes presentation only, never server data/history.
            val owner = checkNotNull(clients.session.current()).uid
            val beforeFocus = list().associate { it.id to it.data }
            val historyBeforeFocus = runBlocking {
                clients.db.collection("history").whereEqualTo("userId", owner).get(Source.SERVER).confirmed()
                    .documents.associate { it.id to it.data }
            }
            val focus = checkNotNull(TaskifyViews.gravityFocus(list().map { FirebaseTaskProjection.read(it, owner) }, owner, Instant.now()).next)
            compose.onNodeWithTag("gravity-focus-title", useUnmergedTree = true).assertTextEquals(focus.text).assertIsDisplayed()
            compose.onAllNodesWithTag("task-" + focus.id).assertCountEquals(1)
            click("order-mode")
            compose.onNodeWithTag("gravity-focus").assertDoesNotExist()
            scroll(hasTestTag("task-" + focus.id))
            compose.onNodeWithTag("task-" + focus.id).assertIsDisplayed()
            compose.onNodeWithTag("editor-sheet").assertDoesNotExist()
            assertEquals(beforeFocus, list().associate { it.id to it.data })
            assertEquals(historyBeforeFocus, runBlocking {
                clients.db.collection("history").whereEqualTo("userId", owner).get(Source.SERVER).confirmed()
                    .documents.associate { it.id to it.data }
            })
            captureEvidence("firebase-native-focus-target.png")
            click("pending")
            waitVisible("gravity-focus")
            try {
                runBlocking { clients.db.disableNetwork().confirmed() }
                waitVisible("tasks-stale")
                compose.onNodeWithTag("firebase-list").performScrollToIndex(0)
                compose.waitForIdle()
                compose.onNodeWithTag("gravity-focus").assertDoesNotExist()
                compose.onNodeWithTag("add-task").assertIsNotEnabled()
            } finally { runBlocking { clients.db.enableNetwork().confirmed() } }
            ready()
            waitVisible("gravity-focus")
            click("history")
            waitHistoryReady()
            compose.onNodeWithTag("history").assertIsSelected()
            compose.onNodeWithTag("pending").assertIsNotSelected()
            compose.onNodeWithTag("completed").assertIsNotSelected()
            compose.onAllNodesWithTag("add-task").assertCountEquals(1)
            click("pending")
            // Navigation lives in the fixed dock, not inside the scrollable list.
            compose.onNodeWithTag("pending").assertIsDisplayed().assertIsSelected()
            click("add-task")
            type("draft", "Editor nativo · borrador sin enviar")
            waitFor(hasTestTag("editor-ime-visible"))
            compose.onNodeWithTag("draft").assertIsFocused()
            compose.waitForIdle()
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            captureEvidence("firebase-native-editor.png")
            click("cancel-editor")
            ready()
            waitImeHidden(scenario)
            assertTrue(list().none { it.getString("text") == "Editor nativo · borrador sin enviar" })
        }
    }
    @Test fun visualThemesAreLocalPersistentAndDoNotChangeAccountTasks(): Unit = runBlocking {
        val clients = EmulatorBackend.get(context)
        clients.signOutAccepted()
        TaskThemePreferences.write(context, TaskTheme.DARK)
        clients.session.login("A")
        val before = list().associate { it.id to it.data }
        fun checkBars(scenario: ActivityScenario<EmulatorActivity>, choice: TaskTheme) {
            compose.waitUntil(20000) {
                var correct = false
                scenario.onActivity { activity ->
                    val controller = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
                    correct = controller.isAppearanceLightStatusBars == !choice.dark &&
                        controller.isAppearanceLightNavigationBars == !choice.dark
                }
                correct
            }
        }
        fun select(scenario: ActivityScenario<EmulatorActivity>, choice: TaskTheme) {
            click("account-menu")
            waitFor(hasTestTag("appearance-settings"))
            click("appearance-settings")
            waitFor(hasTestTag("theme-dialog"))
            compose.onNodeWithTag("theme-" + choice.id).assertIsDisplayed().performClick()
            waitFor(hasTestTag("visual-theme-" + choice.id))
            ready()
            checkBars(scenario, choice)
            assertEquals(choice, TaskThemePreferences.read(context))
            // Verify the sole appearance enum was actually persisted to this synthetic app's
            // private preference file, not just the same-process SharedPreferences cache.
            val preference = File(context.applicationInfo.dataDir, "shared_prefs/taskify_visual_v1.xml")
            compose.waitUntil(10000) {
                runCatching { preference.readText().contains("<string name=\"theme\">" + choice.id + "</string>") }.getOrDefault(false)
            }
            assertEquals(before, list().associate { it.id to it.data })
            compose.onNodeWithTag("firebase-list").performScrollToIndex(0)
            compose.waitForIdle()
            compose.onNodeWithTag("app-header").assertTextEquals("Task0s").assertIsDisplayed()
            compose.onNodeWithTag("gravity-focus").assertIsDisplayed()
            compose.onNodeWithTag("gravity-dock").assertIsDisplayed()
            captureThemeEvidence("firebase-native-theme-" + choice.id + ".png", choice, scenario)
        }
        try {
            ActivityScenario.launch(EmulatorActivity::class.java).use { scenario ->
                ready()
                select(scenario, TaskTheme.LIGHT)
                scenario.recreate()
                waitFor(hasTestTag("visual-theme-light"))
                ready()
                checkBars(scenario, TaskTheme.LIGHT)
                select(scenario, TaskTheme.SEPIA)
                select(scenario, TaskTheme.MIDNIGHT)
            }
            // A freshly launched Activity reads the saved preference, not a retained Compose UI.
            ActivityScenario.launch(EmulatorActivity::class.java).use { scenario ->
                waitFor(hasTestTag("visual-theme-midnight"))
                ready()
                checkBars(scenario, TaskTheme.MIDNIGHT)
                captureThemeEvidence("firebase-native-theme-midnight-restored.png", TaskTheme.MIDNIGHT, scenario)
                select(scenario, TaskTheme.DARK)
                click("sign-out")
            }
            val evidence = org.json.JSONObject().put("modes", org.json.JSONArray(listOf("light", "sepia", "midnight", "dark")))
                .put("restored", "midnight").put("sameTasks", true).put("privateDiskPreference", true).put("renderedBarContrast", true)
            File(File(context.getExternalFilesDir(null), "evidence").apply { mkdirs() }, "firebase-native-theme-contract.json").writeText(evidence.toString())
        } finally {
            // Synthetic preference cleanup even on test failure, never actual user data.
            TaskThemePreferences.write(context, TaskTheme.DARK)
            clients.signOutAccepted()
        }
    }

    @Test fun searchAndThirtyDayHistoryAreOwnerScopedAndVisibleBeyondFive(): Unit = runBlocking {
        val clients = EmulatorBackend.get(context)
        clients.signOutAccepted()
        ActivityScenario.launch(EmulatorActivity::class.java).use { scenario ->
            fun fullyHiddenIme(): Boolean {
                var hidden = false
                scenario.onActivity { activity ->
                    val insets = ViewCompat.getRootWindowInsets(activity.window.decorView)
                    hidden = insets != null && !insets.isVisible(WindowInsetsCompat.Type.ime()) &&
                        insets.getInsets(WindowInsetsCompat.Type.ime()).bottom == 0
                }
                return hidden
            }
            fun waitFullyHiddenIme() = compose.waitUntil(20000) { fullyHiddenIme() }
            fun assertSearchValue(query: String) {
                scroll(hasTestTag("search"))
                assertEquals(query, compose.onNodeWithTag("search")
                    .fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
            }
            fun submitQuery(query: String) {
                type("search", query)
                // The real displayed field advertises IME Search; invoking it
                // is a normal user action that dismisses the input without
                // normalizing/clearing the literal search text.
                compose.onNodeWithTag("search").performImeAction()
                waitFullyHiddenIme()
                assertSearchValue(query)
            }
            fun assertSettledVisible(tag: String, text: String? = null) {
                val matcher = hasTestTag(tag)
                fun displayedGeometry(): Pair<Rect, Rect>? {
                    if (!fullyHiddenIme()) return null
                    val viewport = compose.onNodeWithTag("firebase-list").fetchSemanticsNode().boundsInRoot
                    val row = compose.onNode(matcher).assertIsDisplayed().fetchSemanticsNode()
                    val bounds = row.boundsInRoot
                    val dock = compose.onAllNodesWithTag("gravity-dock").fetchSemanticsNodes().singleOrNull()?.boundsInRoot
                    text?.let { compose.onNodeWithText(it).assertIsDisplayed() }
                    return if (bounds.height >= row.size.height - 1f && bounds.width >= row.size.width - 1f &&
                        bounds.left >= viewport.left - 1f && bounds.right <= viewport.right + 1f &&
                        bounds.top >= viewport.top - 1f && bounds.bottom <= viewport.bottom + 1f &&
                        (dock == null || bounds.bottom <= dock.top || bounds.top >= dock.bottom)) viewport to bounds
                    else null
                }
                var settled: Pair<Rect, Rect>? = null
                try {
                    compose.waitUntil(20000) {
                        try {
                            scroll(matcher)
                            compose.waitForIdle()
                            val current = displayedGeometry()
                            val stable = current != null && current == settled
                            settled = current
                            stable
                        } catch (_: AssertionError) { settled = null; false }
                    }
                    compose.waitForIdle()
                    assertNotNull("No settled visible geometry for $tag", settled)
                    assertEquals(settled, displayedGeometry())
                    compose.onNode(matcher).assertIsDisplayed()
                    text?.let { compose.onNodeWithText(it).assertIsDisplayed() }
                } catch (failure: Throwable) {
                    android.util.Log.e("TaskifySearchDisplayFailure", tag)
                    compose.onRoot(useUnmergedTree = true).printToLog("TaskifySearchDisplayFailure")
                    throw failure
                }
            }

            login("A")
            // Search is global within the loaded owner dataset, not just visible/first-page items.
            submitQuery("  áRbOl 🐉  ")
            assertSettledVisible("task-fixture-6", "ÁRBOL 🐉 <b>literal</b>")
            assertSettledVisible("result-count")
            compose.onNodeWithTag("result-count").assertTextEquals("1 tarea")
            click("completed")
            assertSettledVisible("empty")
            submitQuery("cAfÉ")
            assertSettledVisible("task-fixture-3", "Café FINAL ✨")
            scenario.recreate()
            waitFullyHiddenIme()
            assertSearchValue("cAfÉ")
            assertSettledVisible("task-fixture-3", "Café FINAL ✨")
            click("clear-search")
            waitFullyHiddenIme()
            click("history")
            // The fixture newest/oldest order and owner/age restrictions are checked against the real SDK.
            val gate = SessionGate()
            val ticket = checkNotNull(gate.change(clients.session.current()))
            val adapter = FirebaseTaskAdapter(clients.auth, clients.db, gate, clients.writes) { clients.session.current() }
            val rows = adapter.readHistorySegment(ticket, HistoryWindow(TaskifyViews.cutoff(), "sdk-small-history-proof"), null, HISTORY_PAGE_SIZE).rows
            assertTrue(rows.size >= 7)
            val fixtureRows = rows.filter { it.id.startsWith("view-history-a-") }
            assertEquals((7 downTo 1).map { "view-history-a-" + it }, fixtureRows.map { it.id })
            assertTrue(rows.none { it.id == "view-history-old" || it.id == "view-history-b" })
            assertTrue(rows.all { it.userId == ticket.uid })
            try {
                clients.db.collection("history").document("view-history-b").get(Source.SERVER).confirmed()
                fail("Foreign history read must be denied")
            } catch (denied: com.google.firebase.firestore.FirebaseFirestoreException) {
                assertEquals(com.google.firebase.firestore.FirebaseFirestoreException.Code.PERMISSION_DENIED, denied.code)
            }
            waitHistoryReady()
            submitQuery("  hÍSTORIA 🐙  ")
            assertSettledVisible("history-view-history-a-1", "Hístoria 🐙 <script>literal</script>")
            compose.onAllNodesWithText("Actividad privada B").assertCountEquals(0)
            submitQuery("actividad vencida")
            assertSettledVisible("history-segment-no-matches")
            click("clear-search")
            waitFullyHiddenIme()
            // An out-of-band SDK write is detected, but the old segment remains historical
            // until explicit refresh. Never merge a different query moment into the old page.
            clients.db.collection("history").document("history-live-proof").set(mapOf(
                "userId" to ticket.uid, "action" to "Task edited", "taskText" to "Actualización en vivo",
                "timestamp" to com.google.firebase.firestore.FieldValue.serverTimestamp(),
            )).confirmed()
            assertSettledVisible("history-changed")
            compose.onAllNodesWithText("Actualización en vivo").assertCountEquals(0)
            click("history-retry"); waitHistoryReady()
            submitQuery("actualización en vivo")
            assertSettledVisible("history-history-live-proof", "Actualización en vivo")
            click("clear-search")
            waitFullyHiddenIme()
            assertSettledVisible("history-view-history-a-7")
            compose.onNodeWithTag("firebase-list").performScrollToIndex(0)
            compose.waitForIdle()
            compose.onNodeWithTag("app-header").assertIsDisplayed()
            compose.onNodeWithText("Últimos 30 días").assertIsDisplayed()
            waitFullyHiddenIme()
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            val evidence = File(context.getExternalFilesDir(null), "evidence").apply { mkdirs() }
            val bitmap = checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
            File(evidence, "firebase-native-history.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
            submitQuery("hístoria") // deliberately leave a nonempty query when changing accounts
            click("sign-out")
            waitFor(hasTestTag("signed-out"))
            compose.onAllNodesWithText("Hístoria 🐙 <script>literal</script>").assertCountEquals(0)
            login("B")
            click("history")
            waitHistoryReady()
            assertSettledVisible("history-view-history-b", "Actividad privada B")
            openSearch()
            assertSearchValue("")
            submitQuery("hístoria")
            assertSettledVisible("history-segment-no-matches")
            click("sign-out")
        }
    }

    @Test fun historyServerErrorIsNotAnEmptySuccessfulSearch(): Unit = runBlocking {
        val clients = EmulatorBackend.get(context)
        clients.signOutAccepted()
        clients.session.login("A")
        try {
            ActivityScenario.launch(EmulatorActivity::class.java).use { scenario ->
                ready()
                // Offline while editing: the draft and sheet survive stale data and rotation, but save is blocked.
                type("draft", "Borrador sin conexión")
                clients.db.disableNetwork().confirmed()
                waitFor(hasTestTag("editor-stale"))
                compose.onNodeWithTag("save").assertIsNotEnabled()
                // Deliberate retry while actually offline must retain the prior
                // successful server list and this unsent draft, never a fresh empty.
                click("editor-retry")
                waitFor(hasTestTag("editor-error"))
                compose.onNodeWithTag("editor-last-confirmed").performScrollTo().assertTextContains("Solo lectura", substring = true)
                compose.onNodeWithTag("save").assertIsNotEnabled()
                compose.onNodeWithTag("editor-error").performScrollTo().assertIsDisplayed()
                val readDraft = compose.onNodeWithTag("editor-sheet").captureToImage().asAndroidBitmap()
                saveEvidence("firebase-read-continuity-draft.png", readDraft)
                readDraft.recycle()
                scenario.recreate()
                waitFor(hasTestTag("editor-stale"))
                assertEquals("Borrador sin conexión", compose.onNodeWithTag("draft").fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
                compose.onNodeWithTag("save").assertIsNotEnabled()
                clients.db.enableNetwork().confirmed()
                click("editor-retry")
                waitFor(hasTestTag("save") and isEnabled())
                assertEquals("Borrador sin conexión", compose.onNodeWithTag("draft").fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
                click("cancel-editor")
                ready()
                assertTrue(list().none { it.getString("text") == "Borrador sin conexión" })
                type("search", "no existe esta tarea")
                waitVisible("empty")
                scroll(hasTestTag("search"))
                compose.onNodeWithTag("search").performImeAction()
                waitImeHidden(scenario)
                waitVisible("empty")
                compose.onNodeWithTag("empty").assertIsDisplayed()
                captureCurrentRootEvidence("firebase-native-gravity-empty.png", "empty")
                clients.db.disableNetwork().confirmed()
                waitVisible("tasks-stale")
                scroll(hasTestTag("result-count"))
                compose.onNodeWithTag("result-count").assertTextEquals("0 tareas en la última lectura")
                compose.onNodeWithTag("empty").assertDoesNotExist()
                compose.onNodeWithTag("add-task").assertIsNotEnabled()
                clients.db.enableNetwork().confirmed()
                ready()
                waitVisible("empty")
                click("clear-search")

                clients.db.disableNetwork().confirmed()
                click("history")
                waitVisible("history-error")
                compose.onNodeWithTag("history-error").assertIsDisplayed()
                compose.onNodeWithTag("history-empty").assertDoesNotExist()
                captureCurrentRootEvidence("firebase-native-gravity-error.png", "history-error")
                clients.db.enableNetwork().confirmed()
                click("history-retry")
                waitHistoryReady()
                waitVisible("history-view-history-a-7")

                // A previously confirmed history must visibly become stale on a later disconnect.
                clients.db.disableNetwork().confirmed()
                waitVisible("history-stale")
                type("search", "no existe esta actividad")
                // The visible IME Search action keeps the query while making the stale status
                // reachable in the compact history viewport.
                compose.onNodeWithTag("search").performImeAction()
                waitImeHidden(scenario)
                scroll(hasTestTag("search"))
                assertEquals("no existe esta actividad",
                    compose.onNodeWithTag("search").fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
                scroll(hasTestTag("history-stale"))
                compose.onNodeWithTag("history-stale").assertIsDisplayed()
                compose.onNodeWithTag("history-empty").assertDoesNotExist()
                waitVisible("history-last-known-empty")
                scroll(hasTestTag("history-last-confirmed"))
                val historicalLabel = compose.onNodeWithTag("history-last-confirmed")
                    .fetchSemanticsNode().config[SemanticsProperties.Text].joinToString { it.text }
                clients.db.enableNetwork().confirmed()
                // Reconnection cannot silently make an invalidated cursor/current history fresh.
                waitVisible("history-stale")
                scroll(hasTestTag("history-last-confirmed"))
                assertEquals(historicalLabel, compose.onNodeWithTag("history-last-confirmed")
                    .fetchSemanticsNode().config[SemanticsProperties.Text].joinToString { it.text })
                waitVisible("history-last-known-empty")
                compose.onNodeWithTag("history-empty").assertDoesNotExist()
                click("history-retry"); waitHistoryReady()
                waitVisible("history-segment-no-matches")
                compose.onNodeWithTag("history-segment-no-matches").assertIsDisplayed()
                compose.onNodeWithTag("history-empty").assertDoesNotExist()
                click("clear-search"); waitVisible("history-view-history-a-7")
            }
        } finally {
            clients.db.enableNetwork().confirmed()
            clients.signOutAccepted()
        }
    }

    @Test fun manualPendingOrderingUsesFullConfirmedListAndRejectsConcurrentChanges(): Unit = runBlocking {
        val clients = EmulatorBackend.get(context)
        clients.signOutAccepted()
        val initial = listOf("fixture-foreign", "reorder-b-2", "reorder-b-1", "reorder-b-3")
        val finalOrder = listOf("reorder-b-1", "fixture-foreign", "reorder-b-2", "reorder-b-3")
        fun pendingIds(): List<String> = list().filter { it.getBoolean("completed") == false }
            .sortedBy { (it.get("order") as Number).toDouble() }.map { it.id }
        ActivityScenario.launch(EmulatorActivity::class.java).use { scenario ->
            login("B")
            assertEquals(initial, pendingIds())
            val original = list().associateBy { it.id }
            val owner = checkNotNull(clients.auth.currentUser?.uid)
            val beforeHistory = clients.db.collection("history").whereEqualTo("userId", owner).get(Source.SERVER).confirmed().size()
            click("order-mode")
            openTaskMenu("fixture-foreign")
            compose.onNodeWithTag("move-up-fixture-foreign").assertIsNotEnabled()
            closeMenu()
            openTaskMenu("reorder-b-3")
            compose.onNodeWithTag("move-down-reorder-b-3").assertIsNotEnabled()
            closeMenu()
            // Search and completed views never offer reorder on a partial/non-pending dataset.
            type("search", "sintético uno")
            openTaskMenu("reorder-b-1")
            compose.onNodeWithTag("move-up-reorder-b-1").assertDoesNotExist()
            compose.onNodeWithTag("move-down-reorder-b-1").assertDoesNotExist()
            closeMenu()
            click("clear-search")
            waitImeHidden(scenario)
            click("completed")
            openTaskMenu("reorder-b-done")
            compose.onNodeWithTag("move-up-reorder-b-done").assertDoesNotExist()
            compose.onNodeWithTag("move-down-reorder-b-done").assertDoesNotExist()
            closeMenu()
            click("pending")
            click("order-mode")
            openTaskMenu("reorder-b-1")
            compose.onNode(hasTestTag("move-up-reorder-b-1") and hasContentDescription("Subir: Orden sintético uno")).assertIsEnabled()
            click("move-up-reorder-b-1")
            compose.waitUntil(20000) { pendingIds() == listOf("fixture-foreign", "reorder-b-1", "reorder-b-2", "reorder-b-3") }
            ready()
            click("move-down-fixture-foreign")
            compose.waitUntil(20000) { pendingIds() == finalOrder }
            ready()
            waitImeHidden(scenario)
            val after = list().associateBy { it.id }
            finalOrder.forEachIndexed { index, id ->
                assertEquals(index.toDouble(), (after.getValue(id).get("order") as Number).toDouble(), 0.0)
            }
            assertEquals(original.getValue("reorder-b-done").data, after.getValue("reorder-b-done").data)
            for (id in finalOrder) {
                assertEquals(original.getValue(id).data?.filterKeys { it != "order" }, after.getValue(id).data?.filterKeys { it != "order" })
            }
            assertEquals("reorder-preserve", after.getValue("reorder-b-2").getString("extensionMarker"))
            assertEquals(beforeHistory, clients.db.collection("history").whereEqualTo("userId", owner).get(Source.SERVER).confirmed().size())
            scenario.recreate()
            ready()
            assertEquals(finalOrder, pendingIds())
            openTaskMenu("reorder-b-1")
            compose.onNodeWithTag("move-up-reorder-b-1").assertIsNotEnabled()
            closeMenu()
            compose.waitForIdle()
            waitImeHidden(scenario)
            InstrumentationRegistry.getInstrumentation().waitForIdleSync()
            val evidence = File(context.getExternalFilesDir(null), "evidence").apply { mkdirs() }
            val bitmap = checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
            File(evidence, "firebase-native-order.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
            click("sign-out")
        }

        // Exercise the very same preparation/transaction path with deterministic out-of-band changes.
        clients.session.login("B")
        val gate = SessionGate()
        val ticket = checkNotNull(gate.change(clients.session.current()))
        val adapter = FirebaseTaskAdapter(clients.auth, clients.db, gate, clients.writes) { clients.session.current() }
        val snapshot = OrderSnapshot.capture(adapter.list(ticket), ticket.uid)
        val plan = PendingOrderPlan.move(snapshot, snapshot.pendingIds, "reorder-b-3", -1, "")
        val last = clients.db.collection("tasks").document("reorder-b-3")
        val done = clients.db.collection("tasks").document("reorder-b-done")
        val appended = clients.db.collection("tasks").document("reorder-b-late")
        var appendCreated = false
        try {
            // Membership changes known before the transaction abort before enqueuing any write.
            last.update("order", 50L).confirmed()
            try {
                adapter.reorder(ticket, plan)
                fail("Stale order accepted")
            } catch (_: OrderConflictException) { }
            assertFalse(adapter.hasRecovery(ticket))
            assertEquals(50L, last.get(Source.SERVER).confirmed().getLong("order"))
            assertEquals(2L, clients.db.collection("tasks").document("reorder-b-2").get(Source.SERVER).confirmed().getLong("order"))
            last.update("order", 3L).confirmed()

            // Reopen a known completed task AFTER successful full-list preflight, BEFORE transaction.
            // This is a real SDK transaction race, not just a pure comparison.
            val prepared = adapter.prepareReorder(ticket, plan)
            done.update("completed", false).confirmed()
            try {
                prepared()
                fail("Prepared order ignored reopened task")
            } catch (_: Exception) { }
            assertTrue(adapter.hasRecovery(ticket))
            adapter.list(ticket)
            assertFalse(adapter.recover(ticket))
            assertEquals(false, done.get(Source.SERVER).confirmed().getBoolean("completed"))
            assertEquals(3L, last.get(Source.SERVER).confirmed().getLong("order"))
            assertEquals(2L, clients.db.collection("tasks").document("reorder-b-2").get(Source.SERVER).confirmed().getLong("order"))
            done.update("completed", true).confirmed()
            try {
                prepared()
                fail("Prepared mutation replayed")
            } catch (_: IllegalStateException) { }
            assertFalse(adapter.hasRecovery(ticket))

            // A new compatible append appearing after preflight is outside the transaction's known
            // read set. It must remain untouched, and the confirmed read-back must still match.
            val appendPrepared = adapter.prepareReorder(ticket, plan)
            appended.set(mapOf(
                "text" to "Alta concurrente sintética", "userId" to ticket.uid, "completed" to false,
                "order" to 1000L, "timestamp" to com.google.firebase.firestore.FieldValue.serverTimestamp(),
                "dueDate" to null, "priority" to "none",
            )).confirmed()
            appendCreated = true
            appendPrepared()
            val withAppend = adapter.list(ticket)
            assertTrue(plan.matchesApplied(withAppend))
            assertEquals(1000L, appended.get(Source.SERVER).confirmed().getLong("order"))
            assertTrue(adapter.recover(ticket))
            // Reverse the movement through the same adapter, now including the full appended list.
            val withAppendSnapshot = OrderSnapshot.capture(withAppend, ticket.uid)
            val inverse = PendingOrderPlan.move(withAppendSnapshot, withAppendSnapshot.pendingIds, "reorder-b-3", 1, "")
            adapter.reorder(ticket, inverse)
            assertTrue(inverse.matchesApplied(adapter.list(ticket)))
            assertTrue(adapter.recover(ticket))
            appended.delete().confirmed()
            appendCreated = false
            assertEquals(finalOrder, OrderSnapshot.capture(adapter.list(ticket), ticket.uid).pendingIds)

            // The prepared intent remains bound to the original authenticated session generation.
            val stale = adapter.prepareReorder(ticket, plan)
            clients.signOutAccepted()
            clients.session.login("A")
            val foreignTicket = checkNotNull(gate.change(clients.session.current()))
            try { adapter.reorder(foreignTicket, plan); fail("Foreign owner plan accepted") }
            catch (_: IllegalArgumentException) { }
            try { stale(); fail("Prepared old-session reorder accepted") }
            catch (_: IllegalStateException) { }
            clients.signOutAccepted()
            clients.session.login("B")
            val newTicket = checkNotNull(gate.change(clients.session.current()))
            assertEquals(finalOrder, OrderSnapshot.capture(adapter.list(newTicket), newTicket.uid).pendingIds)
        } finally {
            if (clients.auth.currentUser?.uid == ticket.uid) {
                if (appendCreated) appended.delete().confirmed()
                last.update("order", 3L).confirmed()
                done.update("completed", true).confirmed()
                clients.writes.recover(clients.writes.beginRead(ticket.uid))
            }
            clients.signOutAccepted()
        }
    }

    @Test fun sdkRulesRejectForeignOwnersAndFieldScopedEditsPreserveTimestampAndExtensions(): Unit = runBlocking {
        val clients = EmulatorBackend.get(context)
        clients.signOutAccepted()
        clients.session.login("A")
        val gate = SessionGate()
        val ticket = checkNotNull(gate.change(clients.session.current()))
        val adapter = FirebaseTaskAdapter(clients.auth, clients.db, gate, clients.writes) { clients.session.current() }
        try {
            // Raw SDK UID is real and matches the gate, but an unaccepted identity must still fail closed.
            val unaccepted = FirebaseTaskAdapter(clients.auth, clients.db, gate, clients.writes) { null }
            try { unaccepted.list(ticket); fail("Raw SDK identity bypassed acceptance") }
            catch (_: IllegalStateException) { }
            try {
                clients.db.collection("tasks").document("fixture-foreign").get(Source.SERVER).confirmed()
                fail("Foreign read must be denied by local rules")
            } catch (denied: com.google.firebase.firestore.FirebaseFirestoreException) {
                assertEquals(com.google.firebase.firestore.FirebaseFirestoreException.Code.PERMISSION_DENIED, denied.code)
            }
            try {
                clients.db.collection("tasks").document("fixture-foreign").update("text", "Forbidden foreign edit").confirmed()
                fail("Foreign update must be denied by local rules")
            } catch (denied: com.google.firebase.firestore.FirebaseFirestoreException) {
                assertEquals(com.google.firebase.firestore.FirebaseFirestoreException.Code.PERMISSION_DENIED, denied.code)
            }
            // Owner-only rules intentionally reveal nothing about a not-yet-created document.
            // Native create must therefore write atomically without reading that missing path first.
            try {
                clients.db.collection("tasks").document("never-created-owner-only").get(Source.SERVER).confirmed()
                fail("Missing-document read must not bypass owner-only rules")
            } catch (denied: com.google.firebase.firestore.FirebaseFirestoreException) {
                assertEquals(com.google.firebase.firestore.FirebaseFirestoreException.Code.PERMISSION_DENIED, denied.code)
            }
            val before = clients.db.collection("tasks").document("fixture-7").get(Source.SERVER).confirmed()
            adapter.edit(ticket, "fixture-7", "<b>Texto literal</b>", TaskInstant(1798758900, 0))
            adapter.list(ticket); assertTrue(adapter.recover(ticket))
            adapter.setCompleted(ticket, "fixture-7", true)
            adapter.list(ticket); assertTrue(adapter.recover(ticket))
            adapter.setCompleted(ticket, "fixture-7", false)
            adapter.list(ticket); assertTrue(adapter.recover(ticket))
            val after = clients.db.collection("tasks").document("fixture-7").get(Source.SERVER).confirmed()
            assertEquals(before.getTimestamp("timestamp"), after.getTimestamp("timestamp"))
            assertEquals("preserve-me", after.getString("extensionMarker"))
            assertEquals(1798758900L, after.getTimestamp("dueDate")?.seconds)
            clients.signOutAccepted()
            gate.change(null)
            try {
                adapter.list(ticket)
                fail("Stale ticket accepted")
            } catch (_: IllegalStateException) { /* fenced before query */ }
        } finally { clients.signOutAccepted() }
    }
    @Test fun unavailableServerIsNotShownAsAnEmptySuccessfulList(): Unit = runBlocking {
        val clients = EmulatorBackend.get(context)
        clients.signOutAccepted()
        clients.session.login("A")
        clients.db.disableNetwork().confirmed()
        try {
            ActivityScenario.launch(EmulatorActivity::class.java).use {
                waitFor(hasTestTag("error"))
                compose.onNodeWithTag("empty").assertDoesNotExist()
                compose.onNodeWithTag("add-task").assertIsNotEnabled()
                clients.db.enableNetwork().confirmed()
                click("retry")
                ready()
            }
        } finally {
            clients.db.enableNetwork().confirmed()
            clients.signOutAccepted()
        }
    }
    @Test fun nativeCalendarUsesRealConfirmedTasksAndRetainsTheExactMonthOffline(): Unit = runBlocking {
        val clients = EmulatorBackend.get(context)
        clients.signOutAccepted()
        var originalText: String? = null
        try {
            ActivityScenario.launch(EmulatorActivity::class.java).use {
                login("A")
                val original = list().single { it.id == "fixture-2" }
                originalText = checkNotNull(original.getString("text"))
                val due = checkNotNull(original.getTimestamp("dueDate"))
                val localDay = TaskInstant(due.seconds, due.nanoseconds).localDate(ZoneId.systemDefault())
                val month = YearMonth.from(localDay)
                val owner = checkNotNull(clients.session.current()).uid
                val tasksBefore = list().associate { it.id to it.data }
                val historyBefore = clients.db.collection("history").whereEqualTo("userId", owner).get(Source.SERVER).confirmed().size()
                click("view-mode"); click("view-calendar")
                waitFor(hasTestTag("calendar-title"))
                compose.onNodeWithTag("gravity-focus").assertDoesNotExist()
                click("calendar-month"); click("calendar-jump-" + month)
                scroll(hasTestTag("calendar-day-" + localDay))
                compose.onNodeWithTag("calendar-day-" + localDay).assertIsDisplayed()
                scroll(hasTestTag("task-fixture-2"))
                compose.onAllNodesWithTag("task-fixture-2").assertCountEquals(1)
                click("calendar-next"); click("calendar-previous"); click("calendar-undated"); click("calendar-undated")
                assertEquals(tasksBefore, list().associate { it.id to it.data })
                assertEquals(historyBefore, clients.db.collection("history").whereEqualTo("userId", owner).get(Source.SERVER).confirmed().size())
                clients.db.disableNetwork().confirmed()
                waitFor(hasTestTag("tasks-stale"))
                click("retry")
                waitFor(hasTestTag("error")); waitFor(hasTestTag("last-confirmed"))
                scroll(hasTestTag("task-fixture-2"))
                compose.onAllNodesWithTag("task-fixture-2").assertCountEquals(1)
                compose.onNodeWithTag("task-menu-fixture-2").assertIsNotEnabled()
                compose.onNodeWithTag("calendar-empty").assertDoesNotExist()
                compose.onNodeWithTag("gravity-focus").assertDoesNotExist()
                captureEvidence("firebase-calendar-stale.png")
                clients.db.enableNetwork().confirmed(); click("retry"); ready()
                scroll(hasTestTag("calendar-month"))
                compose.onNodeWithTag("calendar-month").assertTextContains(month.format(java.time.format.DateTimeFormatter.ofPattern("LLLL uuuu", Locale.forLanguageTag("es-ES"))), substring = true)
                click("edit-fixture-2")
                type("draft", "Calendario SDK literal <b>sin cambiar fecha</b>")
                click("save"); ready()
                val changed = list().single { it.id == "fixture-2" }
                assertEquals("Calendario SDK literal <b>sin cambiar fecha</b>", changed.getString("text"))
                assertEquals(due, changed.getTimestamp("dueDate"))
                click("edit-fixture-2"); type("draft", checkNotNull(originalText)); click("save"); ready()
                assertEquals(tasksBefore, list().associate { it.id to it.data })
                val evidence = File(context.getExternalFilesDir(null), "evidence").apply { mkdirs() }
                File(evidence, "firebase-calendar-contract.json").writeText(
                    """{"actualSdkMonthProjection":true,"pastImportedVisible":true,"localDayExact":true,"navigationWritesZero":true,"historicalMonthRetainedOffline":true,"readOnlyOffline":true,"explicitServerRetry":true,"sameMonthRecovered":true,"sharedEditorPreservesDueNanos":true,"taskDataRestored":true,"productionData":false}""")
            }
        } finally {
            clients.db.enableNetwork().confirmed()
            // Restore only this exact synthetic fixture text if an assertion interrupted editing.
            originalText?.let { value ->
                val row = clients.db.collection("tasks").document("fixture-2").get(Source.SERVER).confirmed()
                if (row.exists() && row.getString("userId") == clients.auth.currentUser?.uid && row.getString("text") != value)
                    row.reference.update("text", value).confirmed()
            }
            clients.signOutAccepted()
        }
    }

    @Test fun realAcknowledgedWriteReadFailureRetainsOnlyPriorProjectionUntilExplicitServerRecovery(): Unit = runBlocking {
        val clients = EmulatorBackend.get(context)
        clients.signOutAccepted(); clients.session.login("A")
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val store = ViewModelStore()
        lateinit var model: TaskifyViewModel
        val created = java.util.concurrent.atomic.AtomicReference<String?>(null)
        val writeCount = java.util.concurrent.atomic.AtomicInteger()
        val marker = "Una sola creación de continuidad SDK"
        val ownerUid = checkNotNull(clients.session.current()).uid
        var historyBefore = emptySet<String>()
        var assertionFailure: Throwable? = null
        try {
            instrumentation.runOnMainSync {
                model = ViewModelProvider.create(store,
                    viewModelFactory {
                        initializer {
                            TaskifyViewModel(ClientProfile.EMULATOR) { gate ->
                                val original = clients.client(gate)
                                val real = original.tasks
                                val controlled = object : ClientTaskRepository by real {
                                    override suspend fun create(ticket: SessionTicket, text: String, due: TaskInstant?): String {
                                        writeCount.incrementAndGet()
                                        val id = real.create(ticket, text, due)
                                        created.set(id)
                                        // Commit genuinely completed, then the actual SDK SERVER
                                        // read fails offline. No fake success, exception or cache read.
                                        clients.db.disableNetwork().confirmed()
                                        return id
                                    }
                                }
                                original.copy(tasks = controlled)
                            }
                        }
                    })[TaskifyViewModel::class]
            }
            compose.waitUntil(20_000) { model.state.value.loaded }
            historyBefore = clients.db.collection("history").whereEqualTo("userId", ownerUid)
                .whereEqualTo("taskText", marker).get(Source.SERVER).confirmed().documents.map { it.id }.toSet()
            compose.waitUntil(20_000) { model.state.value.loaded && !model.state.value.tasksStale }
            lateinit var before: List<TaskRecord>
            lateinit var stamp: Instant
            instrumentation.runOnMainSync {
                // Capture the exact accepted projection at admission. A legitimate
                // fresh watch may update its timestamp during the prior SDK query.
                val accepted = model.state.value
                assertTrue(accepted.loaded && !accepted.tasksStale)
                before = accepted.tasks.toList(); stamp = checkNotNull(accepted.lastConfirmedAt)
                model.create(marker, "")
                assertTrue(model.state.value.saving)
            }
            compose.waitUntil(25_000) { model.state.value.error == es.codeoverdose.taskify.client.R.string.save_error }
            assertEquals(before, model.state.value.tasks)
            assertEquals(stamp, model.state.value.lastConfirmedAt)
            assertFalse(model.state.value.loaded); assertTrue(model.state.value.tasksStale)
            assertEquals(0L, model.state.value.formReset); assertNull(model.state.value.feedback)
            assertEquals(1, writeCount.get())
            instrumentation.runOnMainSync { model.create(marker, ""); model.reload() }
            compose.waitUntil(25_000) { !model.state.value.loading }
            assertEquals(1, writeCount.get()); assertEquals(before, model.state.value.tasks)
            clients.db.enableNetwork().confirmed()
            instrumentation.runOnMainSync { model.reload() }
            compose.waitUntil(20_000) { model.state.value.loaded && !model.state.value.tasksStale }
            assertEquals(1, writeCount.get()); assertEquals(1L, model.state.value.formReset)
            assertNull(model.state.value.feedback)
            assertEquals(1, model.state.value.tasks.count { it.id == created.get() && it.text == marker })
            val historyAfter = clients.db.collection("history").whereEqualTo("userId", checkNotNull(model.state.value.uid))
                .whereEqualTo("taskText", marker).get(Source.SERVER).confirmed()
            assertEquals(historyBefore.size + 1, historyAfter.size())
            val evidence = File(context.getExternalFilesDir(null), "evidence").apply { mkdirs() }
            File(evidence, "firebase-read-continuity-contract.json").writeText(
                """{"realSdkCommit":true,"actualServerReadFailedOffline":true,"priorProjectionRetained":true,"readOnlyUntilServer":true,"noReplay":true,"oneCreateOneHistory":true,"explicitRecovery":true,"durableOffline":false}""")
        } catch (failure: Throwable) {
            assertionFailure = failure
            throw failure
        } finally {
            try {
                clients.db.enableNetwork().confirmed()
                // Remove only this synthetic task, even if an assertion fails,
                // so the seven-record SDK/Web journey stays isolated. Owned
                // audit history is intentionally append-only under unchanged
                // rules; keep its verified single create entry until emulator teardown.
                created.get()?.let { id -> clients.db.collection("tasks").document(id).delete().confirmed() }
            } catch (cleanupFailure: Throwable) {
                val original = assertionFailure
                if (original != null) original.addSuppressed(cleanupFailure) else throw cleanupFailure
            } finally {
                instrumentation.runOnMainSync { store.clear() }
                clients.signOutAccepted()
            }
        }
    }
    // The SDK token implementation requires Android's real main Looper.
    @Test fun rawSdkSignInCannotEstablishAnAcceptedSessionAndSameUidGetsFreshLease(): Unit = runBlocking {
        val clients = EmulatorBackend.get(context)
        clients.signOutAccepted()
        // Deliberate synthetic bypass of the gateway; raw SDK auth alone must never become accepted.
        clients.auth.signInWithEmailAndPassword(EmulatorBackend.email("A"), EmulatorBackend.TEST_PASSWORD).confirmed()
        compose.waitUntil(20000) { clients.auth.currentUser == null && clients.session.current() == null }
        val first = clients.session.login("A")
        val gate = SessionGate()
        val ticket = checkNotNull(gate.change(first))
        clients.signOutAccepted()
        val replacement = clients.session.login("A")
        try {
            assertEquals(first.uid, replacement.uid)
            assertNotEquals(first.lease, replacement.lease)
            assertFalse(gate.accepts(ticket, replacement))
            val claimed = checkNotNull(clients.session.claim())
            assertEquals(replacement.uid, claimed.uid)
            assertNotEquals(replacement.lease, claimed.lease)
            clients.session.signOut(replacement) // obsolete view cannot revoke the claimed identity
            assertEquals(claimed, clients.session.current())
            assertEquals(claimed.uid, clients.auth.currentUser?.uid)
            val adapter = FirebaseTaskAdapter(clients.auth, clients.db, gate, clients.writes) { clients.session.current() }
            try { adapter.list(ticket); fail("Same UID, different accepted lease reused the old ticket") }
            catch (_: IllegalStateException) { }
        } finally { clients.signOutAccepted() }
    }
    @Test fun sdkCancellationIsAnOperationFailureNotLifecycleCancellation(): Unit = runBlocking {
        val token = CancellationTokenSource()
        val source = TaskCompletionSource<String>(token.token)
        token.cancel()
        try { source.task.confirmed(1000); fail("Expected SDK cancellation") }
        catch (_: SdkTaskCancelledException) { }
    }
    @Test fun pendingWriteIsSharedAcrossReplacementAdaptersWithinTheProcess(): Unit = runBlocking {
        val clients = EmulatorBackend.get(context)
        clients.signOutAccepted()
        clients.session.login("A")
        val uid = checkNotNull(clients.auth.currentUser?.uid)
        val gate = SessionGate()
        val ticket = checkNotNull(gate.change(clients.session.current()))
        val original = FirebaseTaskAdapter(clients.auth, clients.db, gate, clients.writes) { clients.session.current() }
        val replacement = FirebaseTaskAdapter(clients.auth, clients.db, gate, clients.writes) { clients.session.current() }
        val pending = com.google.android.gms.tasks.TaskCompletionSource<String>()
        clients.writes.start(uid) { pending.task }
        try {
            assertTrue(original.hasRecovery(ticket))
            assertTrue(replacement.hasRecovery(ticket))
            try { replacement.list(ticket); fail("Replacement adapter lost pending write fence") }
            catch (_: WriteStillPendingException) { }
            pending.setResult("synthetic late acknowledgement")
            original.list(ticket)
            assertThrows(WriteStillPendingException::class.java) {
                clients.writes.start(uid) { TaskCompletionSource<String>().task }
            }
            replacement.list(ticket)
            assertTrue(replacement.recover(ticket))
            assertFalse(original.hasRecovery(ticket))
            val another = TaskCompletionSource<String>()
            clients.writes.start(uid) { another.task }
            another.setResult("synthetic separate acknowledgement")
            assertThrows(WriteStillPendingException::class.java) { original.recover(ticket) }
            assertTrue(replacement.hasRecovery(ticket))
            replacement.list(ticket)
            assertTrue(replacement.recover(ticket))
            // A new ViewModel has no captured mutation intent, even if the process-retained SDK
            // write succeeded. Reconcile actual server state without a current-order confirmation.
            val unknown = com.google.android.gms.tasks.TaskCompletionSource<String>()
            clients.writes.start(uid) { unknown.task }
            unknown.setResult("retained successful SDK result")
            ActivityScenario.launch(EmulatorActivity::class.java).use {
                ready()
                waitVisible("error")
                compose.onNodeWithText("Se ha leído el estado actual del servidor. No se puede verificar la intención de una operación de la sesión anterior.").assertIsDisplayed()
                compose.onNodeWithTag("confirmed").assertDoesNotExist()
                compose.onNodeWithTag("personality-feedback").assertDoesNotExist()
                assertFalse(clients.writes.hasRecovery(uid))
            }
        } finally {
            if (!pending.task.isComplete) pending.setException(IllegalStateException("synthetic cleanup"))
            clients.writes.recover(clients.writes.beginRead(uid))
            clients.signOutAccepted()
        }
    }
}
