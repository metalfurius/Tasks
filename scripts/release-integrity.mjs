import { createHash } from 'node:crypto';
import fs from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const META = /<meta name="taskify-release" content="(?:taskify-[a-f0-9]{64}|__TASKIFY_REVISION__)">/g;
const PLACEHOLDER = '<meta name="taskify-release" content="__TASKIFY_REVISION__">';
export const sha256 = bytes => createHash('sha256').update(bytes).digest('hex');
export const allowedAsset = name => /^(?:index\.html|styles\.css|manifest\.json|src\/(?:[A-Za-z0-9_-]+\/)*[A-Za-z0-9_-]+\.(?:js|css)|icons\/[A-Za-z0-9_-]+\.(?:png|ico))$/.test(name);

async function walk(root, directory) {
    const result = [];
    for (const entry of await fs.readdir(path.join(root, directory), { withFileTypes: true })) {
        const name = directory + '/' + entry.name;
        if (entry.isSymbolicLink()) throw new Error('Release assets must not be symlinks: ' + name);
        if (entry.isDirectory()) result.push(...await walk(root, name));
        else if (entry.isFile() && allowedAsset(name)) result.push(name);
        else throw new Error('Unexpected runtime asset: ' + name);
    }
    return result;
}

export function localReference(from, reference) {
    if (!reference || reference.startsWith('#') || /^(?:https:|data:)/.test(reference)) return null;
    if (/^(?:[a-z][a-z0-9+.-]*:|\/)/i.test(reference) || /[%\\]/.test(reference)) {
        throw new Error('Non-local or encoded runtime reference: ' + reference);
    }
    const clean = reference.split(/[?#]/, 1)[0];
    const resolved = path.posix.normalize(path.posix.join(path.posix.dirname(from), clean));
    if (!allowedAsset(resolved)) throw new Error('Runtime reference escapes release scope: ' + reference);
    return resolved;
}

export function buildFromFiles(files) {
    const names = Object.keys(files).sort();
    for (const required of ['index.html', 'styles.css', 'manifest.json', 'src/index.js', 'src/components/ui/installPrompt.js']) {
        if (!Object.hasOwn(files, required)) throw new Error('Missing runtime entry: ' + required);
    }
    for (const name of names) if (!allowedAsset(name)) throw new Error('Invalid asset path: ' + name);
    const index = files['index.html'].toString('utf8');
    if ((index.match(META) || []).length !== 1) throw new Error('Exactly one taskify-release meta marker is required');
    const normalizedIndex = index.replace(META, PLACEHOLDER);
    const hashes = Object.fromEntries(names.map(name => [name, sha256(name === 'index.html' ? normalizedIndex : files[name])]));
    const revision = 'taskify-' + sha256(JSON.stringify(hashes));
    const nextIndex = normalizedIndex.replace('__TASKIFY_REVISION__', revision);
    const assets = { ...hashes, 'index.html': sha256(nextIndex) };
    const external = new Set();
    const requests = new Set();
    function check(from, ref) {
        if (/^https:/.test(ref)) external.add(ref);
        const local = localReference(from, ref);
        if (local && !Object.hasOwn(files, local)) throw new Error('Missing referenced asset: ' + local);
        if (local) {
            const request = new URL(ref, 'https://codeoverdose.es/Tasks/' + from);
            request.hash = '';
            if (request.search && !/^\?v=[A-Za-z0-9_-]+$/.test(request.search)) throw new Error('Unsupported runtime query: ' + ref);
            requests.add(request.pathname.slice('/Tasks/'.length) + request.search);
        }
    }
    for (const match of index.matchAll(/\b(?:src|href)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s"'=\x60<>]+))/gi)) check('index.html', match[1] ?? match[2] ?? match[3]);
    for (const name of names) {
        if (name.endsWith('.js')) {
            const source = files[name].toString('utf8');
            for (const match of source.matchAll(/(?:\bfrom\s*|\bimport\s*(?:\(\s*)?)(['"])([^'"]+)\1/g)) check(name, match[2]);
        }
        if (name.endsWith('.css')) {
            const source = files[name].toString('utf8');
            for (const match of source.matchAll(/url\(\s*['"]?([^'")\s]+)['"]?\s*\)/g)) check(name, match[1]);
            for (const match of source.matchAll(/@import\s+(['"])([^'"]+)\1/gi)) check(name, match[2]);
        }
    }
    const manifest = JSON.parse(files['manifest.json'].toString('utf8'));
    if (manifest.id !== '/Tasks/' || manifest.scope !== './' || manifest.start_url !== './' || manifest.display !== 'standalone') {
        throw new Error('Manifest scope, identity and standalone entry must remain /Tasks/');
    }
    for (const icon of manifest.icons || []) check('manifest.json', icon.src);
    return {
        index: nextIndex,
        release: {
            schemaVersion: 1, application: 'taskify', revision,
            entrypoint: 'index.html', basePath: '/Tasks/',
            assets: Object.fromEntries(Object.entries(assets).sort(([a], [b]) => a.localeCompare(b, 'en'))),
            requests: [...requests].sort(),
            externalDependencies: [...external].sort(),
        },
    };
}

export async function buildRelease(root = ROOT) {
    const names = ['index.html', 'styles.css', 'manifest.json', ...await walk(root, 'src'), ...await walk(root, 'icons')];
    const files = {};
    for (const name of names.sort()) {
        const location = path.join(root, name);
        if (!(await fs.lstat(location)).isFile()) throw new Error('Asset is not a regular file: ' + name);
        files[name] = await fs.readFile(location);
    }
    return buildFromFiles(files);
}

export async function checkRelease(root = ROOT) {
    const built = await buildRelease(root);
    const release = JSON.parse(await fs.readFile(path.join(root, 'site-revision.json'), 'utf8'));
    if (JSON.stringify(release) !== JSON.stringify(built.release)) throw new Error('Stale release metadata: run npm run release:write');
    if (await fs.readFile(path.join(root, 'index.html'), 'utf8') !== built.index) throw new Error('Stale HTML revision marker');
    return built.release;
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) {
    const write = process.argv.includes('--write');
    (async () => {
        if (write) {
            const built = await buildRelease();
            await fs.writeFile(path.join(ROOT, 'index.html'), built.index);
            await fs.writeFile(path.join(ROOT, 'site-revision.json'), JSON.stringify(built.release, null, 2) + '\n');
        }
        const release = await checkRelease();
        console.log('Taskify release verified: ' + release.revision + ' (' + Object.keys(release.assets).length + ' assets)');
    })().catch(error => { console.error(error.message); process.exitCode = 1; });
}
