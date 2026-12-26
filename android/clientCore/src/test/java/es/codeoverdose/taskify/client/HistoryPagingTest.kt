package es.codeoverdose.taskify.client

import es.codeoverdose.taskify.demo.TaskInstant
import es.codeoverdose.taskify.demo.TaskRecord
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.*
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
class HistoryPagingTest {
    private val owner = ClientIdentity("history-synthetic", PERSONAL_GOOGLE_KEY, 1)
    private val time = TaskInstant.now()
    private fun rows(count: Int) = List(count) { i -> HistoryRecord("id-%04d".format(count - i), owner.uid, "Task created", "Synthetic row $i", time) }
    private class Session(private var identity: ClientIdentity?) : ClientSession {
        var listener: ((ClientIdentity?) -> Unit)? = null
        override fun current() = identity
        override fun claim() = identity
        override fun observe(changed: (ClientIdentity?) -> Unit): ClientSubscription { listener = changed; changed(identity); return ClientSubscription { listener = null } }
        override suspend fun login(key: String): ClientIdentity = error("Fixture established only")
        override fun signOut(expected: ClientIdentity) { if (identity == expected) { identity = null; listener?.invoke(null) } }
    }
    private class Rows(var records: List<HistoryRecord>) : ClientTaskRepository {
        private data class Cursor(val source: Any,val ticket: SessionTicket,val window: HistoryWindow,val index: Int) : HistoryCursor
        data class Call(val window: HistoryWindow,val limit: Int,val after:Int)
        val calls = mutableListOf<Call>()
        var readLatch: CompletableDeferred<Unit>? = null
        var readError = false
        var cacheFirst = false
        var firstMismatch = false
        var active = 0; var maxActive = 0; var writes = 0
        val late = mutableListOf<(HistorySegment?, Exception?, Boolean) -> Unit>()
        var current: ((HistorySegment?, Exception?, Boolean) -> Unit)? = null
        private var currentSlice: HistorySegment? = null
        fun echo() { current?.invoke(currentSlice, null, false) }
        fun change() { val old = checkNotNull(currentSlice); current?.invoke(old.copy(rows = old.rows.mapIndexed { i, row -> if(i==0) row.copy(taskText="Changed known row") else row }), null, false) }
        fun stale() { current?.invoke(null, null, true) }
        private fun slice(ticket: SessionTicket, window: HistoryWindow, after: HistoryCursor?, limit: Int): HistorySegment {
            require(validHistorySegmentLimit(limit)); val cursor=after as? Cursor
            if(after!=null) require(cursor!=null && cursor.source===this && cursor.ticket==ticket && cursor.window==window)
            val offset=cursor?.index ?: 0; val found=records.drop(offset).take(limit+1); val delivered=found.take(limit)
            return HistorySegment(delivered, found.size>limit, if(found.size>limit) Cursor(this,ticket,window,offset+delivered.size) else null)
        }
        override suspend fun readHistorySegment(ticket:SessionTicket, window:HistoryWindow, after:HistoryCursor?, limit:Int):HistorySegment {
            calls+=Call(window,limit,(after as? Cursor)?.index ?: 0); readLatch?.await(); if(readError) error("Synthetic read failure"); return slice(ticket,window,after,limit)
        }
        override fun watchHistorySegment(ticket:SessionTicket, window:HistoryWindow, after:HistoryCursor?, limit:Int,
            changed:(HistorySegment?,Exception?,Boolean)->Unit):ClientSubscription {
            active++; maxActive=maxOf(maxActive,active); late+=changed; current=changed
            val data=slice(ticket,window,after,limit); currentSlice=data
            if(cacheFirst){changed(null,null,true)} else if(firstMismatch){changed(data.copy(rows=data.rows.map { it.copy(taskText="Different read") }),null,false)} else changed(data,null,false)
            var closed=false
            return ClientSubscription { if(!closed){closed=true;active--;if(current===changed)current=null} }
        }
        override fun hasRecovery(ticket:SessionTicket)=false
        override fun recover(ticket:SessionTicket)=false
        override suspend fun list(ticket:SessionTicket)=emptyList<TaskRecord>()
        override fun watch(ticket:SessionTicket,changed:(List<TaskRecord>?,Exception?,Boolean)->Unit)=ClientSubscription{}
        override suspend fun listHistory(ticket:SessionTicket,cutoff:TaskInstant):List<HistoryRecord> = error("No old full history path")
        override fun watchHistory(ticket:SessionTicket,cutoff:TaskInstant,changed:(List<HistoryRecord>?,Exception?,Boolean)->Unit):ClientSubscription=error("No old full history path")
        override suspend fun create(ticket:SessionTicket,text:String,due:TaskInstant?):String {writes++;error("No writes")}
        override suspend fun edit(ticket:SessionTicket,id:String,text:String,due:TaskInstant?,changeDue:Boolean){writes++}
        override suspend fun setCompleted(ticket:SessionTicket,id:String,completed:Boolean){writes++}
        override suspend fun reorder(ticket:SessionTicket,plan:PendingOrderPlan){writes++}
        override suspend fun delete(ticket:SessionTicket,id:String){writes++}
    }
    private fun model(session: Session, rows: Rows) = TaskifyViewModel(ClientProfile.PERSONAL_FIXTURE,
        existingBackendFactory = { ClientBackend(session, rows) }) { error("No cold backend") }

