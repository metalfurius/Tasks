import assert from 'node:assert/strict';
import { test } from 'node:test';
import fs from 'node:fs/promises';
import { readNativeFixture, validateFixture, webProjection } from '../../scripts/native-contract.mjs';

test('native fixture is accepted by actual web validation/realtime ownership and preserves fields', async () => {
    const fixture = await readNativeFixture();
    const tasks = validateFixture(fixture);
    assert.equal(tasks.length, 7, 'must include tasks beyond initial five-item page');
    assert.deepEqual(tasks.map(task => task.id), fixture.tasks.filter(task => task.userId === fixture.owner).map(task => task.id));
    assert.equal(tasks.some(task => task.userId !== fixture.owner), false);
    const last = tasks.at(-1);
    assert.equal(last.text, '<b>Texto literal</b>');
    assert.equal(last.timestamp.nanoseconds, 123456789);
    assert.equal(new Intl.DateTimeFormat('en-CA', { timeZone: fixture.zone, year: 'numeric', month: '2-digit', day: '2-digit' }).format(last.dueDate.toDate()), '2027-01-01');
    assert.equal(last.dueDate.toDate().toISOString(), '2026-12-31T23:15:00.000Z');
    assert.equal(webProjection(fixture.tasks[0]).dueDate, null);
});

test('native sandbox and Pages exclusions do not broaden runtime or permissions', async () => {
    const config = await fs.readFile(new URL('../../_config.yml', import.meta.url), 'utf8');
    for (const name of ['android', 'contracts', 'tests', 'scripts', 'node_modules', '.github', '.knowledge']) {
        assert.ok(config.split('\n').includes('  - ' + name), name + ' excluded from Pages');
    }
    const manifest = await fs.readFile(new URL('../../android/app/src/main/AndroidManifest.xml', import.meta.url), 'utf8');
    assert.doesNotMatch(manifest, /<uses-permission\b/);
    assert.match(manifest, /android:allowBackup="false"/);
    assert.match(manifest, /android:usesCleartextTraffic="false"/);
    const gradle = await fs.readFile(new URL('../../android/app/build.gradle.kts', import.meta.url), 'utf8');
    assert.match(gradle, /applicationId = "es\.codeoverdose\.taskify\.demo"/);
    assert.doesNotMatch(gradle, /firebase|google-services|WebView/);
});
