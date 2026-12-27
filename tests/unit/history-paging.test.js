import test from 'node:test';
import assert from 'node:assert/strict';
import {createHistoryController, historyWindow, compareHistoryDescending, validateHistoryPage, reconcileDeletionViews}
    from '../../src/services/historyPaging.js';

const now = new Date('2026-12-27T12:00:00.123Z');
const ownerA = {uid:'synthetic-a'}, ownerB={uid:'synthetic-b'};
const fixedCutoff=historyWindow(now).cutoff;
const row=(id,owner=ownerA,seconds=fixedCutoff.seconds+10,nanoseconds=123456000,taskText='literal <script> Ω 🧪')=>({
    row:{id,userId:owner.uid,action:'Task created',taskText,timestamp:{seconds,nanoseconds}},
    cursor:{id}
});
const ordered = values=>[...values].sort((a,b)=>compareHistoryDescending(a.row,b.row));
const dataset=(n,owner=ownerA)=>ordered(Array.from({length:n},(_,i)=>row('item-'+String(i).padStart(4,'0'),owner)));
const equal = entries=>entries.map(entry=>entry.row.id);
function fixture(entries=dataset(571),initialOwner=ownerA,deadlineMs=1000) {
    let owner=initialOwner, data=entries, error=false;
    const requests=[];
    const read=async req=>{
        requests.push(req);
        if (error) throw Error('synthetic offline');
        let values=data.filter(item=>item.row.userId===req.owner);
        if (req.after) {
            const index=values.findIndex(item=>item.cursor===req.after);
            if (index<0) throw Error('unknown raw cursor');
            values=values.slice(index+1);
        }
        return values.slice(0,req.limit);
    };
    const controller=createHistoryController({read,getOwner:()=>owner,clock:()=>new Date(now),deadlineMs});
    return {controller,requests,owner:next=>{owner=next;return controller.ownerChanged();},
        data:next=>{data=next;},offline:value=>{error=value;}};
}

test('civil cutoff uses 30 calendar days, preserves preferred overlap offset and resolves gaps',()=>{
    const original=process.env.TZ;
    try {
        process.env.TZ='Europe/Madrid';
        assert.equal(new Date(historyWindow(new Date('2026-11-24T01:30:00.123Z')).cutoffMs).toISOString(),'2026-10-25T01:30:00.123Z');
        assert.equal(new Date(historyWindow(new Date('2026-04-28T00:30:00.000Z')).cutoffMs).toISOString(),'2026-03-29T01:30:00.000Z');
        assert.equal((Date.parse('2026-04-20T12:00:00Z')-historyWindow(new Date('2026-04-20T12:00:00Z')).cutoffMs)/3600000,719);
        process.env.TZ='America/New_York';
        assert.equal(new Date(historyWindow(new Date('2026-12-01T06:30:00.000Z')).cutoffMs).toISOString(),'2026-11-01T06:30:00.000Z');
        assert.equal((Date.parse('2026-11-20T12:00:00Z')-historyWindow(new Date('2026-11-20T12:00:00Z')).cutoffMs)/3600000,721);
        process.env.TZ='UTC';
        const w=historyWindow(now);
        assert.equal(w.cutoffMs,now.getTime()-30*86400000);
        assert.deepEqual(w.cutoff,{seconds:Math.floor(w.cutoffMs/1000),nanoseconds:123000000});
    } finally {
        if(original===undefined) delete process.env.TZ; else process.env.TZ=original;
    }
});