    @Test fun stableTraversalBeyond500HasOneWatcherAndNoDuplicateOrOmittedIds() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val all=rows(563); val source=Rows(all); val model=model(Session(owner),source);runCurrent();model.enterHistory();runCurrent()
            val visited=mutableListOf<String>()
            while(true){
                val s=model.state.value;assertTrue(s.historyLoaded);assertTrue(s.history.size<=250)
                if(!s.historyHasMore || s.historyLimit==250)visited+=s.history.map{it.id}
                if(!s.historyHasMore)break
                model.loadOlderHistory();runCurrent()
            }
            assertEquals(all.map{it.id},visited);assertEquals(563,visited.toSet().size)
            assertEquals(3,model.state.value.historySegment);assertEquals(63,model.state.value.history.size)
            assertEquals(1,source.maxActive);assertEquals(1,source.active);assertEquals(0,source.writes)
            assertTrue(source.calls.all{validHistorySegmentLimit(it.limit)});assertEquals(1,source.calls.map{it.window}.distinct().size)
            assertEquals(listOf(0,250,500),source.calls.map{it.after}.distinct())
            val filtered=TaskifyViews.historySegment(all.take(50),owner.uid,source.calls.first().window.cutoff,"row 1")
            assertEquals(all.take(50).filter{it.taskText.contains("row 1")},filtered)
            model.closeHistory();assertEquals(0,source.active);assertTrue(model.state.value.history.isEmpty())
        } finally { Dispatchers.resetMain() }
    }

    @Test fun inFlightExpansionInvalidatedByChangeNoDoubleRequestsOrOldCallbacks() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val source=Rows(rows(101));val model=model(Session(owner),source);runCurrent();model.openHistory();runCurrent()
            val before=model.state.value.history;val stamp=model.state.value.historyLastConfirmedAt;val first=source.late.last()
            val latch=CompletableDeferred<Unit>();source.readLatch=latch
            model.loadOlderHistory();model.loadOlderHistory();runCurrent();assertEquals(2,source.calls.size);assertTrue(model.state.value.historyLoading)
            source.change();runCurrent();latch.complete(Unit);runCurrent()
            assertTrue(model.state.value.historyStale);assertTrue(model.state.value.historyChanged);assertEquals(before,model.state.value.history);assertEquals(stamp,model.state.value.historyLastConfirmedAt)
            assertFalse(model.state.value.canLoadOlderHistory);assertEquals(0,source.active)
            first(HistorySegment(emptyList(),false,null),null,false);assertEquals(before,model.state.value.history)
            source.readLatch=null;model.openHistory();runCurrent();assertTrue(model.state.value.historyLoaded)
            assertEquals(source.calls.first().window.cutoff,source.calls.last().window.cutoff)
            assertNotEquals(source.calls.first().window.id,source.calls.last().window.id);assertEquals(1,source.maxActive)
            model.closeHistory()
        } finally { Dispatchers.resetMain() }
    }

    @Test fun disappearingVerifiedLookaheadOrOlderTailCannotPublishTerminalAfterHeldRead() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val source=Rows(rows(51));val model=model(Session(owner),source);runCurrent();model.openHistory();runCurrent()
            val known=model.state.value.history;val stamp=model.state.value.historyLastConfirmedAt
            assertTrue(model.state.value.historyHasMore)
            val latch=CompletableDeferred<Unit>();source.readLatch=latch;model.loadOlderHistory();runCurrent()
            // Simulate a remote deletion whose old listener notification is delayed.
            source.records=source.records.take(50);latch.complete(Unit);runCurrent()
            assertTrue(model.state.value.historyChanged);assertTrue(model.state.value.historyStale)
            assertEquals(known,model.state.value.history);assertEquals(stamp,model.state.value.historyLastConfirmedAt)
            assertEquals(0,source.active);assertFalse(model.state.value.canLoadOlderHistory)
            source.readLatch=null;source.records=rows(251);model.openHistory();runCurrent()
            repeat(4){model.loadOlderHistory();runCurrent()}
            val full=model.state.value.history;assertEquals(250,full.size);assertTrue(model.state.value.historyHasMore)
            val next=CompletableDeferred<Unit>();source.readLatch=next;model.loadOlderHistory();runCurrent()
            source.records=source.records.take(250);next.complete(Unit);runCurrent()
            assertTrue(model.state.value.historyChanged);assertEquals(1,model.state.value.historySegment)
            assertEquals(full,model.state.value.history);assertEquals(0,source.active);assertEquals(0,source.writes)
            model.closeHistory()
        } finally { Dispatchers.resetMain() }
    }

    @Test fun cacheMetadataDoesNotPublishAndFirstListenerMismatchDoesNotInventEmpty() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val source=Rows(rows(49));source.cacheFirst=true;val model=model(Session(owner),source);runCurrent();model.openHistory();runCurrent()
            assertTrue(model.state.value.historyLoading);assertFalse(model.state.value.historyLoaded);assertNull(model.state.value.historyLastConfirmedAt)
            source.echo();runCurrent();assertTrue(model.state.value.historyLoaded);assertEquals(49,model.state.value.history.size)
            source.stale();runCurrent();assertTrue(model.state.value.historyStale);assertEquals(49,model.state.value.history.size);assertEquals(0,source.active)
            source.cacheFirst=false;source.firstMismatch=true;model.openHistory();runCurrent()
            assertTrue(model.state.value.historyChanged);assertTrue(model.state.value.historyStale);assertEquals(49,model.state.value.history.size)
            model.closeHistory();source.firstMismatch=false;source.readError=true;model.openHistory();runCurrent()
            assertTrue(model.state.value.historyError);assertNull(model.state.value.historyLastConfirmedAt);assertFalse(model.state.value.historyLoaded)
            model.closeHistory()
        } finally { Dispatchers.resetMain() }
    }

    @Test fun cutoffFixedAcrossRetryAndPauseAndLeaseClearsLateResults() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val source=Rows(rows(51));val session=Session(owner);val model=model(session,source);runCurrent();model.enterHistory();runCurrent()
            val window=source.calls.single().window;val before=model.state.value.history;val late=source.late.last()
            model.pauseHistory();runCurrent();assertTrue(model.state.value.historyStale);assertEquals(before,model.state.value.history);assertEquals(0,source.active)
            model.enterHistory();runCurrent();assertEquals(1,source.calls.size)
            model.openHistory();runCurrent();assertEquals(window.cutoff,source.calls.last().window.cutoff);assertNotEquals(window.id,source.calls.last().window.id)
            model.signOut();runCurrent();late(HistorySegment(before,false,null),null,false);runCurrent()
            assertTrue(model.state.value.history.isEmpty());assertNull(model.state.value.historyCutoff);assertEquals(0,source.active)
            val madrid=ZoneId.of("Europe/Madrid")
            val beforeDst=Instant.parse("2026-04-10T10:15:00Z")
            val expected=beforeDst.atZone(madrid).minusDays(30).toInstant()
            val exact = TaskInstant(beforeDst.epochSecond, 123456789)
            assertEquals("2026-04-10 12:15", historyLocalLabel(exact, madrid))
            assertEquals("2026-04-10 19:15", historyLocalLabel(exact, ZoneId.of("Asia/Tokyo")))
            assertEquals("2026-04-10 03:15", historyLocalLabel(exact, ZoneId.of("America/Los_Angeles")))
            assertEquals(TaskInstant(expected.epochSecond,expected.nano),TaskifyViews.cutoff(beforeDst,madrid))
            assertNotEquals(beforeDst.minusSeconds(30L*86400L),expected)
        } finally { Dispatchers.resetMain() }
    }
}
