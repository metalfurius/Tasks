package es.codeoverdose.taskify.personal

import android.content.Context
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ApplicationProvider
import es.codeoverdose.taskify.client.*
import es.codeoverdose.taskify.demo.MAX_DEMO_TASKS
import es.codeoverdose.taskify.demo.TaskInstant
import es.codeoverdose.taskify.demo.TaskRecord
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Actual personal Compose calendar, controlled display clock, synthetic established
 * leases and in-memory repository. No actual account, Firebase, clock or zone change. */
@OptIn(ExperimentalTestApi::class)
class PersonalCalendarJourneyTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val owner = ClientIdentity("synthetic-calendar-owner", PERSONAL_GOOGLE_KEY, 1)
    private val start = TaskCalendarClock(Instant.parse("2026-12-31T20:00:00Z"), ZoneOffset.UTC)
    private val fractional = TaskInstant(946728000L, 123456789) // Imported, long overdue.
    private val literal = "Preparar A+B <b>literal</b>"

    private fun due(value: String): TaskInstant = Instant.parse(value).let { TaskInstant(it.epochSecond, it.nano) }
    private fun task(id: String, text: String, date: TaskInstant?, order: Double,
        identity: ClientIdentity = owner, completed: Boolean = false) =
        TaskRecord(id, text, completed, identity.uid, order, TaskInstant(1, 0), date)

    private fun fixture() = listOf(
        task("imported", "Fecha importada", fractional, 0.0),
        task("undated", "Anotar A+B sin fecha", null, 1.0),
        task("midnight", literal, due("2026-12-31T23:59:59.999999999Z"), 2.0),
        task("second", "Revisar Task0s", due("2026-12-31T21:00:00Z"), 3.0),
        task("january", "A+B enero", due("2027-01-01T00:00:00Z"), 4.0),
        task("regex", "AAAB no coincide", due("2026-12-30T12:00:00Z"), 5.0),
        task("completed", "A+B terminada", due("2026-12-31T15:00:00Z"), 6.0, completed = true),
    )

    private class Session(initial: ClientIdentity, private val next: ClientIdentity? = null) : ClientSession {
        private var identity: ClientIdentity? = initial
        private val listeners = mutableListOf<(ClientIdentity?) -> Unit>()
        override fun current() = identity
        override fun claim() = identity
        override fun observe(changed: (ClientIdentity?) -> Unit): ClientSubscription {
            listeners += changed; changed(identity)
            return ClientSubscription { listeners.remove(changed) }
        }
        override fun authStatus() = ClientAuthStatus(if (identity == null) ClientAuthPhase.READY else ClientAuthPhase.SIGNED_IN)
        override suspend fun login(key: String): ClientIdentity {
            val accepted = checkNotNull(next)
            check(key == accepted.loginKey)
            identity = accepted
            listeners.toList().forEach { it(accepted) }
            return accepted
        }
        override fun signOut(expected: ClientIdentity) {
            if (identity == expected) lose()
        }
        fun lose() { identity = null; listeners.toList().forEach { it(null) } }
    }

    private class Rows(private val identity: ClientIdentity, initial: List<TaskRecord>) : ClientTaskRepository {
        var records = initial
        var fail = false
        var writes = 0
        var dateWrites = 0
        var lastEditChangeDue: Boolean? = null
        private var current: ((List<TaskRecord>?, Exception?, Boolean) -> Unit)? = null
        var late: ((List<TaskRecord>?, Exception?, Boolean) -> Unit)? = null
            private set
        private fun admit(ticket: SessionTicket) {
            check(ticket.uid == identity.uid && ticket.lease == identity.lease)
        }
        fun error() { checkNotNull(current)(null, IllegalStateException("Synthetic read failure"), false) }
        fun staleThenFresh() {
            val watcher = checkNotNull(current)
            watcher(records, null, true); watcher(records, null, false)
        }
        override fun hasRecovery(ticket: SessionTicket): Boolean { admit(ticket); return false }
        override fun recover(ticket: SessionTicket): Boolean { admit(ticket); return false }
        override suspend fun list(ticket: SessionTicket): List<TaskRecord> {
            admit(ticket)
            if (fail) kotlin.error("Synthetic server unavailable")
            return records
        }
        override fun watch(ticket: SessionTicket, changed: (List<TaskRecord>?, Exception?, Boolean) -> Unit): ClientSubscription {
            admit(ticket); current = changed; late = changed
            return ClientSubscription { if (current === changed) current = null }
        }
        private val historyStamp = TaskInstant.now()
        override suspend fun listHistory(ticket: SessionTicket, cutoff: TaskInstant): List<HistoryRecord> {
            admit(ticket)
            return listOf(HistoryRecord("fixture", identity.uid, "Task edited", "Historial sintético independiente", historyStamp))
        }
        override fun watchHistory(ticket: SessionTicket, cutoff: TaskInstant, changed: (List<HistoryRecord>?, Exception?, Boolean) -> Unit): ClientSubscription {
            admit(ticket); return ClientSubscription {}
        }
        private fun singleHistory(ticket: SessionTicket, window: HistoryWindow, after: HistoryCursor?, limit: Int): HistorySegment {
            admit(ticket); check(after == null && validHistorySegmentLimit(limit))
            val rows = listOf(HistoryRecord("fixture", identity.uid, "Task edited", "Historial sintético independiente", historyStamp))
            return HistorySegment(rows, false, null)
        }
        override suspend fun readHistorySegment(ticket: SessionTicket, window: HistoryWindow, after: HistoryCursor?, limit: Int) = singleHistory(ticket, window, after, limit)
        override fun watchHistorySegment(ticket: SessionTicket, window: HistoryWindow, after: HistoryCursor?, limit: Int,
            changed: (HistorySegment?, Exception?, Boolean) -> Unit): ClientSubscription {
            changed(singleHistory(ticket, window, after, limit), null, false); return ClientSubscription {}
        }
        override suspend fun create(ticket: SessionTicket, text: String, due: TaskInstant?): String {
            admit(ticket); writes++; kotlin.error("No create planned")
        }
        override suspend fun edit(ticket: SessionTicket, id: String, text: String, due: TaskInstant?, changeDue: Boolean) {
            admit(ticket); writes++; lastEditChangeDue = changeDue
            if (changeDue) dateWrites++
            check(records.count { it.id == id } == 1)
            records = records.map { if (it.id == id) it.copy(text = text.trim(), dueDate = if (changeDue) due else it.dueDate) else it }
        }
        override suspend fun setCompleted(ticket: SessionTicket, id: String, completed: Boolean) {
            admit(ticket); writes++
            records = records.map { if (it.id == id) it.copy(completed = completed) else it }
        }
        override suspend fun reorder(ticket: SessionTicket, plan: PendingOrderPlan) {
            admit(ticket); writes++; kotlin.error("No implicit ordering")
        }
        override suspend fun delete(ticket: SessionTicket, id: String) {
            admit(ticket); writes++; records = records.filterNot { it.id == id }
        }
    }

    private class Haptics : HapticFeedback {
        val confirms = AtomicInteger()
        override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
            if (hapticFeedbackType == HapticFeedbackType.Confirm) confirms.incrementAndGet()
        }
    }

    private fun makeModel(store: ViewModelStore, session: Session, rows: Rows): TaskifyViewModel =
        ViewModelProvider.create(store, viewModelFactory {
            initializer { TaskifyViewModel(ClientProfile.PERSONAL_FIXTURE,
                existingBackendFactory = { ClientBackend(session, rows) }) { error("No cold connection") } }
        })[TaskifyViewModel::class]

    private fun wait(tag: String) = compose.waitUntil(20_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    private fun ready(model: TaskifyViewModel) = compose.waitUntil(20_000) {
        model.state.value.loaded && !model.state.value.tasksStale &&
            compose.onAllNodes(hasTestTag("add-task") and isEnabled()).fetchSemanticsNodes().isNotEmpty() &&
            compose.onAllNodesWithTag("editor-sheet").fetchSemanticsNodes().isEmpty()
    }
    private fun node(tag: String) = compose.onNodeWithTag(tag)
    private fun scroll(tag: String): SemanticsNodeInteraction {
        node("firebase-list").performScrollToNode(hasTestTag(tag))
        return node(tag).assertIsDisplayed()
    }
    private fun view(tag: String, compact: Boolean = false) {
        (if (compact) scroll("view-mode") else node("view-mode")).performClick()
        node(tag).assertIsDisplayed().performClick()
    }
    private fun calendar(compact: Boolean = false) {
        view("view-calendar", compact)
        scroll("calendar-title").assertTextEquals("Calendario · Agenda")
        node("gravity-focus").assertDoesNotExist()
    }
    private fun month(name: String) = scroll("calendar-month").assertTextEquals(name)
    private fun row(id: String) {
        scroll("task-" + id)
        compose.onAllNodesWithTag("task-" + id).assertCountEquals(1)
    }
    private fun jump(id: String) {
        scroll("calendar-month").performClick()
        node("calendar-jump-" + id).assertIsDisplayed().performClick()
    }
    private fun capture(name: String) {
        compose.waitForIdle()
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        File(evidence(), name).outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        bitmap.recycle()
    }
    private fun evidence() = File(context.getExternalFilesDir(null), "evidence").apply { mkdirs() }
    private fun proof(name: String, json: String) = File(evidence(), name).writeText(json)

    @Test fun monthlyAgendaLiteralSearchStatusHistoryAndThemesArePureAndMonthRestores() {
        val originalTheme = TaskThemePreferences.read(context)
        val originalTouch = TaskThemePreferences.touchFeedback(context)
        TaskThemePreferences.write(context, TaskTheme.DARK)
        TaskThemePreferences.writeTouchFeedback(context, true)
        val store = ViewModelStore(); val rows = Rows(owner, fixture()); val haptic = Haptics()
        lateinit var model: TaskifyViewModel
        compose.runOnUiThread { model = makeModel(store, Session(owner), rows) }
        try {
            val restore = StateRestorationTester(compose)
            restore.setContent { CompositionLocalProvider(LocalHapticFeedback provides haptic) {
                TaskifyApp(model, calendarTime = { start })
            } }
            ready(model)
            val before = model.state.value.tasks.toList()
            calendar()
            month("diciembre 2026")
            scroll("result-count").assertTextEquals("3 tareas en este mes")
            for (id in listOf("regex", "second", "midnight")) row(id)
            scroll("calendar-day-2026-12-31")
            scroll("calendar-month")
            for (theme in listOf(TaskTheme.DARK, TaskTheme.LIGHT, TaskTheme.SEPIA, TaskTheme.MIDNIGHT)) {
                if (theme != TaskTheme.DARK) {
                    node("account-menu").performClick(); node("appearance-settings").performClick()
                    node("theme-" + theme.id).performScrollTo().performClick()
                }
                node("visual-theme-" + theme.id).assertExists()
                scroll("calendar-title")
                node("gravity-focus").assertDoesNotExist()
                capture("calendar-agenda-" + theme.id + ".png")
            }
            scroll("calendar-next").performClick()
            month("enero 2027"); row("january")
            restore.emulateSavedInstanceStateRestore()
            month("enero 2027"); row("january")
            scroll("calendar-next").performClick()
            month("febrero 2027")
            scroll("calendar-empty").assertTextContains("Las de otros meses siguen en Lista.", substring = true)
            scroll("calendar-undated").performClick()
            scroll("calendar-scope").assertTextContains("Todas las tareas sin fecha", substring = true)
            row("undated")
            scroll("calendar-today").performClick(); month("diciembre 2026")
            node("toggle-search").performClick()
            scroll("search").performTextInput("a+b")
            node("search").performImeAction()
            scroll("result-count").assertTextEquals("1 tarea en este mes")
            row("midnight")
            compose.onNodeWithText(literal).assertIsDisplayed()
            node("task-regex").assertDoesNotExist()
            node("completed").performClick()
            row("completed")
            node("task-midnight").assertDoesNotExist()
            node("pending").performClick()
            scroll("calendar-next").performClick(); month("enero 2027"); row("january")
            scroll("calendar-next").performClick()
            scroll("calendar-empty").assertTextContains("Busca en Lista para ver todos los meses.", substring = true)
            view("view-list")
            scroll("result-count").assertTextEquals("3 tareas")
            for (id in listOf("undated", "midnight", "january")) row(id)
            scroll("clear-search").performClick()
            calendar(); jump("2000-01"); row("imported")
            node("history").performClick()
            scroll("history-fixture")
            node("calendar-title").assertDoesNotExist()
            node("pending").performClick()
            month("enero 2000")
            assertEquals(before, model.state.value.tasks)
            assertNull(model.state.value.feedback)
            node("personality-feedback").assertDoesNotExist()
            assertEquals(0, rows.writes); assertEquals(0, haptic.confirms.get())
            proof("calendar-contract.json", """{"fourThemes":true,"monthAgenda":true,"allCanonicalRowsReachable":true,"literalSearch":true,"status":true,"undatedAll":true,"listGlobal":true,"historyIndependent":true,"sameLeaseRestoration":true,"navigationWrites":0,"navigationHaptic":0,"productionData":false}""")
        } finally {
            compose.runOnUiThread { store.clear() }
            TaskThemePreferences.write(context, originalTheme)
            TaskThemePreferences.writeTouchFeedback(context, originalTouch)
        }
    }

    @Test fun compactCalendarControlsHaveFullTargetsAndResumeClockRefreshesTodayWithoutWriting() {
        val original = TaskThemePreferences.read(context)
        TaskThemePreferences.write(context, TaskTheme.DARK)
        val store = ViewModelStore(); val rows = Rows(owner, fixture())
        lateinit var model: TaskifyViewModel
        compose.runOnUiThread { model = makeModel(store, Session(owner), rows) }
        var clock = start
        var density = 1f
        try {
            compose.setContent {
                DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(DpSize(320.dp, 640.dp)) then
                    DeviceConfigurationOverride.FontScale(1.5f)) {
                    val actual = LocalDensity.current.density
                    SideEffect { density = actual }
                    TaskifyApp(model, calendarTime = { clock })
                }
            }
            ready(model)
            fun target(target: SemanticsNodeInteraction) {
                val n = target.assertIsDisplayed().fetchSemanticsNode()
                assertTrue("Full 48dp target: " + n.config,
                    n.boundsInRoot.width >= 48 * density - 1 && n.boundsInRoot.height >= 48 * density - 1)
            }
            target(scroll("view-mode")); node("view-mode").performClick()
            for (tag in listOf("view-calendar", "view-list", "order-mode")) target(node(tag))
            node("view-calendar").performClick()
            for (tag in listOf("calendar-previous", "calendar-next", "calendar-month", "calendar-today", "calendar-undated"))
                target(scroll(tag))
            month("diciembre 2026")
            scroll("calendar-title")
            capture("calendar-320-font.png")
            compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
            compose.activityRule.scenario.onActivity {
                clock = TaskCalendarClock(Instant.parse("2026-12-31T20:15:00Z"), ZoneId.of("Asia/Tokyo"))
            }
            compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            scroll("calendar-scope").assertTextContains("Asia/Tokyo", substring = true)
            scroll("calendar-today").performClick()
            month("enero 2027")
            scroll("calendar-day-2027-01-01"); row("midnight")
            assertEquals(fixture(), model.state.value.tasks)
            assertEquals(0, rows.writes)
            proof("calendar-compact-contract.json", """{"widthDp":320,"fontScale":1.5,"viewsTargets48Dp":true,"calendarTargets48Dp":true,"resumeZoneRefresh":true,"todayNewLocalMonth":true,"writes":0}""")
        } finally { compose.runOnUiThread { store.clear() }; TaskThemePreferences.write(context, original) }
    }

    @Test fun staleCalendarIsHistoricalReadOnlyAndRetryReplacesWhileOldDeleteIntentCannotReturn() {
        val store = ViewModelStore(); val rows = Rows(owner, fixture())
        lateinit var model: TaskifyViewModel
        compose.runOnUiThread { model = makeModel(store, Session(owner), rows) }
        try {
            val restore = StateRestorationTester(compose)
            restore.setContent { TaskifyApp(model, calendarTime = { start }) }
            ready(model); calendar()
            val old = model.state.value.tasks.toList(); val stamp = checkNotNull(model.state.value.lastConfirmedAt)
            scroll("task-menu-midnight").performClick(); node("delete-midnight").performClick()
            wait("confirm-delete")
            val epoch = model.state.value.readInvalidationEpoch
            compose.runOnUiThread { rows.staleThenFresh() }
            compose.waitUntil(20_000) { compose.onAllNodesWithTag("confirm-delete").fetchSemanticsNodes().isEmpty() }
            assertTrue(model.state.value.readInvalidationEpoch > epoch)
            compose.runOnUiThread { model.delete("midnight", epoch) }
            assertEquals(0, rows.writes)
            scroll("task-menu-midnight").performClick(); node("delete-midnight").performClick()
            wait("confirm-delete")
            val confirmed = checkNotNull(model.state.value.lastConfirmedAt)
            assertFalse(confirmed.isBefore(stamp))
            compose.runOnUiThread { rows.fail = true; rows.error() }
            compose.waitUntil(20_000) { model.state.value.tasksStale && compose.onAllNodesWithTag("confirm-delete").fetchSemanticsNodes().isEmpty() }
            assertEquals(old, model.state.value.tasks)
            assertEquals(confirmed, model.state.value.lastConfirmedAt)
            assertFalse(model.state.value.loaded)
            restore.emulateSavedInstanceStateRestore()
            node("confirm-delete").assertDoesNotExist()
            scroll("last-confirmed").assertTextContains("Solo lectura", substring = true)
            month("diciembre 2026")
            row("midnight")
            node("task-menu-midnight").assertIsNotEnabled()
            compose.onNodeWithContentDescription("Completar: " + literal).assertIsNotEnabled()
            node("add-task").assertIsNotEnabled()
            node("gravity-focus").assertDoesNotExist()
            node("personality-feedback").assertDoesNotExist()
            scroll("last-confirmed")
            capture("calendar-stale.png")
            scroll("calendar-next").performClick(); scroll("calendar-next").performClick()
            scroll("calendar-empty").assertTextContains("El estado actual no está disponible.", substring = true)
            compose.runOnUiThread {
                rows.fail = false
                rows.records = listOf(task("replacement", "Nueva tarea confirmada", due("2027-02-15T12:00:00Z"), 1.0))
            }
            scroll("retry").performClick(); ready(model)
            month("febrero 2027"); row("replacement")
            assertEquals(rows.records, model.state.value.tasks)
            node("last-confirmed").assertDoesNotExist()
            node("confirm-delete").assertDoesNotExist()
            assertEquals(0, rows.writes)
            scroll("task-menu-replacement").performClick(); node("delete-replacement").performClick()
            node("confirm-delete").performClick(); ready(model)
            scroll("calendar-empty").assertTextContains("No hay tareas con fecha en este mes.", substring = true)
            assertTrue(model.state.value.tasks.isEmpty())
            assertEquals(1, rows.writes)
            proof("calendar-stale-contract.json", """{"retainedTimestamp":true,"sameTurnDeleteRetired":true,"oldGenerationBlocked":true,"readOnly":true,"historicalEmpty":true,"retryReplaces":true,"oneFreshDelete":true,"noReplay":true}""")
        } finally { compose.runOnUiThread { store.clear() } }
    }

    @Test fun importedNanosSurviveTextEditAndFreshCompletionReopenSharedActions() {
        val store = ViewModelStore(); val rows = Rows(owner, fixture())
        lateinit var model: TaskifyViewModel
        compose.runOnUiThread { model = makeModel(store, Session(owner), rows) }
        try {
            compose.setContent { TaskifyApp(model, calendarTime = { start }) }
            ready(model); calendar(); jump("2000-01")
            row("imported")
            scroll("task-menu-imported").performClick(); node("edit-imported").performClick()
            wait("draft")
            assertEquals("Fecha importada", node("draft").fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
            node("draft").performTextReplacement("Fecha importada corregida")
            node("save").performScrollTo().assertIsEnabled().performClick(); ready(model)
            assertEquals(false, rows.lastEditChangeDue)
            assertEquals(0, rows.dateWrites)
            assertEquals(fractional, rows.records.single { it.id == "imported" }.dueDate)
            assertEquals(fractional, model.state.value.tasks.single { it.id == "imported" }.dueDate)
            row("imported")
            compose.onNodeWithContentDescription("Completar: Fecha importada corregida").performClick(); ready(model)
            node("completed").performClick(); row("imported")
            compose.onNodeWithContentDescription("Volver a pendiente: Fecha importada corregida").performClick(); ready(model)
            node("pending").performClick(); row("imported")
            assertEquals(3, rows.writes); assertEquals(0, rows.dateWrites)
            assertEquals(fractional, model.state.value.tasks.single { it.id == "imported" }.dueDate)
            proof("calendar-edit-contract.json", """{"originalOverdueNanosPreserved":true,"textEditNoDateRewrite":true,"completeAndReopen":true,"explicitWrites":3}""")
        } finally { compose.runOnUiThread { store.clear() } }
    }

    @Test fun coldNoSnapshotFailureAndLeaseLossClearCalendarAndLateRowsCannotLeak() {
        val firstStore = ViewModelStore(); val secondStore = ViewModelStore(); val thirdStore = ViewModelStore()
        val session = Session(owner); val rows = Rows(owner, fixture())
        val next = owner.copy(lease = 2)
        val nextRows = Rows(next, listOf(task("new-lease", "Nueva sesión", null, 1.0, next))).apply { fail = true }
        val other = owner.copy(uid = "synthetic-other-calendar-owner", lease = 3)
        val otherRows = Rows(other, listOf(task("other", "Otra cuenta", null, 1.0, other)))
        lateinit var first: TaskifyViewModel
        lateinit var second: TaskifyViewModel
        lateinit var third: TaskifyViewModel
        compose.runOnUiThread {
            first = makeModel(firstStore, session, rows)
            second = makeModel(secondStore, Session(next), nextRows)
            third = makeModel(thirdStore, Session(other), otherRows)
        }
        val selected = mutableStateOf(first)
        try {
            compose.setContent { TaskifyApp(selected.value, calendarTime = { start }) }
            ready(first); calendar(); jump("2000-01"); row("imported")
            val delayed = checkNotNull(rows.late)
            compose.runOnUiThread { session.lose(); delayed(rows.records, null, false) }
            wait("signed-out")
            assertTrue(first.state.value.tasks.isEmpty()); assertNull(first.state.value.lastConfirmedAt)
            node("calendar-title").assertDoesNotExist()
            node("task-imported").assertDoesNotExist()
            compose.runOnUiThread { selected.value = second }
            compose.waitUntil(20_000) { second.state.value.error != null && !second.state.value.loading }
            node("calendar-title").assertDoesNotExist() // New model/lease starts in list, not imported month.
            calendar(); month("diciembre 2026")
            scroll("calendar-unavailable").assertTextContains("esto no significa que el mes esté vacío.", substring = true)
            node("calendar-empty").assertDoesNotExist()
            scroll("calendar-undated").assertIsNotEnabled()
            assertNull(second.state.value.lastConfirmedAt); assertTrue(second.state.value.tasks.isEmpty())
            compose.runOnUiThread { nextRows.fail = false }
            scroll("retry").performClick(); ready(second)
            scroll("calendar-empty").assertTextContains("No hay tareas con fecha en este mes.", substring = true)
            scroll("calendar-undated").performClick(); row("new-lease")

            // The bounded adapter's 201st-row guard must also fail closed at
            // model admission even if a synthetic backend violates its contract.
            val valid = List(MAX_DEMO_TASKS) { task("bound-" + it, "Tarea límite " + it,
                null, it.toDouble(), next) }
            compose.runOnUiThread { nextRows.records = valid; second.reload() }
            compose.waitUntil(20_000) { second.state.value.loaded && !second.state.value.loading && !second.state.value.tasksStale }
            node("add-task").assertIsNotEnabled()
            scroll("result-count").assertTextEquals("200 tareas sin fecha")
            row("bound-199")
            val acceptedStamp = checkNotNull(second.state.value.lastConfirmedAt)
            compose.runOnUiThread {
                nextRows.error()
                nextRows.records = valid + task("excess", "Fila 201", null, 201.0, next)
            }
            scroll("retry").performClick()
            compose.waitUntil(20_000) { second.state.value.error != null && second.state.value.tasksStale && !second.state.value.loading }
            assertEquals(valid, second.state.value.tasks)
            assertEquals(acceptedStamp, second.state.value.lastConfirmedAt)
            scroll("result-count").assertTextEquals("200 tareas en la última lectura")
            row("bound-199")
            node("task-menu-bound-199").assertIsNotEnabled()
            compose.runOnUiThread { selected.value = third }
            ready(third)
            node("calendar-title").assertDoesNotExist()
            node("task-new-lease").assertDoesNotExist()
            calendar(); month("diciembre 2026"); scroll("calendar-undated").performClick(); row("other")
            assertEquals(0, rows.writes + nextRows.writes + otherRows.writes)
            proof("calendar-owner-contract.json", """{"ownerLossClears":true,"oldObserverRejected":true,"sameUidNewLeaseResets":true,"coldUnavailableNotEmpty":true,"confirmedEmptyDistinct":true,"oversizedRetryRetains200":true,"differentOwnerIsolated":true,"writes":0}""")
        } finally { compose.runOnUiThread { firstStore.clear(); secondStore.clear(); thirdStore.clear() } }
    }
}