test('exact raw server order validated, not repaired; owner, inclusive nanos, duplicate and anchor guards',()=>{
    const cutoff={seconds:10,nanoseconds:123456000};
    const bmp=row('\uE000',ownerA,10,123456000);
    const supplementary=row('🧪',ownerA,10,123456000);
    const high=row('high',ownerA,10,123457000);
    const leadingBom=row('\uFEFFvalid',ownerA,10,123456000);
    assert.equal(validateHistoryPage([leadingBom],{owner:ownerA.uid,cutoff,anchor:null,requested:1})[0].row.id,'\uFEFFvalid');
    const good=[high,supplementary,bmp];
    const opts={owner:ownerA.uid,cutoff,anchor:null,requested:3};
    assert.deepEqual(validateHistoryPage(good,opts).map(x=>x.cursor),good.map(x=>x.cursor));
    for(const invalid of [[high,bmp,supplementary],[high,high],[row('foreign',ownerB,10,123456000)],
        [row('old',ownerA,10,123455000)],[row('bad-nano',ownerA,10,1000000000)],[row('\uD800-invalid',ownerA,10,123456000)],[...good,row('x',ownerA,10,123456000)]])
        assert.throws(()=>validateHistoryPage(invalid,opts));
    assert.throws(()=>validateHistoryPage([high],{...opts,anchor:bmp}));
    assert.deepEqual(validateHistoryPage([bmp],{...opts,anchor:supplementary}).map(x=>x.row.id),['\uE000']);
});

test('hidden history performs zero reads; all stable boundaries traverse exact unique raw rows with bounded reads',async()=>{
    for(const count of [0,1,49,50,51,100,101,249,250,251,500,501,571]) {
        const data=dataset(count); const {controller:c,requests}=fixture(data);
        assert.equal(await c.refresh(),true); assert.equal(requests.length,0);
        assert.equal(await c.open(),true);
        assert.equal(c.state().confirmedAt,now.getTime());
        const accepted=[]; let previous=1;
        for(let i=0;i<20 && c.state().hasMore;i++) {
            if(c.state().nextKind==='segment') accepted.push(...c.state().rows.map(x=>x.id));
            assert.equal(await c.loadOlder(),true);
            assert.ok(c.state().segment>=previous);previous=c.state().segment;
        }
        accepted.push(...c.state().rows.map(x=>x.id));
        assert.deepEqual(accepted,equal(data),String(count));
        assert.equal(new Set(accepted).size,count);
        assert.equal(c.state().canLoadMore,false);
        assert.ok(requests.every(x=>[51,251].includes(x.limit)));
        assert.ok(requests.every(x=>x.owner===ownerA.uid && x.cutoff.seconds===requests[0].cutoff.seconds &&
            x.cutoff.nanoseconds===requests[0].cutoff.nanoseconds));
        c.close();assert.deepEqual(c.state().rows,[]);assert.equal(c.state().status,'closed');
    }
});

test('previous prefix and actual +1 witness are exact: changes freeze old rows and never report false completion',async()=>{
    const data=dataset(101);
    const f=fixture(data),c=f.controller;
    await c.open();
    const before=c.state().rows;
    // Remove exactly the observed lookahead without touching displayed rows.
    f.data([...data.slice(0,50),...data.slice(51)]);
    assert.equal(await c.loadOlder(),false);
    assert.equal(c.state().status,'historical'); assert.equal(c.state().reason,'changed');
    assert.deepEqual(c.state().rows,before); assert.equal(c.state().canLoadMore,false);
    assert.equal(await c.refresh(),true);
    // Change a previously delivered record's literal content without changing key/timestamp.
    const replacement={...data[0],row:{...data[0].row,taskText:'new exact content'}};
    f.data([replacement,...data.slice(1)]);
    assert.equal(await c.loadOlder(),false);assert.equal(c.state().reason,'changed');
    assert.equal(c.state().rows[0].taskText,before[0].taskText);
    await c.refresh();
    assert.equal(c.state().rows[0].taskText,'new exact content');
});

