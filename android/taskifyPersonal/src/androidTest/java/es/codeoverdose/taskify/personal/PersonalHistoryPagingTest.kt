package es.codeoverdose.taskify.personal

import android.content.Context
import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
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
import es.codeoverdose.taskify.demo.TaskInstant
import es.codeoverdose.taskify.demo.TaskRecord
import kotlinx.coroutines.CompletableDeferred
import java.io.File
import java.util.Locale
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

/** Test-only server paging; callers only obtain an opaque cursor from a read.
 * These exact query anchors are scoped to their adapter, owner ticket and
 * history window; no cursor is reconstructed from presentation order. */
internal class SyntheticHistoryPages(private val identity: ClientIdentity, initial: List<HistoryRecord>) {
    private val marker = Any()
    private data class Cursor(val marker: Any, val ticket: SessionTicket, val window: HistoryWindow,
        val boundary: HistoryRecord) : HistoryCursor
    data class Request(val ticket: SessionTicket, val window: HistoryWindow, val after: HistoryCursor?, val limit: Int)
    private data class Live(val request: Request, val callback: (HistorySegment?, Exception?, Boolean) -> Unit)
    companion object {
        val rawOrder = compareByDescending<HistoryRecord> { it.timestamp.seconds }
            .thenByDescending { it.timestamp.nanoseconds }.thenByDescending { it.id }
    }
    var records = initial
    val reads = mutableListOf<Request>()
    val watches = mutableListOf<Request>()
    private var live: Live? = null
    val active: Int get() = if (live == null) 0 else 1
    var maxActive = 0
        private set
    var late: ((HistorySegment?, Exception?, Boolean) -> Unit)? = null
        private set
    var holdRead: CompletableDeferred<Unit>? = null
    var failNextRead = false
    var cachedInitial = false
    var holdInitial = false

    fun ordered(window: HistoryWindow): List<HistoryRecord> = records.filter {
        it.userId == identity.uid &&
            (it.timestamp.seconds > window.cutoff.seconds ||
                it.timestamp.seconds == window.cutoff.seconds && it.timestamp.nanoseconds >= window.cutoff.nanoseconds)
    }.sortedWith(rawOrder)

    private fun checkRequest(request: Request) {
        check(request.ticket.uid == identity.uid && request.ticket.lease == identity.lease)
        check(request.limit in HISTORY_PAGE_SIZE..HISTORY_SEGMENT_MAX && request.limit % HISTORY_PAGE_SIZE == 0)
        request.after?.let {
            val cursor = it as Cursor
            check(cursor.marker === marker && cursor.ticket == request.ticket && cursor.window == request.window)
        }
    }
    fun segment(request: Request): HistorySegment {
        checkRequest(request)
        val eligible = ordered(request.window).filter {
            val anchor = (request.after as? Cursor)?.boundary
            anchor == null || rawOrder.compare(it, anchor) > 0
        }
        val slice = eligible.take(request.limit)
        val more = eligible.size > request.limit
        return HistorySegment(slice, more, if (more) Cursor(marker, request.ticket, request.window, slice.last()) else null)
    }
    suspend fun read(ticket: SessionTicket, window: HistoryWindow, after: HistoryCursor?, limit: Int): HistorySegment {
        val request = Request(ticket, window, after, limit)
        checkRequest(request); reads += request
        holdRead?.let { gate -> holdRead = null; gate.await() }
        if (failNextRead) { failNextRead = false; kotlin.error("Synthetic history read failure") }
        return segment(request)
    }
    fun watch(ticket: SessionTicket, window: HistoryWindow, after: HistoryCursor?, limit: Int,
        callback: (HistorySegment?, Exception?, Boolean) -> Unit): ClientSubscription {
        val request = Request(ticket, window, after, limit)
        checkRequest(request); watches += request
        check(live == null) { "Only one active segment listener allowed" }
        val subscription = Live(request, callback)
        live = subscription; late = callback
        maxActive = maxOf(maxActive, active)
        if (!holdInitial) callback(segment(request), null, cachedInitial)
        return ClientSubscription { if (live === subscription) live = null }
    }
    fun fresh() { checkNotNull(live).let { it.callback(segment(it.request), null, false) } }
    fun cached() { checkNotNull(live).let { it.callback(segment(it.request), null, true) } }
    fun error() { checkNotNull(live).callback(null, IllegalStateException("Synthetic history watch failure"), false) }
}

