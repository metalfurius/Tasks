import assert from 'node:assert/strict';
import test from 'node:test';
import { createWebPhaseRunner } from '../../scripts/native-web-phase.mjs';

function fixture() {
    const persisted = [], logs = [];
    const runner = createWebPhaseRunner({
        persist: async phases => { persisted.push(structuredClone(phases)); },
        log: message => logs.push(message),
        defaultDeadlineMs: 20,
    });
    return {runner,persisted,logs};
}

test('synthetic Web phase resolves once and records a passed result only after resolution', async () => {
    const {runner,persisted,logs} = fixture();
    let calls = 0;
    const output = await runner.run('actual successful read', async () => { calls++; return 571; },1000);
    assert.equal(output,571); assert.equal(calls,1); assert.equal(runner.timedOut,false);
    assert.equal(persisted[0][0].status,'running');
    assert.equal(persisted.at(-1)[0].status,'passed');
    assert.ok(Number.isFinite(persisted.at(-1)[0].elapsedMs));
    assert.ok(logs.some(line => line.includes('passed')));
});

test('an unresolved Web evaluate phase hits a real deadline with evidence and never retries or passes', async () => {
    const {runner,persisted,logs} = fixture();
    let calls = 0;
    await assert.rejects(runner.run('D synthetic raw read', () => {
        calls++; return new Promise(() => {});
    }), /Synthetic WebSDK phase timed out: D synthetic raw read/);
    assert.equal(calls,1); assert.equal(runner.timedOut,true);
    assert.equal(persisted[0][0].status,'running');
    assert.equal(persisted.at(-1)[0].status,'timeout');
    assert.ok(logs.some(line => line.includes('timeout')));
    assert.ok(!runner.phases.some(item => item.status === 'passed'));
});

test('an explicit SDK rejection stays a failure rather than a deadline or false success', async () => {
    const {runner,persisted} = fixture();
    const failure = Error('Synthetic read denied');
    let calls = 0;
    await assert.rejects(runner.run('denied synthetic read', async () => { calls++; throw failure; },1000), error => error === failure);
    assert.equal(calls,1); assert.equal(runner.timedOut,false);
    assert.equal(persisted.at(-1)[0].status,'failed');
});