test('segment transition rechecks the actual old 251 rows and requires exact next witness',async()=>{
    const data=dataset(301), f=fixture(data),c=f.controller;
    await c.open();assert.equal(await c.loadOlder(),true);
    assert.equal(c.state().rows.length,250);
    assert.deepEqual(f.requests.map(x=>x.limit),[51,251]);
    assert.equal(f.requests.reduce((total,x)=>total+x.limit,0),302);
    assert.equal(c.state().nextKind,'segment');
    const old=c.state().rows;
    f.data([...data.slice(0,250),...data.slice(251)]);
    assert.equal(await c.loadOlder(),false);
    assert.equal(c.state().reason,'changed'); assert.deepEqual(c.state().rows,old);
    f.data(data);await c.refresh();assert.equal(await c.loadOlder(),true);
    assert.equal(await c.loadOlder(),true);
    assert.equal(c.state().segment,2); assert.deepEqual(c.state().rows.map(x=>x.id),equal(data.slice(250,300)));
    assert.equal(f.requests.at(-1).after,data[249].cursor);
    assert.equal(f.requests.at(-1).limit,51);
    assert.deepEqual(f.requests.slice(-2).map(x=>x.limit),[251,51]);
    assert.equal(f.requests.slice(-2).reduce((total,x)=>total+x.limit,0),302);
});

test('read failure keeps same-owner historical rows, refresh keeps cutoff, mutation invalidates without a read, destructive reconciliation clears',async()=>{
    const f=fixture(dataset(51)),c=f.controller;
    f.offline(true);assert.equal(await c.open(),false);
    assert.equal(c.state().status,'unavailable');assert.equal(c.state().confirmedAt,null);
    f.offline(false);await c.refresh();const before=c.state().rows,cutoff=c.state().cutoffMs;
    f.offline(true);assert.equal(await c.refresh(),false);
    assert.equal(c.state().status,'historical');assert.deepEqual(c.state().rows,before);
    assert.equal(c.state().canLoadMore,false);
    f.offline(false);await c.refresh();assert.equal(c.state().cutoffMs,cutoff);
    const n=f.requests.length;c.invalidate(ownerA);
    assert.equal(f.requests.length,n);assert.equal(c.state().status,'historical');
    f.offline(true);assert.equal(await c.refreshAfterDestruction(ownerA),false);
    assert.equal(c.state().status,'unavailable');assert.deepEqual(c.state().rows,[]);
    assert.equal(c.state().confirmedAt,null);
    c.close();assert.equal(await c.refreshAfterDestruction(ownerA),true);
    assert.equal(f.requests.length,n+1);
});

const deferred=()=>{let resolve,reject;const promise=new Promise((yes,no)=>{resolve=yes;reject=no;});return {promise,resolve,reject};};
const tick=()=>new Promise(resolve=>setImmediate(resolve));
test('late response retired across owner change and same-UID new epoch; one actual request in flight',async()=>{
    let owner=ownerA;const requests=[],reads=[];
    const c=createHistoryController({getOwner:()=>owner,clock:()=>new Date(now),deadlineMs:1000,read:req=>{
        requests.push(req);const d=deferred();reads.push(d);return d.promise;
    }});
    const start=c.open();assert.equal(requests.length,1);
    assert.equal(await c.refresh(),false);assert.equal(requests.length,1);
    owner=ownerB;await c.ownerChanged();assert.deepEqual(c.state().rows,[]);assert.equal(c.state().status,'waiting');
    reads[0].resolve(dataset(2,ownerA));assert.equal(await start,false);await tick();
    assert.equal(requests.length,2);assert.equal(requests[1].owner,ownerB.uid);
    reads[1].resolve(dataset(1,ownerB));await tick();
    assert.equal(c.state().rows[0].userId,ownerB.uid);
    const old=c.refresh();assert.equal(requests.length,3);
    owner=null;await c.ownerChanged();assert.deepEqual(c.state().rows,[]);
    owner={uid:ownerB.uid};await c.ownerChanged();assert.equal(c.state().status,'waiting');
    reads[2].resolve(dataset(2,ownerB));assert.equal(await old,false);await tick();
    assert.equal(requests.length,4);assert.deepEqual(c.state().rows,[]);
    reads[3].resolve([row('new-lease',ownerB)]);await tick();
    assert.deepEqual(c.state().rows.map(x=>x.id),['new-lease']);
    const pending=c.refresh();c.close();reads[4].resolve(dataset(2,ownerB));assert.equal(await pending,false);
    assert.equal(c.state().status,'closed');assert.deepEqual(c.state().rows,[]);
});

