import assert from 'node:assert/strict';
import fs from 'node:fs/promises';
import path from 'node:path';
import { checkRelease, sha256 } from './release-integrity.mjs';

const root = process.cwd();
const destination = path.resolve(root, process.argv[2] || '_site');
assert.notEqual(destination, root);
const release = await checkRelease(root);
for (const name of ['android', 'contracts', 'tests', 'scripts', 'node_modules', '.github', '.knowledge', '.idea']) {
    await assert.rejects(fs.access(path.join(destination, name)), name + ' must not be in Pages');
}
async function walk(directory) {
    for (const entry of await fs.readdir(directory, { withFileTypes: true })) {
        const location = path.join(directory, entry.name);
        assert.equal(entry.isSymbolicLink(), false, 'no deployment symlinks');
        assert.doesNotMatch(entry.name, /\.(?:apk|aab|jks|keystore|gradle|kts)$/i, 'no native artifact in Pages');
        if (entry.isDirectory()) await walk(location);
    }
}
await walk(destination);
for (const [name, expected] of Object.entries(release.assets)) {
    assert.equal(sha256(await fs.readFile(path.join(destination, name))), expected, name + ' must remain byte-identical');
}
assert.equal(await fs.readFile(path.join(destination, 'site-revision.json'), 'utf8'), await fs.readFile('site-revision.json', 'utf8'));
console.log('Pages isolation passed: no native/tooling/fixture artifacts; ' + Object.keys(release.assets).length + ' runtime hashes match the declared release');
