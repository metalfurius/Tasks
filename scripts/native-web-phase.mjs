// Test harness only. A Playwright page.evaluate Promise need not settle;
// this runner never retries, substitutes data, or converts a deadline to pass.
class WebPhaseTimeout extends Error {}

export function createWebPhaseRunner({ persist, log = console.log, defaultDeadlineMs = 120_000 }) {
    const phases = [];
    let timedOut = false;
    const save = () => persist(phases);
    async function run(name, operation, deadlineMs = defaultDeadlineMs) {
        if (!Number.isFinite(deadlineMs) || deadlineMs <= 0) throw Error('Invalid synthetic Web SDK deadline');
        const state = {name, deadlineMs, status:'running'};
        phases.push(state);
        await save();
        log('[synthetic WebSDK] '+name+' started');
        const started = performance.now();
        let timer;
        try {
            const deadline = new Promise((_,reject) => {
                timer = setTimeout(() => reject(new WebPhaseTimeout('Synthetic WebSDK phase timed out: '+name)), deadlineMs);
            });
            const result = await Promise.race([Promise.resolve().then(operation),deadline]);
            state.status = 'passed';
            return result;
        } catch (error) {
            state.status = error instanceof WebPhaseTimeout ? 'timeout' : 'failed';
            if (state.status === 'timeout') timedOut = true;
            throw error;
        } finally {
            clearTimeout(timer);
            state.elapsedMs = Math.round(performance.now()-started);
            await save();
            log('[synthetic WebSDK] '+name+' '+state.status+' ('+state.elapsedMs+'ms)');
        }
    }
    return {phases, save, run, get timedOut() { return timedOut; }};
}
