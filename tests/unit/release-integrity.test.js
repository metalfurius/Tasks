import assert from 'node:assert/strict';
import test from 'node:test';
import { buildFromFiles, buildRelease, checkRelease, localReference, allowedAsset } from '../../scripts/release-integrity.mjs';

function fixture() {
    return {
        'index.html': Buffer.from('<meta name="taskify-release" content="__TASKIFY_REVISION__"><script type="module" src="src/index.js?v=fixture"></script>'),
        'styles.css': Buffer.from('body {}'),
        'manifest.json': Buffer.from(JSON.stringify({ id: '/Tasks/', scope: './', start_url: './', display: 'standalone', icons: [{ src: 'icons/icon.png' }] })),
        'src/index.js': Buffer.from("import './nested/app.js?v=fixture';"),
        'src/nested/app.js': Buffer.from('export const app = true;'),
        'src/components/ui/installPrompt.js': Buffer.from('export const install = true;'),
        'icons/icon.png': Buffer.from([1, 2, 3]),
    };
}

test('complete checked-out release is fresh, deterministic and contains real transitive assets', async () => {
    const first = await buildRelease();
    const second = await buildRelease();
    assert.deepEqual(first, second);
    assert.deepEqual(await checkRelease(), first.release);
    for (const name of ['src/app.js', 'src/services/taskService.js', 'src/services/firebase.js', 'src/components/ui/installPrompt.css', 'icons/android-chrome-512x512.png']) {
        assert.match(first.release.assets[name], /^[a-f0-9]{64}$/);
    }
    assert.ok(first.release.externalDependencies.includes('https://www.gstatic.com/firebasejs/9.23.0/firebase-auth.js'));
});

test('pure generation is stable and content sensitive, including HTML and images', () => {
    const files = fixture();
    const first = buildFromFiles(files);
    files['index.html'] = Buffer.from(first.index);
    assert.deepEqual(buildFromFiles(files), first);
    for (const name of Object.keys(files)) {
        const modified = { ...files, [name]: Buffer.concat([files[name], Buffer.from('\n')]) };
        if (name.endsWith('.json')) modified[name] = Buffer.from(files[name].toString().replace('"standalone"', '"standalone" ') );
        assert.notEqual(buildFromFiles(modified).release.revision, first.release.revision);
    }
});

test('rejects missing graph entries, marker ambiguity and changed manifest identity', () => {
    const files = fixture();
    const missing = { ...files }; delete missing['src/nested/app.js'];
    assert.throws(() => buildFromFiles(missing), /Missing referenced/);
    assert.throws(() => buildFromFiles({ ...files, 'index.html': Buffer.from('<title>no marker</title>') }), /Exactly one/);
    assert.throws(() => buildFromFiles({ ...files, 'index.html': Buffer.concat([files['index.html'], files['index.html']]) }), /Exactly one/);
    assert.throws(() => buildFromFiles({ ...files, 'manifest.json': Buffer.from('{"id":"/other/"}') }), /Manifest scope/);
});

test('path allowlist excludes auth, metadata, traversal, remote and encoded purge destinations', () => {
    for (const name of ['../gym/index.html', '/Tasks/index.html', 'src/../index.html', 'site-revision.json', '.firebaserc', 'https://example.org/x.js', 'src/%2e%2e/x.js']) {
        assert.equal(allowedAsset(name), false, name);
    }
    for (const ref of ['../../gym/index.html', '/index.html', '//example.org/x.js', '%2e%2e/index.html', '..\\index.html', 'javascript:bad']) {
        assert.throws(() => localReference('index.html', ref), /reference|scope/);
    }
    assert.equal(localReference('src/nested/app.js', '../index.js?v=fixture'), 'src/index.js');
    assert.equal(localReference('index.html', '#tasks'), null);
});

test('finds single-quoted, unquoted and whitespace-delimited HTML references and CSS imports', () => {
    for (const html of ["<script type='module' src='src/missing.js'></script>", '<link rel=stylesheet href=missing.css>', "<script src = 'src/missing.js'></script>"]) {
        const files = fixture(); files['index.html'] = Buffer.concat([files['index.html'], Buffer.from(html)]);
        assert.throws(() => buildFromFiles(files), /Missing referenced|scope/);
    }
    for (const css of ["@import 'missing.css';", '@import "missing.css";', '@import url("missing.css");']) {
        const files = fixture(); files['styles.css'] = Buffer.from(css);
        assert.throws(() => buildFromFiles(files), /Missing referenced|scope/);
    }
    assert.ok(buildFromFiles(fixture()).release.requests.includes('src/nested/app.js?v=fixture'));
});