@OptIn(ExperimentalTestApi::class)
class PersonalHistoryPagingTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val owner = ClientIdentity("synthetic-history-paging-owner", PERSONAL_GOOGLE_KEY, 1)

    private fun history(identity: ClientIdentity, count: Int): List<HistoryRecord> {
        val stamp = TaskInstant.now()
        // Multiple exact ties as well as different nanos in the same second.
        // Input reverse chronology cannot accidentally pass the ordering check.
        return List(count) { i ->
            HistoryRecord(String.format(Locale.ROOT, "page-%04d", i), identity.uid, "Task edited",
                "Historial sintético " + i, TaskInstant(stamp.seconds - i / 12, (i % 12 / 3) * 1000))
        }.reversed()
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
        override suspend fun login(key: String): ClientIdentity = error("No login in synthetic history")
        override fun signOut(expected: ClientIdentity) { if (identity == expected) lose() }
        fun lose() { identity = null; observers.toList().forEach { it(null) } }
    }
    private class Repository(private val identity: ClientIdentity, val pages: SyntheticHistoryPages) : ClientTaskRepository {
        var writes = 0
            private set
        private fun admit(ticket: SessionTicket) { check(ticket.uid == identity.uid && ticket.lease == identity.lease) }
        override fun hasRecovery(ticket: SessionTicket): Boolean { admit(ticket); return false }
        override fun recover(ticket: SessionTicket): Boolean { admit(ticket); return false }
        override suspend fun list(ticket: SessionTicket): List<TaskRecord> { admit(ticket); return emptyList() }
        override fun watch(ticket: SessionTicket, changed: (List<TaskRecord>?, Exception?, Boolean) -> Unit): ClientSubscription {
            admit(ticket); return ClientSubscription {}
        }
        override suspend fun listHistory(ticket: SessionTicket, cutoff: TaskInstant): List<HistoryRecord> =
            error("Product must not call legacy all-history list")
        override fun watchHistory(ticket: SessionTicket, cutoff: TaskInstant, changed: (List<HistoryRecord>?, Exception?, Boolean) -> Unit): ClientSubscription =
            error("Product must not call legacy all-history watch")
        override suspend fun readHistorySegment(ticket: SessionTicket, window: HistoryWindow, after: HistoryCursor?, limit: Int): HistorySegment =
            pages.read(ticket, window, after, limit)
        override fun watchHistorySegment(ticket: SessionTicket, window: HistoryWindow, after: HistoryCursor?, limit: Int,
            changed: (HistorySegment?, Exception?, Boolean) -> Unit): ClientSubscription = pages.watch(ticket, window, after, limit, changed)
        override suspend fun create(ticket: SessionTicket, text: String, due: TaskInstant?): String { admit(ticket); writes++; error("No task write") }
        override suspend fun edit(ticket: SessionTicket, id: String, text: String, due: TaskInstant?, changeDue: Boolean) { admit(ticket); writes++; error("No task write") }
        override suspend fun setCompleted(ticket: SessionTicket, id: String, completed: Boolean) { admit(ticket); writes++; error("No task write") }
        override suspend fun reorder(ticket: SessionTicket, plan: PendingOrderPlan) { admit(ticket); writes++; error("No task write") }
        override suspend fun delete(ticket: SessionTicket, id: String) { admit(ticket); writes++; error("No task write") }
    }

    private fun model(store: ViewModelStore, session: Session, repo: Repository): TaskifyViewModel =
        ViewModelProvider.create(store, viewModelFactory { initializer {
            TaskifyViewModel(ClientProfile.PERSONAL_FIXTURE, existingBackendFactory = { ClientBackend(session, repo) }) { error("No cold backend") }
        } })[TaskifyViewModel::class]
    private fun node(tag: String) = compose.onNodeWithTag(tag)
    private fun wait(tag: String) = compose.waitUntil(20_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    private fun scroll(tag: String): SemanticsNodeInteraction {
        node("firebase-list").performScrollToNode(hasTestTag(tag))
        return node(tag).assertIsDisplayed()
    }
    private fun ready(vm: TaskifyViewModel) = compose.waitUntil(20_000) {
        vm.state.value.loaded && compose.onAllNodes(hasTestTag("add-task") and isEnabled()).fetchSemanticsNodes().isNotEmpty()
    }
    private fun page(vm: TaskifyViewModel, segment: Int, limit: Int, size: Int) {
        compose.waitUntil(20_000) {
            val s = vm.state.value
            s.historyLoaded && !s.historyLoading && !s.historyStale && s.historySegment == segment &&
                s.historyLimit == limit && s.history.size == size
        }
        compose.waitForIdle()
    }
    private fun target(n: SemanticsNodeInteraction, density: Float) {
        val bounds = n.assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue("Full history target 48dp: " + bounds, bounds.width >= 48 * density - 1 && bounds.height >= 48 * density - 1)
    }
    private fun evidence() = File(context.getExternalFilesDir(null), "evidence").apply { mkdirs() }
    private fun capture(name: String) {
        compose.waitForIdle()
        val bitmap = compose.onRoot().captureToImage().asAndroidBitmap()
        File(evidence(), name).outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        bitmap.recycle()
    }
    private fun proof(name: String, json: String) = File(evidence(), name).writeText(json)

    @Test fun moreThan500TraversesExactlyOnceInThreeBoundedSegmentsWithLocalSearchAndNoWrites() {
        val original = TaskThemePreferences.read(context)
        TaskThemePreferences.write(context, TaskTheme.DARK)
        val store = ViewModelStore()
        val records = history(owner, 613)
        val foreign = history(owner.copy(uid = "foreign-history-owner"), 1)
        val outside = HistoryRecord("ancient", owner.uid, "Task edited", "Out of window", TaskInstant(1, 0))
        val pages = SyntheticHistoryPages(owner, records + foreign + outside)
        val repo = Repository(owner, pages)
        lateinit var vm: TaskifyViewModel
        compose.runOnUiThread { vm = model(store, Session(owner), repo) }
        var density = 1f
        try {
            compose.setContent {
                DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(DpSize(320.dp, 640.dp)) then
                    DeviceConfigurationOverride.FontScale(1.5f)) {
                    val actual = LocalDensity.current.density; SideEffect { density = actual }
                    TaskifyApp(vm)
                }
            }
            ready(vm); node("history").performClick(); page(vm, 1, 50, 50)
            val initial = pages.reads.single().window
            val expected = records.sortedWith(SyntheticHistoryPages.rawOrder)
            val seen = mutableListOf<String>()
            assertEquals(expected.take(50), vm.state.value.history)
            assertEquals(initial.cutoff, vm.state.value.historyCutoff)
            assertTrue(vm.state.value.historyHasMore)
            scroll("history-scope").assertTextEquals("Tramo 1 · Cargados: 50")
            target(scroll("history-more").assertIsEnabled().assertTextEquals("Cargar anteriores"), density)
            target(scroll("history-retry").assertIsEnabled(), density)
            node("toggle-search").performClick(); scroll("search").performTextInput("sin coincidencias únicas")
            node("search").performImeAction()
            scroll("history-segment-no-matches").assertTextEquals("Sin coincidencias en los registros cargados de este tramo.")
            node("history-empty").assertDoesNotExist()
            target(scroll("history-more").assertIsEnabled(), density)
            scroll("history-more").performClick(); page(vm, 1, 100, 100)
            scroll("history-segment-no-matches")
            scroll("clear-search").performClick()
            for (segment in 1..3) {
                val start = (segment - 1) * HISTORY_SEGMENT_MAX
                val initialLimit = if (segment == 1) 100 else 50
                for (limit in initialLimit..250 step 50) {
                    val size = minOf(limit, expected.size - start)
                    page(vm, segment, limit, size)
                    val state = vm.state.value
                    assertEquals(expected.drop(start).take(limit), state.history)
                    assertEquals(size, state.history.map { it.id }.distinct().size)
                    assertEquals(initial.cutoff, state.historyCutoff)
                    assertEquals(1, pages.active)
                    assertTrue(state.history.size <= HISTORY_SEGMENT_MAX)
                    if (start + size == expected.size || limit == HISTORY_SEGMENT_MAX) break
                    assertTrue(state.historyHasMore)
                    scroll("history-more").assertIsEnabled().performClick()
                }
                val state = vm.state.value
                seen += state.history.map { it.id }
                val visible = state.history.first()
                scroll("history-" + visible.id)
                compose.onNodeWithText(visible.taskText).assertIsDisplayed()
                if (segment == 1) {
                    scroll("history-scope").assertTextEquals("Tramo 1 · Cargados: 250")
                    capture("history-segment-320.png")
                    target(scroll("history-more").assertIsEnabled().assertTextEquals("Mostrar tramo anterior"), density)
                    capture("history-more-320.png")
                }
                if (segment < 3) scroll("history-more").performClick()
            }
            assertEquals(expected.map { it.id }, seen)
            assertEquals(613, seen.distinct().size)
            assertFalse(vm.state.value.historyHasMore)
            scroll("history-end")
            node("history-more").assertDoesNotExist()
            assertTrue(pages.reads.all { it.window == initial })
            assertEquals(1, pages.maxActive)
            assertEquals(0, repo.writes)
            scroll("history-retry").performClick(); page(vm, 1, 50, 50)
            assertEquals(expected.take(50), vm.state.value.history)
            assertEquals(initial.cutoff, vm.state.value.historyCutoff)
            assertNotEquals(initial.id, pages.reads.last().window.id)
            assertNull(pages.reads.last().after)
            assertEquals(0, repo.writes)
            proof("history-paging-contract.json", """{"syntheticRows":613,"allOnceInRawServerOrder":true,"progressive50":true,"maxLoaded250":true,"oneActiveListener":true,"threeSegments":true,"localSearchRetainsMore":true,"sameWindowCutoffRefresh":true,"actual320Dp150Percent":true,"full48DpNavigation":true,"writes":0}""")
        } finally { compose.runOnUiThread { store.clear() }; TaskThemePreferences.write(context, original) }
    }

    @Test fun unconfirmedCachedAndDelayedReadsCannotPublishOrQueueMoreAndPauseRequiresDeliberateRefresh() {
        val original = TaskThemePreferences.read(context)
        TaskThemePreferences.write(context, TaskTheme.DARK)
        val store = ViewModelStore(); val records = history(owner, 120)
        val pages = SyntheticHistoryPages(owner, records).apply { cachedInitial = true }
        val repo = Repository(owner, pages); val session = Session(owner)
        lateinit var vm: TaskifyViewModel
        compose.runOnUiThread { vm = model(store, session, repo) }
        try {
            compose.setContent {
                DeviceConfigurationOverride(DeviceConfigurationOverride.ForcedSize(DpSize(320.dp, 640.dp)) then
                    DeviceConfigurationOverride.FontScale(1.5f)) { TaskifyApp(vm) }
            }
            ready(vm); node("history").performClick()
            compose.waitUntil(20_000) { pages.watches.size == 1 }
            assertFalse(vm.state.value.historyLoaded)
            assertNull(vm.state.value.historyLastConfirmedAt)
            assertTrue(vm.state.value.history.isEmpty())
            node("history-empty").assertDoesNotExist()
            compose.runOnUiThread { pages.cachedInitial = false; pages.fresh() }
            page(vm, 1, 50, 50)
            val first = vm.state.value.history.toList()
            val initial = pages.reads.first().window
            val stamp = checkNotNull(vm.state.value.historyLastConfirmedAt)
            val oldCallback = checkNotNull(pages.late)
            val oldPayload = pages.segment(pages.watches.last())
            val gate = CompletableDeferred<Unit>()
            compose.runOnUiThread { pages.holdRead = gate }
            scroll("history-more").performClick()
            compose.waitUntil(20_000) { pages.reads.size == 2 && vm.state.value.historyLoading }
            assertFalse(vm.state.value.canLoadOlderHistory)
            val more = compose.onAllNodesWithTag("history-more").fetchSemanticsNodes()
            if (more.isNotEmpty()) node("history-more").assertIsNotEnabled()
            // Simulate two queued clicks whose original enabled callback already
            // escaped composition before the first loading frame; both must no-op.
            compose.runOnUiThread {
                vm.loadOlderHistory(); vm.loadOlderHistory()
                oldCallback(oldPayload, null, false)
            }
            assertTrue(vm.state.value.historyLoading)
            assertEquals(first, vm.state.value.history)
            assertEquals(stamp, vm.state.value.historyLastConfirmedAt)
            assertEquals(2, pages.reads.size)
            compose.runOnUiThread { gate.complete(Unit) }
            page(vm, 1, 100, 100)
            val expanded = vm.state.value.history.toList()
            val expandedStamp = checkNotNull(vm.state.value.historyLastConfirmedAt)
            compose.runOnUiThread { oldCallback(null, IllegalStateException("Retired watch error"), false) }
            assertTrue(vm.state.value.historyLoaded)
            assertEquals(expanded, vm.state.value.history)
            assertEquals(expandedStamp, vm.state.value.historyLastConfirmedAt)
            compose.runOnUiThread { pages.error() }
            compose.waitUntil(20_000) { vm.state.value.historyStale && vm.state.value.historyError }
            assertEquals(expanded, vm.state.value.history)
            assertEquals(expandedStamp, vm.state.value.historyLastConfirmedAt)
            scroll("history-last-confirmed")
            val staleMore = compose.onAllNodesWithTag("history-more").fetchSemanticsNodes()
            if (staleMore.isNotEmpty()) node("history-more").assertIsNotEnabled()
            capture("history-stale-320.png")
            compose.runOnUiThread { pages.failNextRead = true }
            scroll("history-retry").performClick()
            compose.waitUntil(20_000) { !vm.state.value.historyLoading && vm.state.value.historyError }
            assertEquals(expanded, vm.state.value.history)
            assertEquals(expandedStamp, vm.state.value.historyLastConfirmedAt)
            scroll("history-retry").performClick(); page(vm, 1, 50, 50)
            assertEquals(initial.cutoff, vm.state.value.historyCutoff)
            val beforePause = pages.reads.size
            val pausedCallback = checkNotNull(pages.late)
            val pausedPayload = pages.segment(pages.watches.last())
            compose.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
            compose.waitUntil(20_000) { pages.active == 0 && vm.state.value.historyStale }
            compose.runOnUiThread { pausedCallback(pausedPayload, null, false) }
            assertTrue(vm.state.value.historyStale)
            compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            scroll("history-last-confirmed")
            assertEquals(beforePause, pages.reads.size)
            scroll("history-retry").performClick(); page(vm, 1, 50, 50)
            assertEquals(1, pages.active)
            val prior = vm.state.value.history.toList()
            val priorStamp = checkNotNull(vm.state.value.historyLastConfirmedAt)
            compose.runOnUiThread {
                val changedId = prior.first().id
                pages.records = pages.records.map { if (it.id == changedId) it.copy(taskText = "Cambio remoto") else it }
                pages.fresh()
            }
            compose.waitUntil(20_000) { vm.state.value.historyChanged && vm.state.value.historyStale }
            assertEquals(prior, vm.state.value.history)
            assertEquals(priorStamp, vm.state.value.historyLastConfirmedAt)
            assertFalse(vm.state.value.canLoadOlderHistory)
            scroll("history-changed")
            scroll("history-retry").performClick(); page(vm, 1, 50, 50)
            assertEquals("Cambio remoto", vm.state.value.history.first().taskText)
            node("pending").performClick()
            compose.waitUntil(20_000) { pages.active == 0 }
            assertTrue(vm.state.value.history.isEmpty())
            assertNull(vm.state.value.historyCutoff)
            assertEquals(0, repo.writes)
            proof("history-read-continuity-contract.json", """{"cachedInitialNotConfirmed":true,"inflightMoreNotDuplicated":true,"oldWatchIgnored":true,"historicalRowsTimestampOnFailure":true,"retryNotPartial":true,"pauseClosesSegment":true,"resumeRequiresRefresh":true,"changedBoundaryFreezes":true,"leavingHistoryClears":true,"writes":0}""")
        } finally { compose.runOnUiThread { store.clear() }; TaskThemePreferences.write(context, original) }
    }

    @Test fun terminalLookaheadChangeAndFirstWatchMismatchDoNotPublishNewHistoryUntilExplicitRetry() {
        val store = ViewModelStore()
        val pages = SyntheticHistoryPages(owner, history(owner, 50)).apply { holdInitial = true }
        val repo = Repository(owner, pages)
        lateinit var vm: TaskifyViewModel
        compose.runOnUiThread { vm = model(store, Session(owner), repo) }
        try {
            compose.setContent { TaskifyApp(vm) }
            ready(vm); node("history").performClick()
            compose.waitUntil(20_000) { pages.watches.size == 1 }
            val candidate = pages.segment(pages.watches.last())
            assertFalse(candidate.hasMore)
            compose.runOnUiThread {
                // Identical visible prefix, only the sentinel changes: a newly
                // discovered older row makes this first read/listen pair incoherent.
                val oldest = candidate.rows.last().timestamp
                pages.records = pages.records + HistoryRecord("tail-new", owner.uid, "Task edited",
                    "Nuevo registro anterior", TaskInstant(oldest.seconds - 1, 0))
                pages.holdInitial = false
                pages.fresh()
            }
            compose.waitUntil(20_000) { vm.state.value.historyChanged && !vm.state.value.historyLoading }
            assertTrue(vm.state.value.history.isEmpty()); assertFalse(vm.state.value.historyLoaded)
            assertNull(vm.state.value.historyLastConfirmedAt)
            assertFalse(vm.state.value.historyHasMore); assertEquals(0, pages.active)
            scroll("history-changed")
            node("history-empty").assertDoesNotExist()
            scroll("history-retry").performClick(); page(vm, 1, 50, 50)
            assertEquals(candidate.rows, vm.state.value.history); assertTrue(vm.state.value.historyHasMore)
            scroll("history-more").performClick(); page(vm, 1, 100, 51)
            assertFalse(vm.state.value.historyHasMore)
            scroll("history-end")
            val last = vm.state.value.history.toList()
            val stamp = checkNotNull(vm.state.value.historyLastConfirmedAt)
            compose.runOnUiThread {
                pages.records = pages.records.filterNot { it.id == "tail-new" }
                pages.fresh()
            }
            compose.waitUntil(20_000) { vm.state.value.historyChanged && vm.state.value.historyStale }
            assertEquals(last, vm.state.value.history); assertEquals(stamp, vm.state.value.historyLastConfirmedAt)
            assertEquals(0, pages.active); assertFalse(vm.state.value.canLoadOlderHistory)
            scroll("history-changed"); node("history-empty").assertDoesNotExist()
            assertEquals(0, repo.writes)
            proof("history-boundary-contract.json", """{"firstReadListenMismatchNotPublished":true,"sentinelOnlyDifferenceDetected":true,"explicitRetryRestartsHead":true,"terminalDeletionFreezesPriorRows":true,"writes":0}""")
        } finally { compose.runOnUiThread { store.clear() } }
    }

    @Test fun leaseLossDuringPendingOlderReadRejectsBothReadAndOldListenerAndNewLeaseStartsAtHead() {
        val firstStore = ViewModelStore(); val secondStore = ViewModelStore()
        val session = Session(owner)
        val pages = SyntheticHistoryPages(owner, history(owner, 120))
        val repo = Repository(owner, pages)
        val next = owner.copy(lease = 2)
        val nextPages = SyntheticHistoryPages(next, history(next, 17).map { it.copy(taskText = "Nueva sesión " + it.id) })
        val nextRepo = Repository(next, nextPages)
        lateinit var first: TaskifyViewModel; lateinit var second: TaskifyViewModel
        compose.runOnUiThread {
            first = model(firstStore, session, repo)
            second = model(secondStore, Session(next), nextRepo)
        }
        val selected = mutableStateOf(first)
        try {
            compose.setContent { TaskifyApp(selected.value) }
            ready(first); node("history").performClick(); page(first, 1, 50, 50)
            val abandoned = checkNotNull(pages.late)
            val oldPayload = pages.segment(pages.watches.last())
            val gate = CompletableDeferred<Unit>()
            compose.runOnUiThread { pages.holdRead = gate }
            scroll("history-more").performClick()
            compose.waitUntil(20_000) { pages.reads.size == 2 && first.state.value.historyLoading }
            compose.runOnUiThread {
                session.lose()
                gate.complete(Unit)
                abandoned(oldPayload, null, false)
            }
            wait("signed-out")
            assertEquals(0, pages.active); assertTrue(first.state.value.history.isEmpty())
            assertNull(first.state.value.historyLastConfirmedAt); assertNull(first.state.value.historyCutoff)
            assertFalse(first.state.value.historyLoading)
            compose.runOnUiThread { selected.value = second }
            ready(second); node("history").performClick(); page(second, 1, 50, 17)
            assertEquals(nextPages.records.sortedWith(SyntheticHistoryPages.rawOrder), second.state.value.history)
            assertFalse(second.state.value.historyHasMore)
            scroll("history-end")
            assertEquals(1, nextPages.reads.size)
            assertNull(nextPages.reads.single().after)
            assertNotEquals(pages.reads.first().window.id, nextPages.reads.single().window.id)
            assertEquals(0, repo.writes + nextRepo.writes)
            proof("history-owner-contract.json", """{"inflightOlderReadCancelledOnLeaseLoss":true,"oldWatchCannotPublish":true,"sameUidNewLeaseRestartsHead":true,"newWindowAndNoCarryoverCursor":true,"writes":0}""")
        } finally { compose.runOnUiThread { firstStore.clear(); secondStore.clear() } }
    }
}
