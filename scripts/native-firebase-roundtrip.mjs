import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import http from 'node:http';
import path from 'node:path';
import { spawnSync } from 'node:child_process';
import { chromium } from 'playwright';
import { createWebPhaseRunner } from './native-web-phase.mjs';
import { runDesktopHistoryBrowserProof } from './web-history-proof.mjs';
import { Validator } from '../src/utils/validation.js';
import { applySnapshotChanges, sortTaskList } from '../src/utils/taskState.js';

const project = 'demo-taskify-native';
assert.equal(process.env.FIRESTORE_EMULATOR_HOST, '127.0.0.1:8080');
assert.equal(process.env.FIREBASE_AUTH_EMULATOR_HOST, '127.0.0.1:9099');
assert.ok(process.env.TASKIFY_GRADLE_JAVA_HOME, 'JDK 21 must be selected for Gradle');
const host = 'http://127.0.0.1:8080';
const documents = host + '/v1/projects/' + project + '/databases/(default)/documents';
const password = 'Local-emulator-only-36!';
const root = process.cwd();
const fixture = JSON.parse(await fs.readFile('contracts/task-v1-fixtures.json', 'utf8'));
// Firestore persists microseconds, not arbitrary nanoseconds; retain a non-millisecond fraction.
const originalOverdue = { seconds: 1577836800, nanoseconds: 123456000 };
assert.notEqual(originalOverdue.nanoseconds % 1000000, 0);
const evidence = 'android/firebaseSandbox/build/evidence';
await fs.mkdir(evidence, { recursive: true });
// Only this isolated runner's generated Web proof files, never remote CI
// archives. A failed local/reused workspace cannot advertise an older pass.
for (const name of ['firebase-roundtrip.json','web-history-paging-oracle.json','web-desktop-history-contract.json','web-desktop-history-D-proof.json','web-desktop-history-ui.png','web-kanban-oracle.json','web-sdk-phase-progress.json']) {
    await fs.rm(path.join(evidence,name),{force:true});
}
// Serve only the exact production history presentation/read modules into the
// synthetic browser. Never serve or import production Firebase configuration.
const allowedProofAssets = new Set([
    '/src/services/historyLiteRead.js','/src/services/historyPaging.js','/src/services/searchService.js',
    '/src/components/history/historyView.js','/src/components/history/historyRenderer.js',
    '/src/components/ui/tabs.js','/src/components/search/search.js','/src/utils/dom.js','/styles.css'
]);
const server = http.createServer(async (req, res) => {
    const url = new URL(req.url, 'http://127.0.0.1');
    if (url.pathname === '/') {
        res.writeHead(200, { 'content-type': 'text/html' });
        res.end('<!doctype html><title>Taskify synthetic web client</title>');
    } else if (allowedProofAssets.has(url.pathname)) {
        try {
            const bytes=await fs.readFile(path.join(root,url.pathname.slice(1)));
            res.writeHead(200,{'content-type':url.pathname.endsWith('.css')?'text/css':'text/javascript'});
            res.end(bytes);
        } catch { res.writeHead(404);res.end(); }
    } else { res.writeHead(404); res.end(); }
});
await new Promise(resolve => server.listen(0, '127.0.0.1', resolve));
let browser;
let page;
const phaseFile = path.join(evidence,'web-sdk-phase-progress.json');
const phaseRunner = createWebPhaseRunner({persist: phases => fs.writeFile(phaseFile,JSON.stringify({
    productionData:false, sourceSha:process.env.SOURCE_SHA, phases
},null,2)+'\n')});
const {phases, save:savePhases, run:phase} = phaseRunner;
const evaluatePhase = (name, callback, arg) => phase(name, () => page.evaluate(callback,arg));

async function openWebClient(label) {
    assert.equal(browser, undefined, 'The previous synthetic browser must close before a new one is opened');
    browser = await phase(label+' Chromium launch', () => chromium.launch({ headless:true }),60_000);
    page = await phase(label+' create page', () => browser.newPage(),30_000);
    await page.route('**/*', route => {
        const url=new URL(route.request().url());
        const local=url.hostname==='127.0.0.1' &&
            [String(server.address().port),'8080','9099'].includes(url.port) && url.protocol==='http:';
        const pinned=url.origin==='https://www.gstatic.com' && url.pathname.startsWith('/firebasejs/9.23.0/');
        return local || pinned ? route.continue() : route.abort();
    });
    // Permit only fixed synthetic progress messages, never arbitrary page log
    // contents, auth parameters or IDs. A phase timeout remains a hard failure.
    page.on('console', message => {
        const line = message.text();
        if (message.type() === 'log' && /^taskify-web-proof (?:[DEAB] (?:sign-in|raw|sign-out|tasks|history|foreign-read|order|readback) (?:start|done)|D page (?:50|250) (?:[0-9]|1[0-9]) (?:start|done))$/.test(line)) console.log(line);
    });
    await phase(label+' local page navigation', () => page.goto('http://127.0.0.1:'+server.address().port),30_000);
    // Bootstrap uses the exact same pinned published SDK in BOTH fresh
    // clients and only the local emulators. The post-native client must not reseed.
    await evaluatePhase(label+' pinned SDK bootstrap', async ({project,password}) => {
        const appSdk = await import('https://www.gstatic.com/firebasejs/9.23.0/firebase-app.js');
        const authSdk = await import('https://www.gstatic.com/firebasejs/9.23.0/firebase-auth.js');
        const storeSdk = await import('https://www.gstatic.com/firebasejs/9.23.0/firebase-firestore.js');
        const app = appSdk.initializeApp({projectId:project, apiKey:'fake-emulator-api-key', appId:'1:1234567890:web:emulator'});
        const auth = authSdk.getAuth(app);
        authSdk.connectAuthEmulator(auth,'http://127.0.0.1:9099',{disableWarnings:true});
        const db = storeSdk.getFirestore(app);
        storeSdk.connectFirestoreEmulator(db,'127.0.0.1',8080);
        window.testClient = {app,auth,db,authSdk,storeSdk,password};
    },{project,password});
}

