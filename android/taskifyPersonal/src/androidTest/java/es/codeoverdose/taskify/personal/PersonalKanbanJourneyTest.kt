package es.codeoverdose.taskify.personal

import android.content.Context
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ApplicationProvider
import es.codeoverdose.taskify.client.*
import es.codeoverdose.taskify.demo.TaskInstant
import es.codeoverdose.taskify.demo.TaskOperations
import es.codeoverdose.taskify.demo.TaskRecord
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.time.Instant
import java.time.ZoneOffset

/** The actual personal Compose board with a disposable in-memory synthetic owner.
 * No real account, Firebase, settings, external writes, or test-only product route. */
@OptIn(ExperimentalTestApi::class)
class PersonalKanbanJourneyTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val owner = ClientIdentity("synthetic-kanban-owner", PERSONAL_GOOGLE_KEY, 1)
    private val clock = TaskCalendarClock(Instant.parse("2026-12-31T12:00:00Z"), ZoneOffset.UTC)
    private val fractionalDue = TaskInstant(1798718400L, 123456789)
    private val literal = "Preparar A+B <b>literal</b>"
    private val literalDone = "A+B completada 🐙"

    private fun task(id: String, text: String, completed: Boolean, order: Double,
        identity: ClientIdentity = owner, due: TaskInstant? = null) =
        TaskRecord(id, text, completed, identity.uid, order, TaskInstant(1, 456789123), due, "high")

    private fun fixture() = listOf(
        task("move", literal, false, 4.0, due = fractionalDue),
        task("first", "AAAB no coincide", false, 1.0),
        task("done", literalDone, true, 7.0),
        task("second-done", "Trabajo terminado", true, 10.0),
    )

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
        override suspend fun login(key: String): ClientIdentity = error("No external login")
        override fun signOut(expected: ClientIdentity) { if (identity == expected) lose() }
        fun lose() { identity = null; observers.toList().forEach { it(null) } }
    }

    private class Rows(private val identity: ClientIdentity, initial: List<TaskRecord>) : ClientTaskRepository {
        var records = initial
        var fail = false
        var heldWrite: CompletableDeferred<Unit>? = null
        var writes = 0
        val actions = mutableListOf<Pair<String, Boolean>>()
        private val stamp = TaskInstant.now()
        private var active: ((List<TaskRecord>?, Exception?, Boolean) -> Unit)? = null
        var late: ((List<TaskRecord>?, Exception?, Boolean) -> Unit)? = null
            private set
        private fun admit(ticket: SessionTicket) {
            check(ticket.uid == identity.uid && ticket.lease == identity.lease)
        }
        fun error() { checkNotNull(active)(null, IllegalStateException("Synthetic read failure"), false) }
        fun staleThenFresh() {
            val watcher = checkNotNull(active)
            watcher(records, null, true)
            watcher(records, null, false)
        }
        override fun hasRecovery(ticket: SessionTicket): Boolean { admit(ticket); return false }
        override fun recover(ticket: SessionTicket): Boolean { admit(ticket); return false }
        override suspend fun list(ticket: SessionTicket): List<TaskRecord> {
            admit(ticket); if (fail) kotlin.error("Synthetic server unavailable")
            return records.toList()
        }
        override fun watch(ticket: SessionTicket, changed: (List<TaskRecord>?, Exception?, Boolean) -> Unit): ClientSubscription {
            admit(ticket); active = changed; late = changed
            return ClientSubscription { if (active === changed) active = null }
        }
        override suspend fun listHistory(ticket: SessionTicket, cutoff: TaskInstant): List<HistoryRecord> {
            admit(ticket)
            return listOf(HistoryRecord("kanban-fixture", identity.uid, "Task edited", "Historial independiente", stamp))
        }
        override fun watchHistory(ticket: SessionTicket, cutoff: TaskInstant, changed: (List<HistoryRecord>?, Exception?, Boolean) -> Unit): ClientSubscription {
            admit(ticket); return ClientSubscription {}
        }
        private suspend fun history(ticket: SessionTicket, after: HistoryCursor?, limit: Int): HistorySegment {
            check(after == null && validHistorySegmentLimit(limit))
            return HistorySegment(listHistory(ticket, stamp), false, null)
        }
        override suspend fun readHistorySegment(ticket: SessionTicket, window: HistoryWindow, after: HistoryCursor?, limit: Int) = history(ticket, after, limit)
        override fun watchHistorySegment(ticket: SessionTicket, window: HistoryWindow, after: HistoryCursor?, limit: Int,
            changed: (HistorySegment?, Exception?, Boolean) -> Unit): ClientSubscription {
            admit(ticket); check(after == null && validHistorySegmentLimit(limit))
            changed(HistorySegment(listOf(HistoryRecord("kanban-fixture", identity.uid, "Task edited", "Historial independiente", stamp)), false, null), null, false)
            return ClientSubscription {}
        }
        override suspend fun create(ticket: SessionTicket, text: String, due: TaskInstant?): String = kotlin.error("No create planned")
        override suspend fun edit(ticket: SessionTicket, id: String, text: String, due: TaskInstant?, changeDue: Boolean) = kotlin.error("No edit planned")
        override suspend fun setCompleted(ticket: SessionTicket, id: String, completed: Boolean) {
            admit(ticket); writes++
            heldWrite?.await()
            check(records.single { it.id == id }.completed != completed)
            records = TaskOperations.setCompleted(records, ticket.uid, id, completed)
            actions += id to completed
        }
        override suspend fun reorder(ticket: SessionTicket, plan: PendingOrderPlan) = kotlin.error("No reorder allowed")
        override suspend fun delete(ticket: SessionTicket, id: String) = kotlin.error("No delete planned")
    }

    private fun model(store: ViewModelStore, session: Session, rows: Rows): TaskifyViewModel =
        ViewModelProvider.create(store, viewModelFactory { initializer {
            TaskifyViewModel(ClientProfile.PERSONAL_FIXTURE, existingBackendFactory = { ClientBackend(session, rows) }) { error("No cold backend") }
        } })[TaskifyViewModel::class]

    private fun node(tag: String) = compose.onNodeWithTag(tag)
    private fun wait(tag: String) = compose.waitUntil(20_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    private fun ready(vm: TaskifyViewModel) = compose.waitUntil(20_000) {
        vm.state.value.loaded && !vm.state.value.tasksStale && !vm.state.value.loading && !vm.state.value.saving
    }
    private fun noIme(): Boolean {
        var hidden = false
        compose.activityRule.scenario.onActivity { activity ->
            val insets = ViewCompat.getRootWindowInsets(activity.window.decorView)
            hidden = insets != null && !insets.isVisible(WindowInsetsCompat.Type.ime()) &&
                insets.getInsets(WindowInsetsCompat.Type.ime()).bottom == 0
        }
        return hidden
    }
    private fun scroll(tag: String): SemanticsNodeInteraction {
        var previous: Pair<Rect, Rect>? = null
        compose.waitUntil(20_000) {
            try {
                node("firebase-list").performScrollToNode(hasTestTag(tag))
                compose.waitForIdle()
                val viewport = node("firebase-list").fetchSemanticsNode().boundsInRoot
                val current = node(tag).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
                val stable = previous == (viewport to current)
                previous = viewport to current
                stable
            } catch (_: AssertionError) { previous = null; false }
        }
        return node(tag).assertIsDisplayed()
    }
    private fun view(tag: String, compact: Boolean = false) {
        (if (compact) scroll("view-mode") else node("view-mode")).performClick()
        node(tag).assertIsDisplayed().performClick()
    }
    private fun board(compact: Boolean = false) {
        view("view-kanban", compact)
        scroll("kanban-title")
        node("gravity-focus").assertDoesNotExist()
        node("personality-workload").assertDoesNotExist()
    }
    private fun card(id: String, completed: Boolean): SemanticsNodeInteraction {
        scroll("task-" + id)
        compose.onAllNodesWithTag("task-" + id).assertCountEquals(1)
        return node("kanban-card-" + (if (completed) "completed" else "pending") + "-" + id).assertIsDisplayed()
    }
    private fun count(lane: String, expected: Int) = scroll("kanban-count-" + lane).assertTextEquals(expected.toString())
    private fun target(n: SemanticsNodeInteraction, density: Float) {
        val bounds = n.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("Full 48dp target: " + bounds, bounds.width >= 48 * density - 1 && bounds.height >= 48 * density - 1)
    }
    private fun visibleTouch(id: String, completed: Boolean, text: String, density: Float) {
        val tag = "kanban-card-" + (if (completed) "completed" else "pending") + "-" + id
        card(id, completed)
        val action = compose.onNodeWithContentDescription((if (completed) "Volver a pendiente: " else "Completar: ") + text)
        var last: Rect? = null
        compose.waitUntil(20_000) {
            try {
                node("firebase-list").performScrollToNode(hasTestTag(tag))
                compose.waitForIdle()
                val viewport = node("firebase-list").fetchSemanticsNode().boundsInRoot
                val bounds = action.assertIsDisplayed().assertIsEnabled().fetchSemanticsNode().boundsInRoot
                val dock = compose.onAllNodesWithTag("gravity-dock").fetchSemanticsNodes().singleOrNull()?.boundsInRoot
                val covered = dock != null && bounds.bottom > dock.top && bounds.top < dock.bottom
                val full = bounds.width >= 48 * density - 1 && bounds.height >= 48 * density - 1 &&
                    bounds.left >= viewport.left - 1f && bounds.right <= viewport.right + 1f &&
                    bounds.top >= viewport.top - 1f && bounds.bottom <= viewport.bottom + 1f && !covered
                val stable = full && last == bounds
                last = if (full) bounds else null
                stable
            } catch (_: AssertionError) { last = null; false }
        }
        target(action, density)
        assertEquals(last, action.fetchSemanticsNode().boundsInRoot)
        action.performTouchInput { click(center) }
    }
    private fun submitQuery(value: String) {
        if (compose.onAllNodesWithTag("search").fetchSemanticsNodes().isEmpty()) node("toggle-search").performClick()
        scroll("search").performTextReplacement(value)
        node("search").performImeAction()
        compose.waitUntil(20_000) { noIme() }
        scroll("search")
        assertEquals(value, node("search").fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
    }
    private fun capture(name: String) {
        compose.waitForIdle()
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        File(evidence(), name).outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        bitmap.recycle()
    }
    private fun evidence() = File(context.getExternalFilesDir(null), "evidence").apply { mkdirs() }
    private fun proof(name: String, text: String) = File(evidence(), name).writeText(text)

    @Test fun compactBoardUsesRealMoveAndReopenOnlyAfterConfirmedReadBack() {
        val original = TaskThemePreferences.read(context)
        TaskThemePreferences.write(context, TaskTheme.DARK)
        val store = ViewModelStore(); val rows = Rows(owner, fixture())
        lateinit var vm: TaskifyViewModel
        compose.runOnUiThread { vm = model(store, Session(owner), rows) }
        var density = 1f
        try {
            compose.setContent {
                DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(DpSize(320.dp, 640.dp)) then
                    DeviceConfigurationOverride.FontScale(1.5f)) {
                    val actual = LocalDensity.current.density
                    SideEffect { density = actual }
                    TaskifyApp(vm, calendarTime = { clock })
                }
            }
            ready(vm)
            val initial = vm.state.value.tasks.toList()
            target(scroll("view-mode"), density); node("view-mode").performClick()
            target(node("view-kanban"), density); node("view-kanban").performClick()
            scroll("kanban-layout-compact")
            scroll("kanban-title")
            count("pending", 2); count("completed", 2)
            scroll("result-count").assertTextEquals("4 tareas")
            card("first", false); card("move", false)
            target(node("task-menu-move"), density)
            capture("kanban-320-font.png")
            card("done", true); card("second-done", true)
            node("completed").performClick(); count("completed", 2)
            node("pending").performClick(); count("pending", 2)
            scroll("view-mode").performClick()
            node("order-mode").assertIsNotEnabled()
            node("view-kanban").performClick()
            assertEquals(initial, vm.state.value.tasks); assertEquals(0, rows.writes)
            val held = CompletableDeferred<Unit>()
            compose.runOnUiThread { rows.heldWrite = held }
            visibleTouch("move", false, literal, density)
            compose.waitUntil(20_000) { vm.state.value.saving && rows.writes == 1 }
            assertEquals(initial, vm.state.value.tasks)
            assertTrue(rows.actions.isEmpty())
            assertNull(vm.state.value.feedback)
            node("personality-feedback").assertDoesNotExist()
            card("move", false)
            compose.onNodeWithContentDescription("Completar: " + literal).assertIsNotEnabled()
            count("pending", 2); count("completed", 2)
            compose.runOnUiThread { held.complete(Unit); rows.heldWrite = null }
            ready(vm)
            val completed = TaskOperations.setCompleted(initial, owner.uid, "move", true)
            assertEquals(completed, vm.state.value.tasks)
            assertEquals(listOf("move" to true), rows.actions)
            assertEquals(1, rows.writes)
            assertTrue(vm.state.value.confirmed)
            wait("personality-feedback")
            compose.onNodeWithText("Tarea completada. Estadísticamente improbable, pero confirmado.").assertIsDisplayed()
            count("pending", 1); count("completed", 3); card("move", true)
            node("kanban-card-pending-move").assertDoesNotExist()
            visibleTouch("move", true, literal, density); ready(vm)
            val reopened = TaskOperations.setCompleted(completed, owner.uid, "move", false)
            assertEquals(reopened, vm.state.value.tasks)
            assertEquals(listOf("move" to true, "move" to false), rows.actions)
            assertEquals(2, rows.writes)
            assertTrue(vm.state.value.confirmed)
            wait("personality-feedback")
            compose.onNodeWithText("Tarea reabierta. La gloria fue fugaz.").assertIsDisplayed()
            assertEquals(fractionalDue, vm.state.value.tasks.single { it.id == "move" }.dueDate)
            count("pending", 2); count("completed", 2); card("move", false)
            node("kanban-card-completed-move").assertDoesNotExist()
            proof("kanban-move-contract.json", """{"widthDp":320,"fontScale":1.5,"forbiddenOrder":true,"bothLanesReachable":true,"fullTargets48Dp":true,"heldWriteNoOptimisticMove":true,"realConfirmedReceipts":2,"physicalMoves":2,"exactCompletionActions":2,"confirmedCanonicalOrder":true,"identityTimestampDueNanosPreserved":true,"productionData":false}""")
        } finally { compose.runOnUiThread { store.clear() }; TaskThemePreferences.write(context, original) }
    }

    @Test fun literalSearchScopesBothLanesAndSameLeaseRestoresBoardWithoutNavigationWrites() {
        val store = ViewModelStore(); val rows = Rows(owner, fixture())
        lateinit var vm: TaskifyViewModel
        compose.runOnUiThread { vm = model(store, Session(owner), rows) }
        try {
            val restore = StateRestorationTester(compose)
            restore.setContent { TaskifyApp(vm, calendarTime = { clock }) }
            ready(vm); val initial = vm.state.value.tasks.toList(); board()
            submitQuery("  a+B  ")
            scroll("result-count").assertTextEquals("2 tareas")
            count("pending", 1); count("completed", 1)
            card("move", false); compose.onNodeWithText(literal).assertIsDisplayed()
            card("done", true); compose.onNodeWithText(literalDone).assertIsDisplayed()
            node("task-first").assertDoesNotExist()
            restore.emulateSavedInstanceStateRestore()
            scroll("kanban-title")
            scroll("search")
            assertEquals("  a+B  ", node("search").fetchSemanticsNode().config[SemanticsProperties.EditableText].text)
            card("move", false); card("done", true)
            submitQuery("No existe esta tarea")
            scroll("result-count").assertTextEquals("0 tareas")
            count("pending", 0); count("completed", 0)
            scroll("kanban-empty-pending").assertTextEquals("Ninguna tarea coincide en esta columna.")
            scroll("kanban-empty-completed").assertTextEquals("Ninguna tarea coincide en esta columna.")
            node("kanban-unavailable").assertDoesNotExist()
            scroll("clear-search").performClick(); compose.waitUntil(20_000) { noIme() }
            count("pending", 2); count("completed", 2)
            view("view-list"); scroll("result-count").assertTextEquals("2 tareas")
            node("kanban-title").assertDoesNotExist()
            view("view-calendar"); scroll("calendar-title")
            node("kanban-title").assertDoesNotExist()
            board(); node("history").performClick(); scroll("history-kanban-fixture")
            node("kanban-title").assertDoesNotExist()
            node("pending").performClick(); scroll("kanban-title")
            count("pending", 2); count("completed", 2)
            assertEquals(initial, vm.state.value.tasks); assertEquals(0, rows.writes)
            assertNull(vm.state.value.feedback); node("personality-feedback").assertDoesNotExist()
            proof("kanban-navigation-contract.json", """{"literalSearchBothLanes":true,"literalMetacharacters":true,"bothEmptyDistinct":true,"sameLeaseRestore":true,"queryRestoredExactly":true,"listCalendarHistoryCoexist":true,"navigationWrites":0,"productionData":false}""")
        } finally { compose.runOnUiThread { store.clear() } }
    }

    @Test fun staleBoardPreservesHistoricalRowsButRevokesCapturedMoveAndNewLeaseNeverInheritsProjection() {
        val firstStore = ViewModelStore(); val nextStore = ViewModelStore(); val otherStore = ViewModelStore()
        val session = Session(owner)
        val rows = Rows(owner, fixture())
        val nextOwner = owner.copy(lease = 2)
        val otherOwner = owner.copy(uid = "synthetic-other-kanban-owner", lease = 3)
        val nextRows = Rows(nextOwner, listOf(task("move", "Tarea nueva sesión", false, 1.0, nextOwner))).apply { fail = true }
        val otherRows = Rows(otherOwner, listOf(task("other", "Tarea otra cuenta", true, 1.0, otherOwner)))
        lateinit var first: TaskifyViewModel; lateinit var next: TaskifyViewModel; lateinit var other: TaskifyViewModel
        compose.runOnUiThread {
            first = model(firstStore, session, rows)
            next = model(nextStore, Session(nextOwner), nextRows)
            other = model(otherStore, Session(otherOwner), otherRows)
        }
        val selected = mutableStateOf(first)
        try {
            compose.setContent { TaskifyApp(selected.value, calendarTime = { clock }) }
            ready(first); board(); card("move", false)
            val before = first.state.value.tasks.toList()
            val originalEpoch = first.state.value.readInvalidationEpoch
            val queued = checkNotNull(compose.onNodeWithContentDescription("Completar: " + literal).assertIsEnabled()
                .fetchSemanticsNode().config[SemanticsActions.OnClick].action)
            compose.runOnUiThread { rows.staleThenFresh(); queued() }
            ready(first)
            assertTrue(first.state.value.readInvalidationEpoch > originalEpoch)
            assertEquals(0, rows.writes); assertEquals(before, first.state.value.tasks)
            val stamp = checkNotNull(first.state.value.lastConfirmedAt)
            compose.runOnUiThread { rows.fail = true; rows.error() }
            compose.waitUntil(20_000) { first.state.value.tasksStale && !first.state.value.loaded }
            assertEquals(before, first.state.value.tasks); assertEquals(stamp, first.state.value.lastConfirmedAt)
            scroll("last-confirmed").assertTextContains("Solo lectura", substring = true)
            count("pending", 2); count("completed", 2)
            card("move", false)
            compose.onNodeWithContentDescription("Completar: " + literal).assertIsNotEnabled()
            node("task-menu-move").assertIsNotEnabled(); node("add-task").assertIsNotEnabled()
            node("personality-feedback").assertDoesNotExist()
            scroll("last-confirmed"); capture("kanban-stale.png")
            submitQuery("Sin coincidencias")
            scroll("kanban-empty-pending").assertTextEquals("No había coincidencias en esta columna en la última lectura confirmada.")
            scroll("kanban-empty-completed").assertTextEquals("No había coincidencias en esta columna en la última lectura confirmada.")
            node("kanban-unavailable").assertDoesNotExist()
            scroll("clear-search").performClick()
            val delayed = checkNotNull(rows.late)
            // The earlier queued semantics action was invoked in the same UI
            // turn while attached. After scrolling/signout Compose disposes
            // that Modifier; deliver only the retained SDK observer here.
            // Direct old-lease action admission is tested at the actual model
            // boundary (TaskKanbanTest), not via a detached framework wrapper.
            compose.runOnUiThread { session.lose(); delayed(before, null, false) }
            wait("signed-out")
            assertTrue(first.state.value.tasks.isEmpty()); assertNull(first.state.value.lastConfirmedAt)
            node("kanban-title").assertDoesNotExist()
            compose.runOnUiThread { selected.value = next; delayed(before, null, false) }
            compose.waitUntil(20_000) { next.state.value.error != null && !next.state.value.loading }
            node("kanban-title").assertDoesNotExist()
            board(); scroll("kanban-unavailable").assertTextEquals("No hay una lista confirmada para mostrar el tablero.")
            node("kanban-empty-pending").assertDoesNotExist(); node("kanban-empty-completed").assertDoesNotExist()
            assertNull(next.state.value.lastConfirmedAt)
            compose.runOnUiThread { nextRows.fail = false }
            scroll("retry").performClick(); ready(next)
            count("pending", 1); count("completed", 0)
            scroll("kanban-empty-completed").assertTextEquals("Sin tareas en esta columna.")
            card("move", false)
            compose.onNodeWithText("Tarea nueva sesión").assertIsDisplayed()
            compose.onAllNodesWithText(literal).assertCountEquals(0)
            compose.runOnUiThread { selected.value = other; delayed(before, null, false) }
            ready(other); node("kanban-title").assertDoesNotExist()
            board(); count("pending", 0); count("completed", 1); card("other", true)
            assertEquals(0, rows.writes + nextRows.writes + otherRows.writes)
            proof("kanban-stale-contract.json", """{"sameTurnStaleGenerationRejectsQueuedAction":true,"lastConfirmedTimestampRetained":true,"historicalBoardReadOnly":true,"historicalEmpty":true,"ownerLossClears":true,"oldObserverRejected":true,"sameUidNewLeaseResetsBoard":true,"coldUnavailableNotEmpty":true,"explicitRetryFreshOnly":true,"differentOwnerIsolated":true,"writes":0,"productionData":false}""")
        } finally { compose.runOnUiThread { firstStore.clear(); nextStore.clear(); otherStore.clear() } }
    }

    @Test fun wideBoardShowsTwoActualSideBySideColumnsAndAllControlsStayReachable() {
        val original = TaskThemePreferences.read(context)
        TaskThemePreferences.write(context, TaskTheme.DARK)
        val store = ViewModelStore()
        val records = listOf(task("wide-p", "Columna pendiente", false, 1.0), task("wide-c", "Columna completada", true, 1.0))
        val rows = Rows(owner, records)
        lateinit var vm: TaskifyViewModel
        compose.runOnUiThread { vm = model(store, Session(owner), rows) }
        var density = 1f
        try {
            compose.setContent {
                DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(DpSize(720.dp, 640.dp)) then
                    DeviceConfigurationOverride.FontScale(1f)) {
                    val actual = LocalDensity.current.density
                    SideEffect { density = actual }
                    TaskifyApp(vm, calendarTime = { clock })
                }
            }
            ready(vm); board(); scroll("kanban-layout-wide")
            count("pending", 1); count("completed", 1)
            card("wide-p", false)
            val left = node("kanban-card-pending-wide-p").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            val right = node("kanban-card-completed-wide-c").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
            assertTrue("Two real nonoverlapping columns: $left / $right", left.right <= right.left && left.bottom > right.top && right.bottom > left.top)
            target(compose.onNodeWithContentDescription("Completar: Columna pendiente"), density)
            target(compose.onNodeWithContentDescription("Volver a pendiente: Columna completada"), density)
            target(node("task-menu-wide-p"), density); target(node("task-menu-wide-c"), density)
            assertEquals(records, vm.state.value.tasks); assertEquals(0, rows.writes)
            capture("kanban-wide.png")
            proof("kanban-wide-contract.json", """{"widthDp":720,"fontScale":1,"twoSimultaneousColumns":true,"nonOverlappingCards":true,"actualControls48Dp":true,"writes":0,"productionData":false}""")
        } finally { compose.runOnUiThread { store.clear() }; TaskThemePreferences.write(context, original) }
    }
}
