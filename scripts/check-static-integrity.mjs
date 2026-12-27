import { access, readFile } from 'node:fs/promises';
import { dirname, extname, join, relative, resolve } from 'node:path';

const root = process.cwd();
const deliveryRevision = 'v=tasks-history-integrity-v1';
const existingRevision = 'v=tasks-untrusted-content-rendering-v1';
// Only the authorized history implementation and its dependency-importer
// closure receive a new URL. All untouched modules keep one existing identity.
const updatedModules = new Set([
    'src/index.js','src/app.js','src/components/tasks/taskForm.js','src/components/tasks/taskList.js',
    'src/components/tasks/taskItem.js','src/components/ui/configMenu.js','src/components/history/history.js',
    'src/components/history/historyView.js','src/components/history/historyRenderer.js',
    'src/services/historyService.js','src/services/historyPaging.js','src/services/historyLiteRead.js',
    'src/services/dataCleanupService.js'
]);
const index = await readFile(join(root, 'index.html'), 'utf8');
if (!index.includes(`src/index.js?${deliveryRevision}`) || !index.includes(`styles.css?${deliveryRevision}`)) {
    throw new Error(`Application entry is missing the ${deliveryRevision} delivery revision.`);
}
const staticReferences = [...index.matchAll(/(?:src|href)="([^"]+)"/g)]
    .map(match => match[1])
    .map(reference => reference.split(/[?#]/, 1)[0])
    .filter(reference => !/^(?:https?:|data:|#)/.test(reference));

for (const reference of staticReferences) {
    await access(join(root, reference));
}

const checked = new Set();
async function checkModule(path) {
    const absolutePath = resolve(path);
    if (checked.has(absolutePath)) return;
    checked.add(absolutePath);

    const contents = await readFile(absolutePath, 'utf8');
    const imports = [...contents.matchAll(/(?:\bfrom\s*|\bimport\s*(?:\(\s*)?)(['"])(\.\.?\/[^'"]+)\1/g)]
        .map(match => match[2]);

    for (const specifier of imports) {
        const imported = resolve(dirname(absolutePath), specifier.split(/[?#]/, 1)[0]);
        const candidate = extname(imported) ? imported : `${imported}.js`;
        const expected = updatedModules.has(relative(root,candidate).replaceAll('\\','/')) ? deliveryRevision : existingRevision;
        if (specifier.split('?')[1] !== expected) {
            throw new Error(`Local import ${specifier} in ${relative(root, absolutePath)} is missing canonical ${expected}.`);
        }
        await access(candidate);
        await checkModule(candidate);
    }
}

await checkModule(join(root, 'src', 'index.js'));
console.log(`Static integrity passed for ${staticReferences.length} index references and ${checked.size} modules.`);