test('deadline fails without permitting unbounded duplicate calls; eventual late result cannot publish',async()=>{
    const reads=[];const c=createHistoryController({getOwner:()=>ownerA,clock:()=>new Date(now),deadlineMs:10,
        read:()=>{const d=deferred();reads.push(d);return d.promise;}});
    assert.equal(await c.open(),false);
    assert.equal(c.state().reason,'timeout');assert.equal(c.state().requestPending,true);
    assert.equal(await c.refresh(),false);assert.equal(reads.length,1);
    reads[0].resolve(dataset(1));await tick();assert.equal(c.state().requestPending,false);
    assert.deepEqual(c.state().rows,[]);assert.equal(c.state().confirmedAt,null);
    const retry=c.refresh();reads[1].resolve(dataset(1));assert.equal(await retry,true);
    assert.equal(c.state().status,'ready');
});

test('obsolete request deadline gives the queued new owner a truthful wait/reload state, then starts only one current read',async()=>{
    let owner=ownerA;const reads=[],requests=[];
    const c=createHistoryController({getOwner:()=>owner,clock:()=>new Date(now),deadlineMs:10,
        read:req=>{requests.push(req);const d=deferred();reads.push(d);return d.promise;}});
    const initial=c.open();owner=ownerB;await c.ownerChanged();
    assert.equal(requests[0].isCurrent(),false);
    assert.equal(await initial,false);
    assert.equal(c.state().status,'waiting');assert.equal(c.state().reason,'timeout');
    assert.equal(c.state().requestPending,true);assert.equal(requests.length,1);
    reads[0].resolve(dataset(1,ownerA));await tick();
    assert.equal(requests.length,2);assert.equal(requests[1].isCurrent(),true);
    reads[1].resolve(dataset(1,ownerB));await tick();
    assert.equal(c.state().status,'ready');assert.equal(c.state().rows[0].userId,ownerB.uid);
});

test('a formerly displayed ID moved after the cursor between recheck and next page cannot duplicate across adjacent segments',async()=>{
    const data=dataset(251);
    let calls=0;
    const c=createHistoryController({getOwner:()=>ownerA,clock:()=>new Date(now),read:async req=>{
        calls++;
        if(calls===4){
            const moved={...data[0],row:{...data[0].row,timestamp:{seconds:data[0].row.timestamp.seconds-1,nanoseconds:data[0].row.timestamp.nanoseconds}}};
            return [data[250],moved];
        }
        return data.slice(0,req.limit);
    }});
    await c.open();await c.loadOlder();
    const old=c.state().rows;
    assert.equal(old.length,250);assert.equal(await c.loadOlder(),false);
    assert.equal(c.state().reason,'changed');
    assert.deepEqual(c.state().rows,old);
    assert.equal(calls,4);
});

test('confirmed task deletion does not roll back when independent History refresh fails; destructive projection clears',async()=>{
    const f=fixture(dataset(5)),c=f.controller;
    await c.open();
    let taskProjection=['deleted-task'], restored=false;
    const deletionResult={status:'complete',deleted:1};
    f.offline(true);
    try {
        const report=await reconcileDeletionViews({
            refreshTasks:async()=>{taskProjection=[];return 'confirmed-empty-tasks';},
            refreshHistory:()=>c.refreshAfterDestruction(ownerA)
        });
        assert.deepEqual(report,{taskResult:'confirmed-empty-tasks',historyVerified:false});
    } catch {
        restored=true;taskProjection=['deleted-task'];
    }
    assert.equal(restored,false);
    assert.deepEqual(taskProjection,[]);
    assert.deepEqual(deletionResult,{status:'complete',deleted:1});
    assert.deepEqual(c.state().rows,[]);
    assert.equal(c.state().confirmedAt,null);assert.equal(c.state().status,'unavailable');
    assert.equal((await reconcileDeletionViews({
        refreshTasks:async()=>true,refreshHistory:async()=>{throw Error('separate history presentation failure');}
    })).historyVerified,false);
    await assert.rejects(reconcileDeletionViews({
        refreshTasks:async()=>{throw Error('actual task refresh failure');},refreshHistory:async()=>true
    }),/actual task refresh failure/);
});