async function closeWebClient(label) {
    if (!browser) return;
    const closing = browser;
    try {
        await phase(label+' browser close', () => closing.close(),20_000);
    } catch(error) {
        // A timed-out/unresponsive browser connection must not hang the
        // release gate. Outer runner cleanup kills the isolated browser process.
        console.error('Synthetic browser cleanup failed; terminating the test runner without a passing receipt.');
        server.closeAllConnections();
        await savePhases();
        process.exit(1);
    }
    browser = undefined;
    page = undefined;
}
async function closeLocalServer() {
    if (!server.listening) return;
    try {
        await phase('local proof server close', () => new Promise((resolve,reject) => {
            server.close(error => error ? reject(error) : resolve());
            server.closeAllConnections();
        }),10_000);
    } catch(error) {
        console.error('Synthetic local server cleanup failed; terminating the test runner without a passing receipt.');
        await savePhases();
        process.exit(1);
    }
}

try {
    await openWebClient('pre-native');
    const owners = await evaluatePhase('pre-native seed synthetic owners', async () => {
        const {auth,authSdk,password} = window.testClient;
        const ids = {};
        for (const account of ['A', 'B', 'C', 'D', 'E']) {
            const user = await authSdk.createUserWithEmailAndPassword(auth, 'taskify-test-' + account.toLowerCase() + '@example.invalid', password);
            ids[account] = user.user.uid;
            await authSdk.signOut(auth);
        }
        return ids;
    });
    // Admin bypass is available only on this isolated local emulator; never issue this request elsewhere.
    const fields = data => Object.fromEntries(Object.entries(data).map(([key, value]) => {
        let encoded;
        if (value === null) encoded = { nullValue: null };
        else if (typeof value === 'boolean') encoded = { booleanValue: value };
        else if (typeof value === 'number') encoded = { doubleValue: value };
        else if (typeof value === 'string') encoded = { stringValue: value };
        else if (Number.isInteger(value.seconds) && Number.isInteger(value.nanoseconds)) {
            const base = new Date(value.seconds * 1000).toISOString().slice(0, 19);
            encoded = { timestampValue: base + '.' + String(value.nanoseconds).padStart(9, '0') + 'Z' };
        } else throw new Error('Unexpected synthetic field');
        return [key, encoded];
    }));
    for (const task of fixture.tasks) {
        const { id, ...data } = task;
        data.userId = task.userId === fixture.owner ? owners.A : owners.B;
        if (id === 'fixture-7') data.extensionMarker = 'preserve-me';
        if (id === 'fixture-2') data.dueDate = { ...originalOverdue };
        if (id === 'fixture-6') data.text = 'ÁRBOL 🐉 <b>literal</b>';
        if (id === 'fixture-3') data.text = 'Café FINAL ✨';
        const response = await fetch(documents + '/tasks/' + id, {
            method: 'PATCH', signal: AbortSignal.timeout(30_000), headers: { authorization: 'Bearer owner', 'content-type': 'application/json' },
            body: JSON.stringify({ fields: fields(data) }),
        });
        assert.equal(response.status, 200, 'Local fixture seed failed');
    }
    // Dedicated B-account fixtures isolate ordering from A's existing CRUD/history journey.
    const orderFixtures = [
        ['reorder-b-1', 'Orden sintético uno', 100, false],
        ['reorder-b-2', 'Orden sintético dos', 200, false],
        ['reorder-b-3', 'Orden sintético tres', 300, false],
        ['reorder-b-done', 'Orden completado', 99, true],
    ];
    for (const [id, text, order, completed] of orderFixtures) {
        const data = { text, completed, order, userId: owners.B, timestamp: { seconds: 1798196400, nanoseconds: 123456000 },
            dueDate: id === 'reorder-b-2' ? { seconds: 1798758900, nanoseconds: 123456000 } : null, priority: 'none' };
        if (id === 'reorder-b-2') data.extensionMarker = 'reorder-preserve';
        const response = await fetch(documents + '/tasks/' + id, {
            method: 'PATCH', signal: AbortSignal.timeout(30_000), headers: { authorization: 'Bearer owner', 'content-type': 'application/json' },
            body: JSON.stringify({ fields: fields(data) }),
        });
        assert.equal(response.status, 200, 'Local order fixture seed failed');
    }
    // Web SDK reads and updates actual emulator documents before native login.
    const overduePrecisionBefore = await evaluatePhase('pre-native A and B fixture writes', async () => {
        const { auth, db, authSdk, storeSdk, password } = window.testClient;
        await authSdk.signInWithEmailAndPassword(auth, 'taskify-test-a@example.invalid', password);
        await storeSdk.updateDoc(storeSdk.doc(db, 'tasks', 'fixture-1'), { text: 'Tarea web compatible' });
        const due = (await storeSdk.getDocFromServer(storeSdk.doc(db, 'tasks', 'fixture-2'))).data().dueDate;
        const now = Date.now();
        const owner = auth.currentUser.uid;
        for (let i = 1; i <= 7; i += 1) {
            await storeSdk.setDoc(storeSdk.doc(db, 'history', 'view-history-a-' + i), {
                userId: owner, action: 'Task created', timestamp: new Date(now - (8 - i) * 3600000),
                taskText: i === 1 ? 'Hístoria 🐙 <script>literal</script>' : 'Actividad de prueba ' + i
            });
        }
        await storeSdk.setDoc(storeSdk.doc(db, 'history', 'view-history-old'), {
            userId: owner, action: 'Task created', timestamp: new Date(now - 31 * 86400000), taskText: 'Actividad vencida'
        });
        await authSdk.signOut(auth);
        await authSdk.signInWithEmailAndPassword(auth, 'taskify-test-b@example.invalid', password);
        await storeSdk.setDoc(storeSdk.doc(db, 'history', 'view-history-b'), {
            userId: auth.currentUser.uid, action: 'Task edited', timestamp: new Date(now - 3600000), taskText: 'Actividad privada B'
        });
        await authSdk.signOut(auth);
        return { seconds: due.seconds, nanoseconds: due.nanoseconds };
    });
    assert.deepEqual(overduePrecisionBefore, originalOverdue, 'Seed must retain supported sub-millisecond precision');
    // Web's actual order semantics are a field-only writeBatch with integer positions.
    // Execute that contract via the pinned Web SDK, not production-authenticated web service.
    const orderBefore = await evaluatePhase('pre-native B order readback', async () => {
        const { auth, db, authSdk, storeSdk, password } = window.testClient;
        const user = await authSdk.signInWithEmailAndPassword(auth, 'taskify-test-b@example.invalid', password);
        const initial = ['fixture-foreign', 'reorder-b-2', 'reorder-b-1', 'reorder-b-3'];
        const batch = storeSdk.writeBatch(db);
        initial.forEach((id, order) => batch.update(storeSdk.doc(db, 'tasks', id), { order }));
        await batch.commit();
        const snapshot = await storeSdk.getDocsFromServer(storeSdk.query(storeSdk.collection(db, 'tasks'), storeSdk.where('userId', '==', user.user.uid)));
        const encode = value => value ? { seconds: value.seconds, nanoseconds: value.nanoseconds } : null;
        const records = snapshot.docs.map(doc => {
            const data = doc.data();
            return { id: doc.id, ...data, timestamp: encode(data.timestamp), dueDate: encode(data.dueDate) };
        });
        await authSdk.signOut(auth);
        return records;
    });
    assert.deepEqual(sortTaskList(orderBefore.filter(task => !task.completed)).map(task => task.id),
        ['fixture-foreign', 'reorder-b-2', 'reorder-b-1', 'reorder-b-3']);
    assert.equal(orderBefore.length, 5);
    // The seeded emulator remains live; no idle browser, Web SDK transport or
    // suspended Playwright connection survives the long blocking Android run.
    await closeWebClient('pre-native');
    console.log('Synthetic Android instrumentation started');
    const result = spawnSync('gradle', [
        '-p', 'android', '--no-daemon', ':firebaseSandbox:connectedDebugAndroidTest',
        '-Pandroid.injected.androidTest.leaveApksInstalledAfterRun=true',
    ], { stdio: 'inherit', timeout: 600000, env: { ...process.env, JAVA_HOME: process.env.TASKIFY_GRADLE_JAVA_HOME } });
    const nativePassed = result.status === 0;
    if (!nativePassed) console.log('Collecting available synthetic screenshots from failed suite; no passing receipt will be written.');
    for (const nativeEvidence of ['firebase-kanban-contract.json', 'firebase-kanban.png', 'firebase-history-paging-contract.json', 'firebase-capacity-contract.json', 'firebase-calendar-contract.json', 'firebase-calendar-stale.png', 'firebase-read-continuity-draft.png', 'firebase-read-continuity-contract.json', 'firebase-native-journey.png', 'firebase-native-entry.png', 'firebase-native-history.png', 'firebase-native-order.png', 'firebase-native-editor.png', 'firebase-native-feedback.png', 'firebase-native-home-density.json', 'firebase-native-focus-target.png', 'firebase-native-gravity-empty.png', 'firebase-native-gravity-error.png', 'firebase-native-date-picker.png', 'firebase-native-time-picker.png', 'firebase-native-date-selected.png', 'firebase-native-date-contract.json', 'firebase-native-theme-light.png', 'firebase-native-theme-sepia.png', 'firebase-native-theme-midnight.png', 'firebase-native-theme-midnight-restored.png', 'firebase-native-theme-dark.png', 'firebase-native-theme-contract.json']) {
        const pull = spawnSync('adb', [
            'pull', '/sdcard/Android/data/es.codeoverdose.taskify.emulator/files/evidence/' + nativeEvidence,
            path.join(root, evidence, nativeEvidence),
        ], { stdio: 'inherit', timeout: 30000 });
        if (nativePassed) assert.equal(pull.status, 0, 'Missing actual emulator evidence: ' + nativeEvidence);
    }
    assert.equal(result.status, 0, 'Actual Android Firebase UI/integration suite failed');
    console.log('Synthetic Android instrumentation and required native evidence passed');
    await openWebClient('post-native');
    const nativeHomeVisibleRows = JSON.parse(await fs.readFile(path.join(evidence, 'firebase-native-home-density.json'), 'utf8')).fullyVisibleRows;
    assert.ok(Number.isInteger(nativeHomeVisibleRows) && nativeHomeVisibleRows >= 5 && nativeHomeVisibleRows <= 200, 'Actual home density must satisfy the API36 viewport gate');
    const nativeDate = JSON.parse(await fs.readFile(path.join(evidence, 'firebase-native-date-contract.json'), 'utf8'));
    const readContinuity = JSON.parse(await fs.readFile(path.join(evidence, 'firebase-read-continuity-contract.json'), 'utf8'));
    assert.deepEqual(readContinuity, { realSdkCommit: true, actualServerReadFailedOffline: true, priorProjectionRetained: true, readOnlyUntilServer: true, noReplay: true, oneCreateOneHistory: true, explicitRecovery: true, durableOffline: false });
    const historyPaging = JSON.parse(await fs.readFile(path.join(evidence, 'firebase-history-paging-contract.json'), 'utf8'));
    const { finalIds, finalRawRecords, ...historyProof } = historyPaging;
    assert.deepEqual(historyProof, { actualSdk:true, isolatedSyntheticOwner:true, boundaryCounts:[0,1,49,50,51,100,101,500,501,563], progressiveLimits:[50,100,150,200,250], rawSdkOrder:true, tiesAndInclusiveCutoff:true, unicodeTieOrderVerified:true, unicodeCursorBoundaryVerified:true, subMillisecondNanosOrderVerified:true, wrongCursorRejected:true, headMiddleTailLive:true, cachePendingNotConfirmed:true, offlineServerReadRejected:true, foreignReadDenied:true, readQueriesNoWrites:true, beforeCutoffRetained:true, productionData:false });
    assert.equal(finalIds.length, 571); assert.equal(new Set(finalIds).size, 571);
    assert.deepEqual(finalRawRecords.map(row => row.id),finalIds,'Native exact raw SDK records and cursor must agree');
    // Independently traverse the exact same fixed owner/cutoff with the pinned Web SDK.
    // Only the synthetic local D owner is used; deployed PC runtime remains unchanged.
    const webHistory = await evaluatePhase('post-native D exact history oracle', async expectedOwner => {
        const { app, auth, db, authSdk, storeSdk, password } = window.testClient;
        console.log('taskify-web-proof D sign-in start');
        const user = await authSdk.signInWithEmailAndPassword(auth, 'taskify-test-d@example.invalid', password);
        const owner = user.user.uid;
        if(owner !== expectedOwner) throw Error('Unexpected synthetic D owner');
        console.log('taskify-web-proof D sign-in done');
        const base = storeSdk.query(storeSdk.collection(db, 'history'), storeSdk.where('userId','==',owner),
            storeSdk.where('timestamp','>=',new storeSdk.Timestamp(1600000000,123456000)), storeSdk.orderBy('timestamp','desc'));
        const checkedRows = snapshot => {
            if(snapshot.metadata.fromCache || snapshot.metadata.hasPendingWrites) throw Error('Unconfirmed Web history');
            return snapshot.docs.map(doc => {
                const data = doc.data();
                if(data.userId !== owner || !(data.timestamp instanceof storeSdk.Timestamp)) throw Error('Invalid or foreign Web history');
                return {id:doc.id, seconds:data.timestamp.seconds, nanoseconds:data.timestamp.nanoseconds};
            });
        };
        // Same FirebaseApp/auth provider, pinned official read-only Lite API.
        // Connect the same Lite instance before the actual product reader uses it.
        const liteSdk=await import('https://www.gstatic.com/firebasejs/9.23.0/firebase-firestore-lite.js');
        const liteDb=liteSdk.getFirestore(app);
        liteSdk.connectFirestoreEmulator(liteDb,'127.0.0.1',8080);
        const {createHistoryLiteReader}=await import('/src/services/historyLiteRead.js?v=tasks-history-integrity-v1');
        const {validateHistoryPage}=await import('/src/services/historyPaging.js?v=tasks-history-integrity-v1');
        const reader=createHistoryLiteReader(app);
        window.testClient.historyReader=reader;
        const cutoff={seconds:1600000000,nanoseconds:123456000};
        const liteTraverse=async size=>{
            const ordered=[];let anchor=null;
            for(let i=0;i<20;i++) {
                const fetched=await reader({owner,cutoff,after:anchor?.cursor??null,limit:size+1});
                const checked=validateHistoryPage(fetched,{owner,cutoff,anchor,requested:size+1});
                const shown=checked.slice(0,size);
                ordered.push(...shown.map(({row})=>({id:row.id,seconds:row.timestamp.seconds,nanoseconds:row.timestamp.nanoseconds})));
                if(checked.length<=size) return ordered;
                anchor=shown.at(-1);
            }
            throw Error('Synthetic Lite traversal exceeded expected bound');
        };
        try {
            // Cold Lite reads before the Full SDK D query warms its cache.
            const liteCold50=await liteTraverse(50), liteCold250=await liteTraverse(250);
            console.log('taskify-web-proof D raw start');
            const raw = checkedRows(await storeSdk.getDocsFromServer(base));
            console.log('taskify-web-proof D raw done');
            const traverse = async limit => {
                const ids = []; let after = null;
                for (let i=0;i<20;i++) {
                    const q = after === null ? storeSdk.query(base,storeSdk.limit(limit+1)) :
                        storeSdk.query(base,storeSdk.startAfter(after),storeSdk.limit(limit+1));
                    console.log('taskify-web-proof D page '+limit+' '+i+' start');
                    const snapshot = await storeSdk.getDocsFromServer(q);
                    console.log('taskify-web-proof D page '+limit+' '+i+' done');
                    const shown = checkedRows(snapshot).slice(0,limit);
                    ids.push(...shown.map(row => row.id));
                    if(snapshot.size<=limit) return ids;
                    after=snapshot.docs[shown.length-1];
                }
                throw Error('Synthetic Web paging exceeded expected bound');
            };
            const paged50=await traverse(50), paged250=await traverse(250);
            // The same read-only Lite adapter also works after the Full SDK's
            // unbounded synthetic oracle and cursor queries populated cache.
            return {paged50,paged250,raw,liteCold50,liteCold250,
                liteWarm50:await liteTraverse(50),liteWarm250:await liteTraverse(250)};
        } finally {
            console.log('taskify-web-proof D sign-out start');
            await authSdk.signOut(auth);
            console.log('taskify-web-proof D sign-out done');
        }
    },owners.D);
    const webRawIds = webHistory.raw.map(row => row.id);
    assert.equal(webRawIds.length,571); assert.equal(new Set(webRawIds).size,571);
    assert.deepEqual(new Set(webRawIds),new Set(finalIds),'Both full raw SDK queries must observe the same complete ID set');
    const bmp = 'paging-d-0316\uE000';
    const supplementary = 'paging-d-0316\uD83E\uDDEA';
    assert.deepEqual(finalIds.slice(249,251),[supplementary,bmp],'Android exact Unicode tie crosses both page boundaries');
    assert.deepEqual(webRawIds.slice(249,251),[bmp,supplementary],'Pinned Web SDK exact Unicode tie crosses both page boundaries');
    const expectedWebRaw = [...finalRawRecords];
    [expectedWebRaw[249],expectedWebRaw[250]] = [expectedWebRaw[250],expectedWebRaw[249]];
    assert.deepEqual(webHistory.raw,expectedWebRaw,'Only the known adjacent Unicode document-key tie order may differ; every exact timestamp must match');
    const pair = new Set([bmp,supplementary]);
    const canonicalIds = finalIds.filter(id => !pair.has(id));
    assert.equal(canonicalIds.length,569);
    assert.ok(canonicalIds.every(id => /^[\x00-\x7F]+$/.test(id)));
    assert.deepEqual(webRawIds.filter(id => !pair.has(id)),canonicalIds,'Complete raw ASCII ID order agrees');
    const knownWebUnicodeCursorDefect = [];
    for(const [limit, paged] of [[50,webHistory.paged50],[250,webHistory.paged250]]) {
        const webPagedSet = new Set(paged);
        const observed = {
            limit, rawCount:webRawIds.length, pagedCount:paged.length,
            missing:webRawIds.filter(id => !webPagedSet.has(id)),
            unexpected:paged.filter(id => !webRawIds.includes(id)),
            duplicateIds:[...webPagedSet].filter(id => paged.filter(entry => entry === id).length > 1),
            firstMismatch:webRawIds.findIndex((id,index) => id !== paged[index])
        };
        // Known-negative characterization of the *unchanged* pinned 9.23
        // desktop SDK, reproduced at both actual cursor boundaries. The
        // Android product must still pass its complete 571-record traversal.
        // Do not treat arbitrary missing IDs, a duplicate, or a different
        // ordering as acceptable; an SDK fix requires updating this oracle.
        console.log('Pinned Web 9.23 synthetic Unicode cursor limitation', JSON.stringify(observed));
        assert.deepEqual(observed,{
            limit, rawCount:571, pagedCount:570, missing:[supplementary],
            unexpected:[], duplicateIds:[], firstMismatch:250
        },'Only the explicitly reproduced pinned Web Unicode cursor omission is characterized');
        assert.deepEqual(paged,webRawIds.filter(id => id !== supplementary),'Every other paginated record must retain exact raw SDK order');
        assert.deepEqual(paged.filter(id => !pair.has(id)),canonicalIds,'All 569 canonical ASCII records must survive in exact native order');
        knownWebUnicodeCursorDefect.push(observed);
    }
    const byId = new Map(webHistory.raw.map(row => [row.id,row]));
    for(const id of [bmp,supplementary]) {
        assert.deepEqual(byId.get(id),{id,seconds:1600000063,nanoseconds:123456000},'Exact equal Unicode tie timestamp');
    }
    for(const [id,nanoseconds] of [['paging-d-nano-low',123457000],['paging-d-nano-high',123458000]]) {
        assert.deepEqual(byId.get(id),{id,seconds:1600000000,nanoseconds},'Exact unequal sub-millisecond timestamp');
    }
    assert.ok(webRawIds.indexOf('paging-d-nano-high') < webRawIds.indexOf('paging-d-nano-low'));
    // Raw synthetic proof retained for independent review of exact equality
    // and the one known-negative Web omission; no UID/account metadata.
    await fs.writeFile(path.join(evidence,'web-history-paging-oracle.json'),JSON.stringify({
        pinnedWebSdk:'9.23.0', syntheticOwnerD:true, productionData:false,
        sourceSha:process.env.SOURCE_SHA, rawRecords:webHistory.raw,
        paged50:webHistory.paged50, paged250:webHistory.paged250,
        knownUnicodeCursorDefect:knownWebUnicodeCursorDefect
    },null,2)+'\n');
    // The Full SDK's characterized defect above is intentionally retained.
    // The actual product Lite reader must reproduce the exact Android raw
    // membership and server order, with no local re-sort or waived omission.
    for (const key of ['liteCold50','liteCold250','liteWarm50','liteWarm250']) {
        assert.deepEqual(webHistory[key],finalRawRecords,key+' actual Lite reader must traverse all exact native rows');
    }
    await fs.writeFile(path.join(evidence,'web-desktop-history-D-proof.json'),JSON.stringify({
        sourceSha:process.env.SOURCE_SHA,pinnedLiteSdk:'9.23.0',productionData:false,
        liteCold50:webHistory.liteCold50,liteCold250:webHistory.liteCold250,
        liteWarm50:webHistory.liteWarm50,liteWarm250:webHistory.liteWarm250
    },null,2)+'\n');
    const capacityContract = JSON.parse(await fs.readFile(path.join(evidence, 'firebase-capacity-contract.json'), 'utf8'));
    assert.deepEqual(capacityContract, { actualSdk:true, isolatedSyntheticOwner:true, tasksBeforeCreate:199, tasksFull:200, fullCreateNoWrite:true, existingMutationsAtFull:true, taskOverflowAtLeast:201, taskWatchNoPartial:true, historyFull:500, historyOverflowAtLeast:501, historyWatchNoPartial:true, historyCutoffInclusive:true, taskFixturesCleaned:true, productionData:false });
    const calendarAgenda = JSON.parse(await fs.readFile(path.join(evidence, 'firebase-calendar-contract.json'), 'utf8'));
    assert.deepEqual(calendarAgenda, { actualSdkMonthProjection: true, pastImportedVisible: true, localDayExact: true, navigationWritesZero: true, historicalMonthRetainedOffline: true, readOnlyOffline: true, explicitServerRetry: true, sameMonthRecovered: true, sharedEditorPreservesDueNanos: true, taskDataRestored: true, productionData: false });
    const kanbanContract = JSON.parse(await fs.readFile(path.join(evidence, 'firebase-kanban-contract.json'), 'utf8'));
    assert.deepEqual(kanbanContract, { actualSdkOwner:'E', foreignReadDenied:true, actualBoardBothLanes:true,
        literalSearchBothLanes:true, navigationWritesZero:true, physicalCompleteAndReopen:true, exactServerProjection:true,
        canonicalCompletionOrder:true, unchangedTaskFields:true, historyExactlyTwo:true, productionData:false });
    // Independent actual WebSDK read of the isolated E owner's final board
    // movement, without changing the unchanged desktop application or any
    // shared A/B/C/D fixture. All synthetic timestamps keep their full nanos.
    const kanbanWeb = await evaluatePhase('post-native E exact Kanban oracle', async expectedOwner => {
        const {auth,db,authSdk,storeSdk,password} = window.testClient;
        console.log('taskify-web-proof E sign-in start');
        const user = await authSdk.signInWithEmailAndPassword(auth,'taskify-test-e@example.invalid',password);
        const owner = user.user.uid;
        if(owner !== expectedOwner) throw Error('Unexpected synthetic E owner');
        console.log('taskify-web-proof E sign-in done');
        const stamp = value => {
            if(!(value instanceof storeSdk.Timestamp)) throw Error('Missing exact synthetic board timestamp');
            return {seconds:value.seconds,nanoseconds:value.nanoseconds};
        };
        const owned = async name => {
            const snap = await storeSdk.getDocsFromServer(storeSdk.query(storeSdk.collection(db,name),storeSdk.where('userId','==',owner)));
            if(snap.metadata.fromCache || snap.metadata.hasPendingWrites || snap.docs.some(doc => doc.data().userId !== owner)) throw Error('Unconfirmed or foreign board data');
            return snap.docs;
        };
        try {
            console.log('taskify-web-proof E tasks start');
            const tasks = (await owned('tasks')).map(doc => {
                const data = doc.data();
                return {id:doc.id,keys:Object.keys(data).sort(),text:data.text,completed:data.completed,order:data.order,
                    timestamp:stamp(data.timestamp),dueDate:data.dueDate === null ? null : stamp(data.dueDate),priority:data.priority};
            }).sort((a,b) => a.id.localeCompare(b.id));
            console.log('taskify-web-proof E tasks done');
            console.log('taskify-web-proof E history start');
            const history = (await owned('history')).map(doc => {
                const data = doc.data();
                return {id:doc.id,keys:Object.keys(data).sort(),action:data.action,taskText:data.taskText,timestamp:stamp(data.timestamp)};
            }).sort((a,b) => a.action.localeCompare(b.action));
            console.log('taskify-web-proof E history done');
            let foreignReadDenied = false;
            console.log('taskify-web-proof E foreign-read start');
            try { await storeSdk.getDocFromServer(storeSdk.doc(db,'tasks','fixture-2')); }
            catch(error) { if(error.code === 'permission-denied') foreignReadDenied = true; else throw error; }
            console.log('taskify-web-proof E foreign-read done');
            return {tasks,history,foreignReadDenied};
        } finally {
            console.log('taskify-web-proof E sign-out start');
            await authSdk.signOut(auth);
            console.log('taskify-web-proof E sign-out done');
        }
    },owners.E);
    const kanbanKeys = ['completed','dueDate','order','priority','text','timestamp','userId'];
    const kanbanStamp = {seconds:1798196400,nanoseconds:123456000};
    assert.deepEqual(kanbanWeb.tasks,[
        {id:'kanban-e-done',keys:kanbanKeys,text:'Kanban E terminada A+B',completed:true,order:30,timestamp:kanbanStamp,dueDate:null,priority:'none'},
        {id:'kanban-e-move',keys:kanbanKeys,text:'Kanban E mover A+B <b>literal</b>',completed:false,order:19,timestamp:kanbanStamp,dueDate:{seconds:1799999900,nanoseconds:654321000},priority:'none'},
        {id:'kanban-e-pending',keys:kanbanKeys,text:'Kanban E restante',completed:false,order:20,timestamp:kanbanStamp,dueDate:null,priority:'none'}
    ]);
    assert.equal(kanbanWeb.foreignReadDenied,true);
    assert.equal(kanbanWeb.history.length,2); assert.equal(new Set(kanbanWeb.history.map(row => row.id)).size,2);
    assert.deepEqual(kanbanWeb.history.map(row => row.action),['Task completed','Task marked incomplete']);
    for(const row of kanbanWeb.history) {
        assert.deepEqual(row.keys,['action','taskText','timestamp','userId']);
        assert.equal(row.taskText,'Kanban E mover A+B <b>literal</b>');
        assert.ok(Number.isInteger(row.timestamp.seconds) && Number.isInteger(row.timestamp.nanoseconds));
    }
    await fs.writeFile(path.join(evidence,'web-kanban-oracle.json'),JSON.stringify({
        syntheticOwnerE:true,productionData:false,sourceSha:process.env.SOURCE_SHA,...kanbanWeb
    },null,2)+'\n');
    const nativeThemes = JSON.parse(await fs.readFile(path.join(evidence, 'firebase-native-theme-contract.json'), 'utf8'));
    assert.deepEqual(nativeThemes, { modes: ['light','sepia','midnight','dark'], restored: 'midnight', sameTasks: true, privateDiskPreference: true, renderedBarContrast: true });
    assert.ok(typeof nativeDate.id === 'string' && nativeDate.id.length > 0 && Number.isInteger(nativeDate.seconds) && nativeDate.nanoseconds === 0);
    assert.equal(nativeDate.persistedClear, true);
    assert.equal(nativeDate.provisionalRotation, true);
    // Independently derive the selected local civil time from the exact timestamp.
    const civilParts = Object.fromEntries(new Intl.DateTimeFormat('en-CA', {
        timeZone: nativeDate.zone, year: 'numeric', month: '2-digit', day: '2-digit',
        hour: '2-digit', minute: '2-digit', hourCycle: 'h23',
    }).formatToParts(new Date(nativeDate.seconds * 1000)).map(part => [part.type, part.value]));
    assert.equal(nativeDate.civil, civilParts.year + '-' + civilParts.month + '-' + civilParts.day + ' ' + civilParts.hour + ':' + civilParts.minute);
    assert.notDeepEqual(await fs.readFile(path.join(evidence, 'firebase-native-journey.png')),
        await fs.readFile(path.join(evidence, 'firebase-native-entry.png')), 'Entry screenshot must be a different rendered frame');
    assert.notDeepEqual(await fs.readFile(path.join(evidence, 'firebase-native-editor.png')),
        await fs.readFile(path.join(evidence, 'firebase-native-entry.png')), 'Editor screenshot must be a different rendered frame');
    assert.notDeepEqual(await fs.readFile(path.join(evidence, 'firebase-native-feedback.png')),
        await fs.readFile(path.join(evidence, 'firebase-native-entry.png')), 'Feedback screenshot must be a different rendered frame');
    const roundtrip = await evaluatePhase('post-native A exact task and history readback', async expectedOwner => {
        const { auth, db, authSdk, storeSdk, password } = window.testClient;
        console.log('taskify-web-proof A sign-in start');
        const user = await authSdk.signInWithEmailAndPassword(auth, 'taskify-test-a@example.invalid', password);
        if(user.user.uid !== expectedOwner) throw Error('Unexpected synthetic A owner');
        console.log('taskify-web-proof A sign-in done');
        console.log('taskify-web-proof A readback start');
        const q = storeSdk.query(storeSdk.collection(db, 'tasks'), storeSdk.where('userId', '==', user.user.uid));
        const snapshot = await storeSdk.getDocsFromServer(q);
        const records = snapshot.docs.map(doc => {
            const data = doc.data();
            return { id: doc.id, ...data, timestamp: data.timestamp.toDate().toISOString(), dueDate: data.dueDate?.toDate().toISOString() ?? null,
                duePrecision: data.dueDate ? { seconds: data.dueDate.seconds, nanoseconds: data.dueDate.nanoseconds } : null };
        });
        const history = await storeSdk.getDocsFromServer(storeSdk.query(storeSdk.collection(db, 'history'), storeSdk.where('userId', '==', user.user.uid)));
        const cutoff = new Date();
        cutoff.setDate(cutoff.getDate() - 30);
        const currentHistory = await storeSdk.getDocsFromServer(storeSdk.query(storeSdk.collection(db, 'history'),
            storeSdk.where('userId', '==', user.user.uid), storeSdk.where('timestamp', '>=', cutoff),
            storeSdk.orderBy('timestamp', 'desc')));
        const recentFixtureIds = currentHistory.docs.map(doc => doc.id).filter(id => id.startsWith('view-history-'));
        const oldStillExists = (await storeSdk.getDocFromServer(storeSdk.doc(db, 'history', 'view-history-old'))).exists();
        const liveProof = (await storeSdk.getDocFromServer(storeSdk.doc(db, 'history', 'history-live-proof'))).data()?.taskText;
        let foreignHistoryDenied = false;
        try { await storeSdk.getDocFromServer(storeSdk.doc(db, 'history', 'view-history-b')); }
        catch (error) { foreignHistoryDenied = error.code === 'permission-denied'; }
        let foreignDenied = false;
        try { await storeSdk.getDocFromServer(storeSdk.doc(db, 'tasks', 'fixture-foreign')); }
        catch (error) { foreignDenied = error.code === 'permission-denied'; }
        console.log('taskify-web-proof A readback done');
        console.log('taskify-web-proof A sign-out start');
        await authSdk.signOut(auth);
        console.log('taskify-web-proof A sign-out done');
        return { records, actions: history.docs.map(doc => doc.data().action), foreignDenied, recentFixtureIds, oldStillExists, liveProof, foreignHistoryDenied };
    },owners.A);
    assert.equal(roundtrip.foreignDenied, true);
    assert.equal(roundtrip.foreignHistoryDenied, true);
    assert.equal(roundtrip.oldStillExists, true, 'Read-only history must not delete expired rows');
    assert.equal(roundtrip.liveProof, 'Actualización en vivo');
    assert.deepEqual(roundtrip.recentFixtureIds, [7,6,5,4,3,2,1].map(i => 'view-history-a-' + i));
    assert.equal(roundtrip.records.find(task => task.id === 'fixture-6').text, 'ÁRBOL 🐉 <b>literal</b>');
    assert.equal(roundtrip.records.find(task => task.id === 'fixture-3').text, 'Café FINAL ✨');
    assert.equal(roundtrip.records.length, 8, 'Seven fixture tasks plus one retained native task');
    assert.equal(roundtrip.records.filter(task => task.text === 'Android round trip retained').length, 1);
    const retainedWithNativeDue = roundtrip.records.find(task => task.id === nativeDate.id);
    assert.equal(retainedWithNativeDue?.text, 'Android round trip retained');
    assert.deepEqual(retainedWithNativeDue.duePrecision, { seconds: nativeDate.seconds, nanoseconds: nativeDate.nanoseconds });
    assert.equal(roundtrip.records.filter(task => task.text === '<b>Android Firebase sintético</b>').length, 0);
    const boundary = roundtrip.records.find(task => task.id === 'fixture-7');
    assert.equal(boundary.extensionMarker, 'preserve-me');
    assert.equal(boundary.dueDate, '2026-12-31T23:15:00.000Z');
    const overdue = roundtrip.records.find(task => task.id === 'fixture-2');
    assert.equal(overdue.text, 'Tarea vencida editada sin perder precisión');
    assert.deepEqual(overdue.duePrecision, overduePrecisionBefore, 'Native text edit must preserve the exact stored instant');
    for (const action of ['Task created', 'Task edited', 'Task completed', 'Task marked incomplete', 'Task deleted']) {
        assert.ok(roundtrip.actions.includes(action), 'Compatible history action absent: ' + action);
    }
    const orderAfter = await evaluatePhase('post-native B exact pending order readback', async expectedOwner => {
        const { auth, db, authSdk, storeSdk, password } = window.testClient;
        console.log('taskify-web-proof B sign-in start');
        const user = await authSdk.signInWithEmailAndPassword(auth, 'taskify-test-b@example.invalid', password);
        if(user.user.uid !== expectedOwner) throw Error('Unexpected synthetic B owner');
        console.log('taskify-web-proof B sign-in done');
        console.log('taskify-web-proof B readback start');
        const snapshot = await storeSdk.getDocsFromServer(storeSdk.query(storeSdk.collection(db, 'tasks'), storeSdk.where('userId', '==', user.user.uid)));
        const encode = value => value ? { seconds: value.seconds, nanoseconds: value.nanoseconds } : null;
        const records = snapshot.docs.map(doc => {
            const data = doc.data();
            return { id: doc.id, ...data, timestamp: encode(data.timestamp), dueDate: encode(data.dueDate) };
        });
        const pending = await storeSdk.getDocsFromServer(storeSdk.query(storeSdk.collection(db, 'tasks'),
            storeSdk.where('userId', '==', user.user.uid), storeSdk.where('completed', '==', false), storeSdk.orderBy('order', 'asc')));
        const history = await storeSdk.getDocsFromServer(storeSdk.query(storeSdk.collection(db, 'history'), storeSdk.where('userId', '==', user.user.uid)));
        console.log('taskify-web-proof B readback done');
        console.log('taskify-web-proof B sign-out start');
        await authSdk.signOut(auth);
        console.log('taskify-web-proof B sign-out done');
        return { records, pending: pending.docs.map(doc => doc.id), historyIds: history.docs.map(doc => doc.id) };
    },owners.B);
    const expectedOrder = ['reorder-b-1', 'fixture-foreign', 'reorder-b-2', 'reorder-b-3'];
    assert.deepEqual(orderAfter.pending, expectedOrder);
    assert.deepEqual(sortTaskList(orderAfter.records.filter(task => !task.completed)).map(task => task.id), expectedOrder);
    assert.deepEqual(orderAfter.historyIds, ['view-history-b'], 'Reorder must not invent a history mutation');
    assert.equal(orderAfter.records.length, orderBefore.length, 'No owner task lost or duplicated by reorder');
    for (const before of orderBefore) {
        const after = orderAfter.records.find(task => task.id === before.id);
        assert.ok(after);
        const position = expectedOrder.indexOf(before.id);
        assert.deepEqual(after, position < 0 ? before : { ...before, order: position }, 'Only pending order fields may change');
    }
    const hydrated = roundtrip.records.map(task => ({
        ...task, timestamp: new Date(task.timestamp), dueDate: task.dueDate ? new Date(task.dueDate) : null,
    }));
    for (const task of hydrated) Validator.task(task);
    const changes = hydrated.map(task => ({ type: 'added', id: task.id, data: task }));
    const owned = applySnapshotChanges([], changes, owners.A);
    assert.equal(owned.tasks.length, hydrated.length);
    assert.ok(owned.tasks.every(task => task.userId === owners.A));
    const foreignChanges = [{ type: 'added', id: 'foreign-view', data: { ...hydrated[0], userId: owners.B } }];
    assert.equal(applySnapshotChanges(owned.tasks, foreignChanges, owners.A).tasks.length, owned.tasks.length);
    const desktopHistoryProof = await runDesktopHistoryBrowserProof({page,phase,evidence,ownerB:owners.B});
    // This proof contains only synthetic record IDs/content/timestamps; never
    // credentials, owner UIDs, or production/user data.
    await fs.writeFile(path.join(evidence,'web-desktop-history-contract.json'),JSON.stringify({
        sourceSha:process.env.SOURCE_SHA,pinnedLiteSdk:'9.23.0',sameAppAuth:true,productionData:false,
        fullSdkKnownUnicodeCursorDefect:knownWebUnicodeCursorDefect,
        D:{liteCold50:webHistory.liteCold50,liteCold250:webHistory.liteCold250,
            liteWarm50:webHistory.liteWarm50,liteWarm250:webHistory.liteWarm250},
        F:desktopHistoryProof
    },null,2)+'\n');
    const receipt = {
        status: 'passed', project, production: false, googleSignIn: false, physicalAndroid: false,
        androidRuntimeApi: 36, taskCount: roundtrip.records.length, nativeWebSdkRoundTrip: true, nativeHomeVisibleRows,
        nativeDatePickerCivil: true, nativeDatePickerDuePrecision: true, nativePersistedDateClear: true, nativeProvisionalDateRotation: true, nativeLocalThemes: nativeThemes.modes, nativeThemeRestored: nativeThemes.restored, nativeThemePrivateDiskPreference: true, nativeThemeRenderedBarContrast: true,
        realWebRuntimeModified: true, desktopHistoryLiteReadOnly:true, desktopHistoryLiteStableRows:571, desktopHistoryLargeTieRows:desktopHistoryProof.traversedCount, freshPostNativeWebClient:true, boundedWebPhases:true, existingWebValidatorAndStateHelpers: true, sameProcessReadContinuity: readContinuity, nativeCalendarAgenda: calendarAgenda, nativeKanban:kanbanContract, nativeKanbanExactWebSdkReadback:true, nativeCapacity: capacityContract, nativeHistoryPaging: historyProof, historyCrossClientFullRawRecordsVerified:true, historyAndroidRawCursorOrderVerified:true, historyAndroidStableSyntheticRows:finalIds.length, historyWeb923UnicodeCursorKnownDefect:knownWebUnicodeCursorDefect, historyWebFullSdkUnicodePaginatedCompleteness:false, historyCanonicalAsciiOrderVerified:true,
        historyReadOnly30DayWindow: true, historyConfirmedLiveChange: true, historyExplicitRefresh: true, historyFixtureCount: roundtrip.recentFixtureIds.length,
        unicodeLiteralTaskSearch: true, historyForeignReadDenied: true,
        nativeWebSdkPendingOrder: true, orderFixtureCount: orderAfter.records.length, pendingOrderIds: expectedOrder,
        orderExistingFieldsPreserved: true, orderNoHistoryMutation: true,
        foreignReadDeniedBothClients: true, accountSwitch: 'A to B to A', historyActions: [...new Set(roundtrip.actions)].sort(),
        sourceSha: process.env.SOURCE_SHA, workflowRunUrl: process.env.WORKFLOW_RUN_URL,
    };
    await closeWebClient('post-native');
    await closeLocalServer();
    assert.ok(phases.length > 0 && phases.every(item => item.status === 'passed'), 'Every real Web proof phase must finish before the passing receipt');
    await fs.writeFile(path.join(evidence, 'firebase-roundtrip.json'), JSON.stringify(receipt, null, 2) + '\n');
    console.log('Native Firebase emulator and pinned Web SDK round trip passed; no real accounts or production data.');
} finally {
    await closeWebClient('failure cleanup');
    await closeLocalServer();
    if (phaseRunner.timedOut) {
        // A rejected deadline is not a Playwright cancellation primitive. Once
        // the real browser/server have been closed, do not keep an unresolved
        // driver promise or late launch alive in the job's Node process.
        console.error('Synthetic WebSDK deadline failed; all available evidence retained, no passing receipt.');
        process.exit(1);
    }
}
