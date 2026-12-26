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
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Capacity is proved using the actual personal Compose entry point and scoped
 * synthetic server responses. These fixtures never initialize Firebase, persist
 * tasks, or claim to test physical haptics or a real account. */
@OptIn(ExperimentalTestApi::class)
class PersonalCapacityJourneyTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val owner = ClientIdentity("synthetic-capacity-owner", PERSONAL_GOOGLE_KEY, 1)
    private fun tasks(identity: ClientIdentity, count: Int) = List(count) { i ->
        TaskRecord(String.format(Locale.ROOT, "row-%03d", i), "Tarea límite " + i,
            i == 1, identity.uid, i.toDouble(), TaskInstant(1, 0), null)
    }
    private fun history(identity: ClientIdentity, count: Int): List<HistoryRecord> {
        val stamp = TaskInstant.now()
        return List(count) { i -> HistoryRecord(String.format(Locale.ROOT, "record-%03d", i),
            identity.uid, "Task edited", "Historial límite " + i, stamp) }
    }

    private class Session(initial: ClientIdentity) : ClientSession {
        private var identity: ClientIdentity? = initial
        private val observers = mutableListOf<(ClientIdentity?) -> Unit>()
        override fun current() = identity
        override fun claim() = identity
        override fun observe(changed: (ClientIdentity?) -> Unit): ClientSubscription {
            observers += changed; changed(identity)
            return ClientSubscription { observers.remove(changed) }
        }
        override fun authStatus() = ClientAuthStatus(if (identity == null) ClientAuthPhase.READY else ClientAuthPhase.SIGNED_IN)
        override suspend fun login(key: String): ClientIdentity = error("No provider in synthetic capacity fixture")
        override fun signOut(expected: ClientIdentity) { if (identity == expected) lose() }
        fun lose() { identity = null; observers.toList().forEach { it(null) } }
    }

    private class Rows(private val identity: ClientIdentity, initial: List<TaskRecord>, initialHistory: List<HistoryRecord>) : ClientTaskRepository {
        var records = initial
        var historyRecords = initialHistory
        var fullOnCreate: TaskRecord? = null
        var overflowOnCreate: List<TaskRecord>? = null
        var createAttempts = 0
        var writes = 0
        val cutoffs = mutableListOf<TaskInstant>()
        private var watcher: ((List<TaskRecord>?, Exception?, Boolean) -> Unit)? = null
        var lateWatcher: ((List<TaskRecord>?, Exception?, Boolean) -> Unit)? = null
            private set
        private var historyWatcher: ((List<HistoryRecord>?, Exception?, Boolean) -> Unit)? = null
        var lateHistoryWatcher: ((List<HistoryRecord>?, Exception?, Boolean) -> Unit)? = null
            private set
        private fun admit(ticket: SessionTicket) { check(ticket.uid == identity.uid && ticket.lease == identity.lease) }

        fun publishTaskOverflow() {
            check(records.size > MAX_DEMO_TASKS)
            checkNotNull(watcher)(null, ConfirmedCapacityExceeded(CapacityKind.TASKS, records.size), false)
        }
        fun publishHistoryOverflow() {
            check(historyRecords.size > MAX_HISTORY_ITEMS)
            checkNotNull(historyWatcher)(null, ConfirmedCapacityExceeded(CapacityKind.HISTORY, historyRecords.size), false)
        }
        override fun hasRecovery(ticket: SessionTicket): Boolean { admit(ticket); return false }
        override fun recover(ticket: SessionTicket): Boolean { admit(ticket); return false }
        override suspend fun list(ticket: SessionTicket): List<TaskRecord> {
            admit(ticket)
            if (records.size > MAX_DEMO_TASKS) throw ConfirmedCapacityExceeded(CapacityKind.TASKS, records.size)
            return records
        }
        override fun watch(ticket: SessionTicket, changed: (List<TaskRecord>?, Exception?, Boolean) -> Unit): ClientSubscription {
            admit(ticket); watcher = changed; lateWatcher = changed
            return ClientSubscription { if (watcher === changed) watcher = null }
        }
        override suspend fun listHistory(ticket: SessionTicket, cutoff: TaskInstant): List<HistoryRecord> {
            admit(ticket); cutoffs += cutoff
            if (historyRecords.size > MAX_HISTORY_ITEMS) throw ConfirmedCapacityExceeded(CapacityKind.HISTORY, historyRecords.size)
            return historyRecords
        }
        override fun watchHistory(ticket: SessionTicket, cutoff: TaskInstant, changed: (List<HistoryRecord>?, Exception?, Boolean) -> Unit): ClientSubscription {
            admit(ticket); historyWatcher = changed; lateHistoryWatcher = changed
            return ClientSubscription { if (historyWatcher === changed) historyWatcher = null }
        }
        override suspend fun create(ticket: SessionTicket, text: String, due: TaskInstant?): String {
            admit(ticket); createAttempts++
            overflowOnCreate?.let { incoming ->
                overflowOnCreate = null
                records = records + incoming
                check(records.size > MAX_DEMO_TASKS)
                throw ConfirmedCapacityExceeded(CapacityKind.TASKS, records.size)
            }
            fullOnCreate?.let { incoming ->
                fullOnCreate = null
                records = records + incoming // Another client fills the sole remaining slot.
                check(records.size == MAX_DEMO_TASKS)
                throw CreateCapacityReached(records)
            }
            check(records.size < MAX_DEMO_TASKS)
            writes++
            records = records + TaskRecord("created", text.trim(), false, identity.uid, -1.0, TaskInstant(1, 0), due)
            return "created"
        }
        override suspend fun edit(ticket: SessionTicket, id: String, text: String, due: TaskInstant?, changeDue: Boolean) {
            admit(ticket); writes++
            check(records.count { it.id == id } == 1)
            records = records.map { if (it.id == id) it.copy(text = text.trim(), dueDate = if (changeDue) due else it.dueDate) else it }
        }
        override suspend fun setCompleted(ticket: SessionTicket, id: String, completed: Boolean) {
            admit(ticket); writes++
            check(records.count { it.id == id } == 1)
            records = records.map { if (it.id == id) it.copy(completed = completed) else it }
        }
        override suspend fun reorder(ticket: SessionTicket, plan: PendingOrderPlan) { admit(ticket); writes++; error("No reorder expected") }
        override suspend fun delete(ticket: SessionTicket, id: String) {
            admit(ticket); writes++; records = records.filterNot { it.id == id }
        }
    }

    private class Recorder : HapticFeedback {
        val confirms = AtomicInteger()
        override fun performHapticFeedback(hapticFeedbackType: HapticFeedbackType) {
            if (hapticFeedbackType == HapticFeedbackType.Confirm) confirms.incrementAndGet()
        }
    }

    private fun model(store: ViewModelStore, session: Session, rows: Rows): TaskifyViewModel =
        ViewModelProvider.create(store, viewModelFactory { initializer {
            TaskifyViewModel(ClientProfile.PERSONAL_FIXTURE, existingBackendFactory = { ClientBackend(session, rows) }) { error("No cold backend") }
        } })[TaskifyViewModel::class]

    private fun node(tag: String) = compose.onNodeWithTag(tag)
    private fun wait(tag: String) = compose.waitUntil(20_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    private fun scroll(tag: String): SemanticsNodeInteraction {
        node("firebase-list").performScrollToNode(hasTestTag(tag))
        return node(tag).assertIsDisplayed()
    }
    private fun ready(vm: TaskifyViewModel, count: Int) = compose.waitUntil(20_000) {
        vm.state.value.loaded && !vm.state.value.tasksStale && !vm.state.value.saving &&
            vm.state.value.tasks.size == count &&
            compose.onAllNodesWithTag("editor-sheet").fetchSemanticsNodes().isEmpty()
    }
    private fun assertDraft(value: String) = assertEquals(value,
        node("draft").fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
    private fun target(n: SemanticsNodeInteraction, density: Float) {
        val bounds = n.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("Full 48dp target: " + bounds, bounds.width >= 48 * density - 1 && bounds.height >= 48 * density - 1)
    }
    private fun capture(name: String) {
        compose.waitForIdle()
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        File(evidence(), name).outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        bitmap.recycle()
    }
    private fun evidence() = File(context.getExternalFilesDir(null), "evidence").apply { mkdirs() }
    private fun proof(name: String, text: String) = File(evidence(), name).writeText(text)

    @Test fun fullCreateRaceRetainsUnsentDraftAndOnlyDeleteFreesCapacityAt320Dp150Percent() {
        val original = TaskThemePreferences.read(context)
        val originalTouch = TaskThemePreferences.touchFeedback(context)
        TaskThemePreferences.write(context, TaskTheme.DARK)
        TaskThemePreferences.writeTouchFeedback(context, true)
        val store = ViewModelStore(); val rows = Rows(owner, tasks(owner, 199), emptyList()); val haptic = Recorder()
        lateinit var vm: TaskifyViewModel
        compose.runOnUiThread { vm = model(store, Session(owner), rows) }
        var density = 1f
        val draft = "Borrador que no debe repetirse"
        try {
            val restoration = StateRestorationTester(compose)
            restoration.setContent {
                DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(DpSize(320.dp, 640.dp)) then
                    DeviceConfigurationOverride.FontScale(1.5f)) {
                    val actual = LocalDensity.current.density
                    SideEffect { density = actual }
                    CompositionLocalProvider(LocalHapticFeedback provides haptic) { TaskifyApp(vm) }
                }
            }
            ready(vm, 199)
            assertTrue(vm.state.value.canCreate); target(node("add-task").assertIsEnabled(), density)
            node("add-task").performClick(); wait("draft")
            node("draft").performTextInput(draft); assertDraft(draft)
            compose.runOnUiThread { rows.fullOnCreate = tasks(owner, 200).last() }
            node("save").performScrollTo().assertIsEnabled().performClick()
            compose.waitUntil(20_000) {
                vm.state.value.loaded && !vm.state.value.saving && vm.state.value.tasks.size == 200 &&
                    compose.onAllNodesWithTag("editor-capacity-full").fetchSemanticsNodes().isNotEmpty()
            }
            assertDraft(draft)
            assertFalse(vm.state.value.canCreate)
            assertNull(vm.state.value.taskOverflowAtLeast)
            assertEquals(1, rows.createAttempts); assertEquals(0, rows.writes)
            assertEquals(0L, vm.state.value.formReset); assertEquals(1L, vm.state.value.createRefusedReset); assertNull(vm.state.value.feedback)
            assertEquals(0, haptic.confirms.get()); node("personality-feedback").assertDoesNotExist()
            target(node("save").performScrollTo().assertIsNotEnabled(), density)
            target(node("cancel-editor").performScrollTo().assertIsEnabled(), density)
            restoration.emulateSavedInstanceStateRestore()
            wait("draft"); assertDraft(draft)
            node("save").performScrollTo().assertIsNotEnabled()
            node("editor-capacity-full").performScrollTo().assertIsDisplayed()
            node("cancel-editor").performScrollTo().performClick()
            ready(vm, 200)
            scroll("task-capacity-full").assertTextContains("completar no libera espacio", substring = true)
            target(node("add-task").assertIsNotEnabled(), density)
            assertEquals(1, vm.state.value.tasks.count { it.completed }) // Full owner total, not pending only.
            capture("capacity-full-320.png")
            scroll("task-menu-row-000").assertIsEnabled().performClick()
            node("edit-row-000").performClick(); wait("draft")
            assertDraft("Tarea límite 0")
            node("draft").performTextReplacement("Tarea límite corregida")
            node("save").performScrollTo().assertIsEnabled().performClick()
            ready(vm, 200); assertEquals(1, rows.writes); assertFalse(vm.state.value.canCreate)
            scroll("task-row-000")
            compose.onNodeWithContentDescription("Completar: Tarea límite corregida").assertIsEnabled().performClick()
            compose.waitUntil(20_000) { vm.state.value.tasks.single { it.id == "row-000" }.completed && !vm.state.value.saving }
            assertFalse(vm.state.value.canCreate); node("add-task").assertIsNotEnabled()
            node("completed").performClick(); scroll("task-row-000")
            compose.onNodeWithContentDescription("Volver a pendiente: Tarea límite corregida").performClick()
            compose.waitUntil(20_000) { !vm.state.value.tasks.single { it.id == "row-000" }.completed && !vm.state.value.saving }
            assertFalse(vm.state.value.canCreate); node("add-task").assertIsNotEnabled()
            node("pending").performClick()
            scroll("task-menu-row-000").performClick(); node("delete-row-000").performClick()
            node("confirm-delete").performClick(); ready(vm, 199)
            assertTrue(vm.state.value.canCreate); target(node("add-task").assertIsEnabled(), density)
            node("task-capacity-full").assertDoesNotExist()
            assertEquals(4, rows.writes); assertEquals(1, rows.createAttempts)
            assertTrue(rows.records.none { it.text == draft })
            proof("capacity-create-contract.json", """{"actual320Dp150Percent":true,"fullOwnerTotalIncludesCompleted":true,"oneRacingAttemptZeroCreateWrites":true,"draftRestored":true,"noAckOrResetForRejectedCreate":true,"saveDisabledCancelEnabled":true,"editCompleteReopenAtCapacity":true,"onlyDeleteFreesSlot":true,"noReplay":true,"physicalDevice":false}""")
        } finally {
            compose.runOnUiThread { store.clear() }
            TaskThemePreferences.write(context, original)
            TaskThemePreferences.writeTouchFeedback(context, originalTouch)
        }
    }

    @Test fun preWriteOverflowRefusalKeepsDraftCancellableAndNeverReplaysAfterRetry() {
        val store = ViewModelStore(); val rows = Rows(owner, tasks(owner, 199), emptyList())
        lateinit var vm: TaskifyViewModel
        compose.runOnUiThread { vm = model(store, Session(owner), rows) }
        val text = "Sin confirmar, no reenviar"
        try {
            val restoration = StateRestorationTester(compose)
            restoration.setContent { TaskifyApp(vm) }
            ready(vm, 199)
            val stamp = checkNotNull(vm.state.value.lastConfirmedAt)
            val before = vm.state.value.tasks
            node("add-task").performClick(); wait("draft")
            node("draft").performTextInput(text)
            compose.runOnUiThread { rows.overflowOnCreate = tasks(owner, 201).drop(199) }
            node("save").performScrollTo().performClick()
            compose.waitUntil(20_000) {
                vm.state.value.taskOverflowAtLeast == 201 && !vm.state.value.saving &&
                    compose.onAllNodesWithTag("editor-capacity-overflow").fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(before, vm.state.value.tasks); assertEquals(stamp, vm.state.value.lastConfirmedAt)
            assertTrue(vm.state.value.tasksStale); assertFalse(vm.state.value.canCreate)
            assertEquals(1L, vm.state.value.createRefusedReset); assertEquals(0L, vm.state.value.formReset)
            assertNull(vm.state.value.feedback); assertEquals(0, rows.writes)
            restoration.emulateSavedInstanceStateRestore()
            wait("draft"); assertDraft(text)
            node("save").performScrollTo().assertIsNotEnabled()
            node("cancel-editor").performScrollTo().assertIsEnabled()
            node("cancel-editor").performClick()
            compose.waitUntil(20_000) { compose.onAllNodesWithTag("editor-sheet").fetchSemanticsNodes().isEmpty() }
            compose.runOnUiThread { rows.records = before }
            scroll("retry").performClick(); ready(vm, 199)
            assertEquals(1, rows.createAttempts); assertEquals(0, rows.writes)
            assertTrue(vm.state.value.canCreate); assertNull(vm.state.value.taskOverflowAtLeast)
            proof("capacity-editor-overflow-contract.json", """{"preWrite201Refused":true,"historical199Retained":true,"draftCancellableAfterRestore":true,"noSaveAck":true,"noReplayAfterRetry":true,"writes":0}""")
        } finally { compose.runOnUiThread { store.clear() } }
    }

    @Test fun taskCapacityOverflowIsHistoricalNotCurrentAndRetryRecoversOnlyCompleteRead() {
        val original = TaskThemePreferences.read(context)
        TaskThemePreferences.write(context, TaskTheme.DARK)
        val store = ViewModelStore(); val rows = Rows(owner, tasks(owner, 200), emptyList())
        lateinit var vm: TaskifyViewModel
        compose.runOnUiThread { vm = model(store, Session(owner), rows) }
        var density = 1f
        try {
            compose.setContent {
                DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(DpSize(320.dp, 640.dp)) then
                    DeviceConfigurationOverride.FontScale(1.5f)) {
                    val actual = LocalDensity.current.density; SideEffect { density = actual }
                    TaskifyApp(vm)
                }
            }
            ready(vm, 200); scroll("task-capacity-full")
            val before = vm.state.value.tasks.toList()
            val stamp = checkNotNull(vm.state.value.lastConfirmedAt)
            compose.runOnUiThread {
                rows.records = tasks(owner, 201)
                rows.publishTaskOverflow()
            }
            compose.waitUntil(20_000) { vm.state.value.taskOverflowAtLeast == 201 && vm.state.value.tasksStale }
            assertEquals(before, vm.state.value.tasks); assertEquals(stamp, vm.state.value.lastConfirmedAt)
            assertFalse(vm.state.value.loaded); assertFalse(vm.state.value.canCreate)
            scroll("task-capacity-overflow").assertTextContains("al menos 201", substring = true)
            node("task-capacity-full").assertDoesNotExist()
            node("empty").assertDoesNotExist()
            target(node("add-task").assertIsNotEnabled(), density)
            capture("capacity-overflow-320.png")
            scroll("last-confirmed").assertTextContains("Solo lectura", substring = true)
            scroll("task-menu-row-000").assertIsNotEnabled()
            compose.onNodeWithContentDescription("Completar: Tarea límite 0").assertIsNotEnabled()
            node("gravity-focus").assertDoesNotExist(); node("personality-feedback").assertDoesNotExist()
            target(scroll("retry").assertIsEnabled(), density); node("retry").performClick()
            compose.waitUntil(20_000) { !vm.state.value.loading && vm.state.value.taskOverflowAtLeast == 201 }
            assertEquals(before, vm.state.value.tasks)
            assertEquals(stamp, vm.state.value.lastConfirmedAt)
            val replacement = tasks(owner, 199).map { it.copy(text = "Confirmada " + it.id) }
            compose.runOnUiThread { rows.records = replacement }
            scroll("retry").performClick(); ready(vm, 199)
            assertEquals(replacement, vm.state.value.tasks)
            assertNull(vm.state.value.taskOverflowAtLeast); assertTrue(vm.state.value.canCreate)
            node("task-capacity-overflow").assertDoesNotExist(); node("last-confirmed").assertDoesNotExist()
            target(node("add-task").assertIsEnabled(), density)
            assertEquals(0, rows.writes); assertEquals(0, rows.createAttempts)
            proof("capacity-task-contract.json", """{"knownLowerBound201":true,"noPartialRows":true,"historical200TimestampRetained":true,"readOnly":true,"overflowRefreshStillHistorical":true,"retryReplaces199":true,"writes":0}""")
        } finally { compose.runOnUiThread { store.clear() }; TaskThemePreferences.write(context, original) }
    }

    @Test fun historyCapacityOverflowRetainsExactHistorical500AndFixedCutoffUntilRetry() {
        val original = TaskThemePreferences.read(context)
        TaskThemePreferences.write(context, TaskTheme.DARK)
        val store = ViewModelStore(); val rows = Rows(owner, tasks(owner, 1), history(owner, 500))
        lateinit var vm: TaskifyViewModel
        compose.runOnUiThread { vm = model(store, Session(owner), rows) }
        var density = 1f
        try {
            compose.setContent {
                DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(DpSize(320.dp, 640.dp)) then
                    DeviceConfigurationOverride.FontScale(1.5f)) {
                    val actual = LocalDensity.current.density; SideEffect { density = actual }
                    TaskifyApp(vm)
                }
            }
            ready(vm, 1)
            node("history").performClick()
            compose.waitUntil(20_000) { vm.state.value.historyLoaded && vm.state.value.history.size == 500 }
            scroll("history-capacity-full")
            assertNull(vm.state.value.historyOverflowAtLeast)
            val before = vm.state.value.history.toList()
            val stamp = checkNotNull(vm.state.value.historyLastConfirmedAt)
            val cutoff = checkNotNull(vm.state.value.historyCutoff)
            compose.runOnUiThread {
                rows.historyRecords = before + history(owner, 501).last()
                rows.publishHistoryOverflow()
            }
            compose.waitUntil(20_000) { vm.state.value.historyOverflowAtLeast == 501 && vm.state.value.historyStale }
            assertEquals(before, vm.state.value.history)
            assertEquals(stamp, vm.state.value.historyLastConfirmedAt)
            assertEquals(cutoff, vm.state.value.historyCutoff)
            scroll("history-capacity-overflow").assertTextContains("al menos 501", substring = true)
            node("history-capacity-full").assertDoesNotExist()
            node("history-empty").assertDoesNotExist()
            node("history-last-known-empty").assertDoesNotExist()
            capture("capacity-history-320.png")
            scroll("history-last-confirmed").assertTextContains("Última lectura del historial", substring = true)
            scroll("history-record-000")
            target(scroll("history-retry").assertIsEnabled(), density); node("history-retry").performClick()
            compose.waitUntil(20_000) { !vm.state.value.historyLoading && vm.state.value.historyOverflowAtLeast == 501 }
            assertEquals(before, vm.state.value.history); assertEquals(stamp, vm.state.value.historyLastConfirmedAt)
            assertEquals(cutoff, vm.state.value.historyCutoff)
            val replacement = before.take(499).map { it.copy(taskText = "Confirmado " + it.id) }
            compose.runOnUiThread { rows.historyRecords = replacement }
            scroll("history-retry").performClick()
            compose.waitUntil(20_000) { vm.state.value.historyLoaded && !vm.state.value.historyStale && vm.state.value.history.size == 499 }
            assertEquals(replacement, vm.state.value.history)
            assertNull(vm.state.value.historyOverflowAtLeast)
            assertEquals(cutoff, vm.state.value.historyCutoff)
            assertTrue(rows.cutoffs.size >= 3)
            assertTrue(rows.cutoffs.all { it == cutoff })
            node("history-capacity-overflow").assertDoesNotExist(); node("history-last-confirmed").assertDoesNotExist()
            assertEquals(1, vm.state.value.tasks.size); assertEquals(0, rows.writes)
            proof("capacity-history-contract.json", """{"history500Complete":true,"history501NotPartial":true,"sameFixedCutoffAcrossRetry":true,"historicalTimestampPreserved":true,"replaced499":true,"taskProjectionIndependent":true,"writes":0}""")
        } finally { compose.runOnUiThread { store.clear() }; TaskThemePreferences.write(context, original) }
    }

    @Test fun coldOverflowIsUnavailableWithoutInventingEmptyAndOwnerLeaseResetRejectsLateCallbacks() {
        val firstStore = ViewModelStore(); val secondStore = ViewModelStore()
        val session = Session(owner)
        val rows = Rows(owner, tasks(owner, 201), history(owner, 501))
        val next = owner.copy(lease = 2)
        val nextRows = Rows(next, emptyList(), emptyList())
        lateinit var first: TaskifyViewModel; lateinit var second: TaskifyViewModel
        compose.runOnUiThread {
            first = model(firstStore, session, rows)
            second = model(secondStore, Session(next), nextRows)
        }
        val chosen = mutableStateOf(first)
        try {
            compose.setContent { TaskifyApp(chosen.value) }
            compose.waitUntil(20_000) { first.state.value.taskOverflowAtLeast == 201 && !first.state.value.loading }
            assertTrue(first.state.value.tasks.isEmpty())
            assertNull(first.state.value.lastConfirmedAt); assertFalse(first.state.value.loaded)
            scroll("task-capacity-overflow"); node("empty").assertDoesNotExist()
            node("last-confirmed").assertDoesNotExist(); node("add-task").assertIsNotEnabled()
            // Independent history can report its own cold overflow even if no task set is known.
            node("history").performClick()
            compose.waitUntil(20_000) { first.state.value.historyOverflowAtLeast == 501 && !first.state.value.historyLoading }
            assertTrue(first.state.value.history.isEmpty())
            assertNull(first.state.value.historyLastConfirmedAt)
            scroll("history-capacity-overflow")
            node("history-empty").assertDoesNotExist(); node("history-last-confirmed").assertDoesNotExist()
            compose.runOnUiThread { rows.historyRecords = emptyList() }
            scroll("history-retry").performClick()
            compose.waitUntil(20_000) { first.state.value.historyLoaded && first.state.value.history.isEmpty() }
            scroll("history-empty")
            val emptyStamp = checkNotNull(first.state.value.historyLastConfirmedAt)
            val lateHistory = checkNotNull(rows.lateHistoryWatcher)
            compose.runOnUiThread { rows.historyRecords = history(owner, 501); rows.publishHistoryOverflow() }
            compose.waitUntil(20_000) { first.state.value.historyOverflowAtLeast == 501 && first.state.value.historyStale }
            assertEquals(emptyStamp, first.state.value.historyLastConfirmedAt)
            assertTrue(first.state.value.history.isEmpty())
            scroll("history-last-known-empty")
            node("history-empty").assertDoesNotExist()
            node("pending").performClick()
            compose.runOnUiThread { rows.records = tasks(owner, 200) }
            scroll("retry").performClick(); ready(first, 200)
            val lateTasks = checkNotNull(rows.lateWatcher)
            compose.runOnUiThread {
                rows.records = tasks(owner, 201); rows.publishTaskOverflow()
                session.lose()
                lateTasks(null, ConfirmedCapacityExceeded(CapacityKind.TASKS, 201), false)
                lateHistory(null, ConfirmedCapacityExceeded(CapacityKind.HISTORY, 501), false)
            }
            wait("signed-out")
            assertTrue(first.state.value.tasks.isEmpty()); assertTrue(first.state.value.history.isEmpty())
            assertNull(first.state.value.lastConfirmedAt); assertNull(first.state.value.historyLastConfirmedAt)
            assertNull(first.state.value.taskOverflowAtLeast); assertNull(first.state.value.historyOverflowAtLeast)
            assertNull(first.state.value.historyCutoff)
            compose.runOnUiThread { chosen.value = second }
            ready(second, 0)
            scroll("empty")
            assertTrue(second.state.value.canCreate); node("add-task").assertIsEnabled()
            node("task-capacity-overflow").assertDoesNotExist()
            node("history").performClick()
            compose.waitUntil(20_000) { second.state.value.historyLoaded }
            scroll("history-empty")
            assertNull(second.state.value.historyOverflowAtLeast)
            assertEquals(0, rows.writes + nextRows.writes)
            proof("capacity-contract.json", """{"cold201UnavailableNotEmpty":true,"cold501UnavailableNotEmpty":true,"emptyOnlyAfterCompleteRead":true,"knownEmptyBecomesHistorical":true,"exactOwnerLeaseReset":true,"lateCallbacksRejected":true,"independentHistory":true,"navigationWrites":0,"syntheticOnly":true}""")
        } finally { compose.runOnUiThread { firstStore.clear(); secondStore.clear() } }
    }
}
