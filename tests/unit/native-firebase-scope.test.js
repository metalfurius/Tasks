import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
const read = path => fs.readFile(path, 'utf8');

test('emulator SDK module is isolated from the local no-network demo and Pages', async () => {
    const demo = await read('android/app/build.gradle.kts');
    const demoManifest = await read('android/app/src/main/AndroidManifest.xml');
    assert.doesNotMatch(demo, /firebase-(?:auth|firestore)|firebase-bom|google-services/);
    assert.doesNotMatch(demoManifest, /android.permission.INTERNET/);
    const sandbox = await read('android/firebaseSandbox/build.gradle.kts');
    assert.match(sandbox, /applicationId = "es.codeoverdose.taskify.emulator"/);
    assert.match(sandbox, /withBuildType\("release"\)\) \{ it.enable = false/);
    assert.doesNotMatch(sandbox, /google-services/);
    const manifest = await read('android/firebaseSandbox/src/main/AndroidManifest.xml');
    assert.match(manifest, /android:allowBackup="false"/);
    assert.match(manifest, /android:fullBackupContent="false"/);
    assert.match(manifest, /android:dataExtractionRules="@xml\/data_extraction_rules"/);
    const extraction = await read('android/firebaseSandbox/src/main/res/xml/data_extraction_rules.xml');
    for (const section of ['cloud-backup', 'device-transfer']) {
        const content = extraction.split('<' + section + '>')[1]?.split('</' + section + '>')[0];
        assert.ok(content, section + ' exclusions missing');
        for (const domain of ['root', 'file', 'database', 'sharedpref', 'external']) {
            assert.ok(content.includes('<exclude domain="' + domain + '" path="." />'), section + ' ' + domain);
        }
    }
    const backend = await read('android/firebaseSandbox/src/main/java/es/codeoverdose/taskify/emulator/EmulatorBackend.kt');
    assert.match(backend, /PROJECT = "demo-taskify-native"/);
    assert.match(backend, /HOST = "10\.0\.2\.2"/);
    assert.match(backend, /Build.HARDWARE == "ranchu"/);
    assert.match(backend, /auth.useEmulator\(HOST, AUTH_PORT\)/);
    assert.match(backend, /db.useEmulator\(HOST, FIRESTORE_PORT\)/);
    assert.doesNotMatch(backend, /System.getenv|intent|google-services.json|firebaseapp.com/);
    const adapter = await read('android/firebaseSandbox/src/main/java/es/codeoverdose/taskify/emulator/FirebaseTaskAdapter.kt');
    const create = adapter.split('suspend fun create(')[1]?.split('suspend fun edit(')[0];
    assert.ok(create);
    assert.match(create, /db\.batch\(\)/);
    assert.doesNotMatch(create, /transaction\.get\(ref\)/);
    const historyQuery = adapter.split('private fun historyQuery(')[1]?.split('private fun history(ticket:')[0];
    assert.ok(historyQuery);
    assert.match(historyQuery, /whereEqualTo\("userId", ticket.uid\)/);
    assert.match(historyQuery, /whereGreaterThanOrEqualTo\("timestamp",/);
    assert.match(historyQuery, /Query.Direction.DESCENDING/);
    assert.match(historyQuery, /get\(Source.SERVER\)/);
    assert.match(historyQuery, /!result.metadata.isFromCache && !result.metadata.hasPendingWrites\(\)/);
    assert.match(historyQuery, /snapshot.metadata.isFromCache \|\| snapshot.metadata.hasPendingWrites\(\)/);
    assert.doesNotMatch(historyQuery, /\.delete\(|\.set\(|\.update\(/);
    const config = JSON.parse(await read('android/firebaseSandbox/emulators/firebase.json'));
    assert.deepEqual(config.emulators.auth, { host: '127.0.0.1', port: 9099 });
    assert.deepEqual(config.emulators.firestore, { host: '127.0.0.1', port: 8080 });
    const pages = await read('_config.yml');
    assert.match(pages, /- android/);
    assert.match(pages, /- contracts/);
    const workflow = await read('.github/workflows/android.yml');
    assert.match(workflow, /--project demo-taskify-native --only auth,firestore/);
    assert.doesNotMatch(workflow, /continue-on-error: true|secrets\./);
    assert.match(workflow, /firebaseSandbox:lintDebug/);
    assert.match(workflow, /:app:connectedDebugAndroidTest/);
});
