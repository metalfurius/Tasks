import fs from 'node:fs/promises';
import { Validator } from '../src/utils/validation.js';
import { applySnapshotChanges, sortTaskList } from '../src/utils/taskState.js';

export async function readNativeFixture() {
    return JSON.parse(await fs.readFile(new URL('../contracts/task-v1-fixtures.json', import.meta.url), 'utf8'));
}
export function webProjection(task) {
    const instant = value => value === null ? null : ({
        seconds: value.seconds, nanoseconds: value.nanoseconds,
        toDate() { return new Date(value.seconds * 1000 + value.nanoseconds / 1e6); },
    });
    return { ...task, timestamp: instant(task.timestamp), dueDate: instant(task.dueDate) };
}
export function validateFixture(fixture) {
    if (fixture.schemaVersion !== 1 || fixture.owner !== 'synthetic-user-a') throw new Error('Unexpected synthetic fixture');
    const tasks = fixture.tasks.map(webProjection);
    tasks.forEach(task => Validator.task(task));
    const result = applySnapshotChanges([], tasks.map(task => ({ type: 'added', id: task.id, data: task })), fixture.owner);
    return sortTaskList(result.tasks);
}
