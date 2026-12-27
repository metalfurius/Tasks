// Actual authenticated, synthetic desktop History view and product Lite reader.
// Invoked only by the existing isolated localhost native Firebase emulator run.
import assert from 'node:assert/strict';
import path from 'node:path';

const project='demo-taskify-native';
const fixedNow='2026-12-27T12:00:00.123Z';
const proofRow=row=>({id:row.id,action:row.action,taskText:row.taskText,
    seconds:row.timestamp.seconds,nanoseconds:row.timestamp.nanoseconds});
const serverCompare=(a,b)=>b.seconds-a.seconds || b.nanoseconds-a.nanoseconds ||
    Buffer.compare(Buffer.from(b.id,'utf8'),Buffer.from(a.id,'utf8'));
function deferred() {
    let resolve,reject;
    const promise=new Promise((yes,no)=>{resolve=yes;reject=no;});
    return {promise,resolve,reject};
}

export async function runDesktopHistoryBrowserProof({page,phase,evidence,ownerB}) {
    assert.equal(process.env.FIRESTORE_EMULATOR_HOST,'127.0.0.1:8080');
    assert.equal(process.env.FIREBASE_AUTH_EMULATOR_HOST,'127.0.0.1:9099');
    const cut=await phase('post-native F frozen browser civil cutoff',()=>page.evaluate(async now=>{
        const {historyWindow}=await import('/src/services/historyPaging.js?v=tasks-history-integrity-v1');
        const w=historyWindow(new Date(now));
        return w.cutoff;
    },fixedNow));
    const rows=[];
    const make=(id,seconds,nanoseconds,taskText='Synthetic F literal <script> café 🧪')=>({
        id,seconds,nanoseconds,action:'Task created',taskText
    });
    for(let i=0;i<620;i++) rows.push(make('paging-f-'+String(i).padStart(4,'0'),cut.seconds+120,123456000,'Synthetic F '+i+' <b>literal</b> 🐙'));
    // One equal-timestamp group larger than ANY production segment. Include
    // prefix, composed/decomposed, BMP and supplementary keys.
    for(const id of ['paging-f-0370\uE000','paging-f-0370🧪','paging-f-0371é','paging-f-0371e\u0301','paging-f-0371🦊','paging-f-0371\uE001','\uFEFFpaging-f-leading'])
        rows.push(make(id,cut.seconds+120,123456000));
    rows.push(make('paging-f-cutoff',cut.seconds,cut.nanoseconds,'Exact inclusive cutoff'));
    rows.push(make('paging-f-nano-low',cut.seconds,cut.nanoseconds+1000,'Exact one microsecond above'));
    rows.push(make('paging-f-nano-high',cut.seconds,cut.nanoseconds+2000,'Exact two microseconds above'));
    const oldNano=cut.nanoseconds>=1000 ? cut.nanoseconds-1000 : 999999000;
    const old=make('paging-f-before-cutoff',cut.seconds-(cut.nanoseconds>=1000?0:1),oldNano,'Before inclusive cutoff');
    const expected=[...rows].sort(serverCompare);
    const seeded=await phase('post-native F real authenticated large Unicode tie fixtures',()=>page.evaluate(async ({rows,cut,ownerB})=>{
        const {app,auth,db,authSdk,storeSdk,password,historyReader}=window.testClient;
        if(app.options.projectId!=='demo-taskify-native' || auth.currentUser) throw Error('Unexpected synthetic F setup');
        const user=(await authSdk.createUserWithEmailAndPassword(auth,'taskify-test-f@example.invalid',password)).user;
        for(let offset=0;offset<rows.length;offset+=250) {
            const batch=storeSdk.writeBatch(db);
            for(const {id,action,taskText,seconds,nanoseconds} of rows.slice(offset,offset+250)) {
                batch.set(storeSdk.doc(db,'history',id),{userId:user.uid,action,taskText,timestamp:new storeSdk.Timestamp(seconds,nanoseconds)});
            }
            await batch.commit();
        }
        let denied=false;
        try{await historyReader({owner:ownerB,cutoff:cut,after:null,limit:51});}
        catch(error){denied=error.code==='permission-denied';}
        return {owner:user.uid,foreignDenied:denied};
    },{rows:[...rows,old],cut,ownerB}));
    assert.equal(seeded.foreignDenied,true,'Real Lite foreign-owner query must be denied');
    assert.ok(seeded.owner!==ownerB);

    await phase('post-native F actual production history tab and search setup',()=>page.evaluate(async now=>{
        const {auth,authSdk,historyReader}=window.testClient;
        const {createHistoryController}=await import('/src/services/historyPaging.js?v=tasks-history-integrity-v1');
        const {createHistoryView}=await import('/src/components/history/historyView.js?v=tasks-history-integrity-v1');
        const {default:searchService}=await import('/src/services/searchService.js?v=tasks-untrusted-content-rendering-v1');
        const {default:tabManager}=await import('/src/components/ui/tabs.js?v=tasks-untrusted-content-rendering-v1');
        const {default:SearchComponent}=await import('/src/components/search/search.js?v=tasks-untrusted-content-rendering-v1');
        const root=document.createElement('main'),tabs=document.createElement('div');tabs.id='tabs';
        for(const name of ['pending','completed','history']) {
            const btn=document.createElement('button');btn.type='button';btn.className='tab-button';
            if(name==='pending')btn.classList.add('active');
            btn.dataset.tab=name;btn.textContent=name;tabs.append(btn);
        }
        root.append(tabs);
        for(const name of ['pending','completed','history']) {
            const div=document.createElement('div');div.className='tab-content';
            if(name==='pending')div.classList.add('active');
            div.id=name+'-tasks';root.append(div);
        }
        document.body.replaceChildren(root);
        const css=document.createElement('link');css.rel='stylesheet';css.href='/styles.css?v=tasks-history-integrity-v1';document.head.append(css);
        let accepted=auth.currentUser, authEpoch=0;
        const requests=[],observations=[];
        const controller=createHistoryController({
            getOwner:()=>accepted && auth.currentUser===accepted?accepted:null,
            clock:()=>new Date(now),
            read:req=>{requests.push({owner:req.owner,limit:req.limit,cutoff:req.cutoff});return historyReader(req);}
        });
        let firstOwner;
        const ownerReady = new Promise(resolve=>{firstOwner=resolve;});
        const unsubscribe=authSdk.onAuthStateChanged(auth,user=>{
            accepted=user;authEpoch++;void controller.ownerChanged();firstOwner();
        });
        await ownerReady;
        tabManager.init();SearchComponent.init();
        createHistoryView({controller,searchService,tabManager}).init();
        // Retain test-only observations in the synthetic browser; evidence
        // exports boolean epoch checks, never raw owner identifiers.
        controller.subscribe(state=>observations.push({epoch:authEpoch,status:state.status,rows:state.rows}));
        window.desktopHistory={controller,requests,observations,epoch:()=>authEpoch,unsubscribe,authSdk,auth};
    },fixedNow));

    const state=()=>page.evaluate(()=>window.desktopHistory.controller.state());
    const count=()=>page.evaluate(()=>window.desktopHistory.requests.length);
    const ready=()=>page.waitForFunction(()=>window.desktopHistory.controller.state().status==='ready' &&
        !window.desktopHistory.controller.state().requestPending,undefined,{timeout:45000});
    const pageRows=async()=> (await state()).rows.map(proofRow);
    const refresh=()=>page.locator('#history-refresh').click();
    const older=()=>page.locator('#history-more').click();
    const historyTab=()=>page.locator('#tabs [data-tab=history]').click();
    const pendingTab=()=>page.locator('#tabs [data-tab=pending]').click();
    const search=page.locator('#search-input');
    assert.equal(await count(),0,'Hidden history must not query');
    const traversed=[];
    await phase('post-native F physical tab/search and every bounded segment',async()=>{
        await historyTab();await ready();
        assert.equal((await state()).rows.length,50);
        assert.equal(await page.locator('#history-rows .history-item').count(),50);
        assert.match(await page.locator('#history-read-status').textContent(),/Last server-confirmed read/);
        const scope=page.locator('#history-tasks .history-scope');
        assert.equal(await scope.count(),1);
        assert.equal(await scope.isVisible(),true);
        assert.match(await scope.textContent(),/Search matches only this loaded segment/);
        assert.equal(await page.locator('#history-rows script,#history-rows b').count(),0,'Stored markup must remain literal');
        await search.fill('not a match anywhere in F');
        await page.waitForFunction(()=>document.querySelector('#history-rows .empty-state')?.textContent?.includes('loaded segment'));
        assert.equal(await page.locator('#history-rows .history-item').count(),0);
        assert.equal(await page.locator('#history-more').isEnabled(),true);
        await older();await ready();
        assert.equal((await state()).rows.length,250);
        assert.equal(await page.locator('#history-rows .history-item').count(),0);
        assert.equal(await page.locator('#history-more').isVisible(),true);
        const initialBudget=await page.evaluate(()=>window.desktopHistory.requests.map(req=>req.limit));
        assert.deepEqual(initialBudget,[51,251],'One explicit growth to a coherent segment uses at most 302 returned records');
        await search.fill('');
        await page.waitForFunction(()=>document.querySelectorAll('#history-rows .history-item').length===250);
        await page.screenshot({path:path.join(evidence,'web-desktop-history-ui.png')});
        let steps=0;
        while((await state()).hasMore) {
            const before=await state();
            if(before.nextKind==='segment') {
                assert.equal(before.rows.length,250);
                assert.equal(await page.locator('#history-more').textContent(),'Show older segment');
                traversed.push(...before.rows.map(proofRow));
            }
            await older();await ready();
            assert.ok(++steps<20,'Bounded synthetic segment traversal');
        }
        traversed.push(...await pageRows());
        assert.deepEqual(traversed,expected,'Actual desktop controller must traverse every exact large equal-timestamp group once');
        assert.equal(new Set(traversed.map(x=>x.id)).size,expected.length);
        assert.equal(await page.locator('#history-more').isVisible(),false);
    });
    // Server reads must not delete the old/inclusive rows or alter literal data.
    const unchanged=await phase('post-native F independent full raw membership readback',()=>page.evaluate(async ({cut,expectedOwner})=>{
        const {auth,db,storeSdk}=window.testClient;
        if(auth.currentUser.uid!==expectedOwner)throw Error('Unexpected history proof owner');
        const snap=await storeSdk.getDocsFromServer(storeSdk.query(storeSdk.collection(db,'history'),storeSdk.where('userId','==',expectedOwner)));
        if(snap.metadata.fromCache || snap.metadata.hasPendingWrites)throw Error('Unconfirmed readback');
        return snap.docs.map(doc=>{const data=doc.data();return {id:doc.id,action:data.action,taskText:data.taskText,
            seconds:data.timestamp.seconds,nanoseconds:data.timestamp.nanoseconds};});
    },{cut,expectedOwner:seeded.owner}));
    assert.deepEqual(unchanged.sort(serverCompare),[...expected,old].sort(serverCompare),'Actual history browsing is read only; expired row survives');

    await phase('post-native F real Lite offline continuity and explicit retry',async()=>{
        const previous=await pageRows();
        let failedReadCount;
        await page.context().setOffline(true);
        try {
            await refresh();
            await page.waitForFunction(()=>window.desktopHistory.controller.state().status==='historical',undefined,{timeout:45000});
            assert.deepEqual(await pageRows(),previous);
            assert.match(await page.locator('#history-read-status').textContent(),/Historical, unverified now/);
            assert.equal((await state()).canLoadMore,false);
            await page.waitForFunction(()=>!window.desktopHistory.controller.state().requestPending,undefined,{timeout:45000});
            failedReadCount=await count();
        } finally {await page.context().setOffline(false);}
        await page.evaluate(()=>new Promise(resolve=>requestAnimationFrame(()=>requestAnimationFrame(resolve))));
        assert.equal((await state()).status,'historical');
        assert.equal(await count(),failedReadCount,'Reconnect must not perform an implicit history refresh');
        await refresh();await ready();
        assert.deepEqual(await pageRows(),expected.slice(0,50));
    });

    const newBoundary=make('paging-f-boundary-change',cut.seconds+2000,123456000,'Synthetic external prefix change');
    const expectedAfterChange=[newBoundary,...expected].sort(serverCompare);
    await phase('post-native F actual concurrent known prefix change freezes prior segment',async()=>{
        const before=await pageRows(), previousRequests=await count();
        await page.evaluate(async record=>{
            // Deliberate synthetic external-to-view write: the production
            // browser reader/controller never writes. No history deletion rules
            // are loosened to reproduce a changed prefix.
            const {auth,db,storeSdk}=window.testClient;
            await storeSdk.setDoc(storeSdk.doc(db,'history',record.id),{
                userId:auth.currentUser.uid,action:record.action,taskText:record.taskText,
                timestamp:new storeSdk.Timestamp(record.seconds,record.nanoseconds)
            });
        },newBoundary);
        assert.equal(await count(),previousRequests,'No background browse read after a fixture change');
        await older();
        await page.waitForFunction(()=>window.desktopHistory.controller.state().status==='historical');
        assert.deepEqual(await pageRows(),before);
        assert.equal((await state()).reason,'changed');
        assert.equal((await state()).canLoadMore,false);
        await refresh();await ready();
        assert.deepEqual(await pageRows(),expectedAfterChange.slice(0,50));
    });

    // Hold an ACTUAL local Lite RunQuery response, not a fake Promise or
    // synthetic snapshot. Token goes only to the configured loopback emulator,
    // and is never logged/captured in evidence.
    const runQuery=url=>url.protocol==='http:'&&url.hostname==='127.0.0.1'&&url.port==='8080'&&
        url.pathname.includes('/projects/'+project+'/')&&url.pathname.endsWith(':runQuery');
    async function heldRefreshSwitch(account,expectedOwner,insertAfterHold=false) {
        const held=deferred(),release=deferred();
        let captured=false;
        const before=await count();
        const handler=async route=>{
            if(captured)return route.continue();
            captured=true;
            try {
                const response=await route.fetch();
                assert.equal(response.ok(),true);
                held.resolve();
                await release.promise;
                await route.fulfill({response});
            } catch(error) {held.reject(error);throw error;}
        };
        await page.route(runQuery,handler);
        try {
            await refresh();await held.promise;
            await page.evaluate(async ({account,expectedOwner,insertAfterHold,markerStamp})=>{
                const {auth,authSdk,password,db,storeSdk}=window.testClient;
                await authSdk.signOut(auth);
                const user=(await authSdk.signInWithEmailAndPassword(auth,'taskify-test-'+account+'@example.invalid',password)).user;
                if(user.uid!==expectedOwner)throw Error('Unexpected synthetic owner');
                if(insertAfterHold)await storeSdk.setDoc(storeSdk.doc(db,'history','paging-f-new-lease'),{
                    userId:user.uid,action:'Task created',taskText:'Synthetic new lease marker',
                    timestamp:new storeSdk.Timestamp(markerStamp,123456000)
                });
            },{account,expectedOwner,insertAfterHold,markerStamp:cut.seconds+3000});
            await page.waitForFunction(()=>{const s=window.desktopHistory.controller.state();return s.status==='waiting'&&s.rows.length===0;});
            assert.equal(await page.locator('#history-rows .history-item').count(),0);
            assert.equal(await count(),before+1,'No overlapping reader during auth transition');
            release.resolve();await ready();
            assert.ok((await state()).rows.every(row=>row.userId===expectedOwner));
            assert.equal(await count(),before+2,'Exactly one fresh initial read follows old response settlement');
            const epochPass=await page.evaluate(({expectedOwner,insertAfterHold})=>{
                const {observations,epoch}=window.desktopHistory;
                const ready=observations.filter(event=>event.epoch===epoch()&&event.status==='ready');
                return ready.length>0&&ready.every(event=>event.rows.every(row=>row.userId===expectedOwner)&&
                    (!insertAfterHold||event.rows[0]?.id==='paging-f-new-lease'));
            },{expectedOwner,insertAfterHold});
            assert.equal(epochPass,true,'No transient old projection publishes in the latest accepted auth epoch');
            if(insertAfterHold)assert.equal((await state()).rows[0].id,'paging-f-new-lease');
        } finally {
            release.resolve();
            await page.unroute(runQuery,handler);
        }
    }
    await phase('post-native F actual held response cross-owner and same-UID epoch fences',async()=>{
        await heldRefreshSwitch('b',ownerB);
        assert.deepEqual((await state()).rows.map(x=>x.id),['view-history-b']);
        await page.evaluate(async expectedOwner=>{
            const {auth,authSdk,password}=window.testClient;
            await authSdk.signOut(auth);
            const user=(await authSdk.signInWithEmailAndPassword(auth,'taskify-test-f@example.invalid',password)).user;
            if(user.uid!==expectedOwner)throw Error('Unexpected synthetic F relogin');
        },seeded.owner);
        await ready();
        assert.deepEqual(await pageRows(),expectedAfterChange.slice(0,50));
        await heldRefreshSwitch('f',seeded.owner,true);
        const before=await count();
        await pendingTab();
        assert.deepEqual((await state()).rows,[]);
        assert.equal(await page.locator('#history-rows .history-item').count(),0);
        assert.equal(await count(),before,'Leaving hidden tab does not fetch');
        await page.evaluate(async()=>{
            window.desktopHistory.unsubscribe();
            const {auth,authSdk}=window.testClient;await authSdk.signOut(auth);
        });
    });

    return {traversedCount:traversed.length,expectedRecords:expected,actualRecords:traversed,
        equalTimestampGroup:627,inclusiveCutoff:cut,strictForeignDenied:true,readOnlyBeforeExternalFixture:true,
        physicalTabSearchLoadMore:true,zeroMatchOlderStillAvailable:true,fullSegmentReturnedReadBudget:302,
        offlineHistoricalAndExplicitRetry:true,actualChangedPrefixFrozen:true,
        heldActualForeignOwnerRejected:true,heldActualSameUidPriorEpochRejected:true,
        closedTabNoRead:true,allTimestampNanosExact:true,productionData:false};
}
