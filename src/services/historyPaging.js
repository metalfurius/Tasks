// Read-only desktop History browsing. No SDK, writes, storage or owner data in logs.
export const HISTORY_PAGE_SIZE = 50;
export const HISTORY_SEGMENT_MAX = 250;
const READ_DEADLINE_MS = 30_000;
const encoder = new TextEncoder();
const decoder = new TextDecoder('utf-8', { fatal: true, ignoreBOM: true });

const civil = date => [date.getFullYear(),date.getMonth(),date.getDate(),date.getHours(),
    date.getMinutes(),date.getSeconds(),date.getMilliseconds()];
function instantAt(ms) {
    const seconds = Math.floor(ms / 1000);
    return Object.freeze({ seconds, nanoseconds: (ms - seconds * 1000) * 1000000 });
}
export function historyWindow(now = new Date()) {
    if (!Number.isFinite(now.getTime())) throw Error('Invalid history clock');
    const cutoff = new Date(now.getTime());
    cutoff.setDate(cutoff.getDate() - 30);
    // Match ZonedDateTime.minusDays: retain the starting offset if the civil
    // target is ambiguous and that offset is valid; otherwise use compatible
    // local calendar resolution (earlier overlap, forward through a gap).
    const preferred = new Date(cutoff.getTime() + (now.getTimezoneOffset() - cutoff.getTimezoneOffset()) * 60000);
    const resolved = preferred.getTimezoneOffset() === now.getTimezoneOffset() &&
        civil(preferred).every((value,index) => value === civil(cutoff)[index]) ? preferred : cutoff;
    return Object.freeze({ cutoff: instantAt(resolved.getTime()), cutoffMs: resolved.getTime(),
        openedAtMs: now.getTime(), zone: Intl.DateTimeFormat().resolvedOptions().timeZone });
}
const instantValid = value => value && Number.isSafeInteger(value.seconds) &&
    Number.isInteger(value.nanoseconds) && value.nanoseconds >= 0 && value.nanoseconds < 1e9;
const compareInstant = (a,b) => Math.sign(a.seconds - b.seconds || a.nanoseconds - b.nanoseconds);
function compareUtf8(a,b) {
    const x = encoder.encode(a), y = encoder.encode(b);
    for (let i=0; i<Math.min(x.length,y.length); i++) if (x[i] !== y[i]) return Math.sign(x[i]-y[i]);
    return Math.sign(x.length-y.length);
}
export function compareHistoryDescending(a,b) {
    return -compareInstant(a.timestamp,b.timestamp) || -compareUtf8(a.id,b.id);
}
const sameRow = (a,b) => a.id === b.id && a.userId === b.userId && a.action === b.action &&
    a.taskText === b.taskText && compareInstant(a.timestamp,b.timestamp) === 0;
const sameEntry = (a,b) => !!a && !!b && sameRow(a.row,b.row);

export function validateHistoryPage(entries, { owner, cutoff, anchor, requested }) {
    if (!Array.isArray(entries) || entries.length > requested) throw Error('Invalid history page size');
    let previous = anchor?.row ?? null;
    const seen = new Set();
    return entries.map(entry => {
        const row = entry?.row;
        if (!row || !entry.cursor || typeof entry.cursor !== 'object' || typeof row.id !== 'string' || !row.id ||
            row.id.includes('/') || decoder.decode(encoder.encode(row.id)) !== row.id ||
            seen.has(row.id) || row.userId !== owner || typeof row.action !== 'string' ||
            typeof row.taskText !== 'string' || !instantValid(row.timestamp) ||
            compareInstant(row.timestamp,cutoff) < 0 ||
            (previous && compareHistoryDescending(previous,row) >= 0)) {
            throw Error('Invalid, foreign, duplicate or out-of-order history page');
        }
        seen.add(row.id);
        const record = Object.freeze({ id:row.id, userId:row.userId, action:row.action,
            taskText:row.taskText, timestamp:Object.freeze({
                seconds:row.timestamp.seconds, nanoseconds:row.timestamp.nanoseconds
            }) });
        previous = record;
        return Object.freeze({ row:record, cursor:entry.cursor });
    });
}

export function createHistoryController({ read, getOwner, clock = () => new Date(),
    deadlineMs = READ_DEADLINE_MS } = {}) {
    if (typeof read !== 'function' || typeof getOwner !== 'function') throw Error('History reader and owner required');
    let visible = false, owner = null, window = null, epoch = 0, page = null;
    let status = 'closed', reason = null, confirmedAt = null, pending = null, queued = null;
    const observers = new Set();
    const current = () => visible && owner && getOwner() === owner && window;
    const mayPublish = ticket => !ticket.expired && epoch === ticket.epoch &&
        current() && owner === ticket.owner && window === ticket.window;
    const state = () => {
        // Never expose a detached account's projection to a new consumer.
        const admitted = !!current();
        return Object.freeze({
            visible, status: admitted ? status : visible ? 'signed-out' : 'closed',
            reason: admitted ? reason : null, requestPending: !!pending,
            rows: admitted && page ? page.shown.map(entry=>entry.row) : [],
            confirmedAt: admitted ? confirmedAt : null,
            cutoffMs: admitted ? window.cutoffMs : null, zone: admitted ? window.zone : null,
            segment: admitted && page ? page.number : 1,
            hasMore: !!(admitted && page?.lookahead),
            nextKind: page?.limit === HISTORY_SEGMENT_MAX ? 'segment' : 'grow',
            canLoadMore: !!(admitted && page?.lookahead && status === 'ready' && !pending),
            canRefresh: !!(admitted && !pending)
        });
    };
    function notify() { const value=state(); for (const observer of observers) observer(value); }
    function retire() { epoch++; queued = null; }
    function forget() { retire(); page=null; confirmedAt=null; reason=null; }
    function fail(failure) { status = page ? 'historical' : 'unavailable'; reason = failure; notify(); }
    async function readExact(ticket, limit, anchor) {
        if (!mayPublish(ticket)) return null;
        const raw = await read({ owner:ticket.owner.uid, cutoff:ticket.window.cutoff, after:anchor?.cursor ?? null, limit:limit+1,
            isCurrent:()=>mayPublish(ticket) });
        if (!mayPublish(ticket)) return null;
        return validateHistoryPage(raw,{owner:ticket.owner.uid,cutoff:ticket.window.cutoff,anchor,requested:limit+1});
    }
    function matchesKnown(raw, previous) {
        if (!previous.lookahead) return false;
        const known = [...previous.shown,previous.lookahead];
        return raw.length >= known.length && known.every((entry,index)=>sameEntry(entry,raw[index]));
    }
    function accept(raw, anchor, limit, number) {
        page = { anchor, limit, number, shown:raw.slice(0,limit), lookahead:raw[limit] ?? null };
        confirmedAt = clock().getTime();
        status='ready'; reason=null;
    }
    async function operate(kind) {
        if (!current() || pending) return false;
        const previous=page;
        const ticket={owner,window,epoch,expired:false};
        pending=ticket; status='loading'; reason=null; notify();
        let timer;
        // A time-out retires the result, but does not release the actual
        // pending SDK Promise. A second click cannot launch overlapping reads.
        const timed = new Promise(resolve => {
            timer=setTimeout(() => {
                const publish = mayPublish(ticket);
                ticket.expired=true;
                if (publish) fail('timeout');
                else if (pending===ticket && current() && status==='waiting') {
                    reason='timeout'; notify();
                }
                resolve(false);
            },deadlineMs);
        });
        const actual = (async () => {
            try {
                if (kind==='refresh') {
                    const raw=await readExact(ticket,HISTORY_PAGE_SIZE,null);
                    if (!raw || !mayPublish(ticket)) return false;
                    accept(raw,null,HISTORY_PAGE_SIZE,1);
                } else if (kind==='grow') {
                    const limit=HISTORY_SEGMENT_MAX;
                    const raw=await readExact(ticket,limit,previous.anchor);
                    if (!raw || !mayPublish(ticket)) return false;
                    if (!matchesKnown(raw,previous)) { fail('changed'); return false; }
                    accept(raw,previous.anchor,limit,previous.number);
                } else {
                    // Retire a segment only after the known prefix and +1
                    // witness survive a bounded recheck, and then the next
                    // page begins at exactly that previously verified witness.
                    const old=await readExact(ticket,previous.limit,previous.anchor);
                    if (!old || !mayPublish(ticket)) return false;
                    if (!matchesKnown(old,previous)) { fail('changed'); return false; }
                    const anchor=old[previous.limit-1];
                    const raw=await readExact(ticket,HISTORY_PAGE_SIZE,anchor);
                    if (!raw || !mayPublish(ticket)) return false;
                    const retiredIds=new Set(previous.shown.map(entry=>entry.row.id));
                    if (!sameEntry(previous.lookahead,raw[0]) || raw.some(entry=>retiredIds.has(entry.row.id))) {
                        fail('changed'); return false;
                    }
                    accept(raw,anchor,HISTORY_PAGE_SIZE,previous.number+1);
                }
                return true;
            } catch {
                if (mayPublish(ticket)) fail('read-failed');
                return false;
            } finally {
                clearTimeout(timer);
                if (pending===ticket) pending=null;
                const next=queued; queued=null;
                notify();
                // Only the latest newly opened view/owner may queue a single
                // initial read while an obsolete earlier request is settling.
                if (next && next===window && current() && !pending && status==='waiting') void operate('refresh');
            }
        })();
        return Promise.race([actual,timed]);
    }
    function startForOwner() {
        forget(); owner=getOwner(); window=owner ? historyWindow(clock()) : null;
        status=owner ? pending ? 'waiting' : 'loading' : 'signed-out';
        if (owner && pending) queued=window;
        notify();
        return owner && !pending ? operate('refresh') : Promise.resolve(false);
    }
    return Object.freeze({
        state,
        subscribe(observer) { observers.add(observer); observer(state()); return ()=>observers.delete(observer); },
        open() { if (visible) return Promise.resolve(false); visible=true; return startForOwner(); },
        close() { visible=false; forget(); owner=null; window=null; status='closed'; notify(); },
        ownerChanged() { if (visible) return startForOwner(); forget(); owner=null; window=null; status='closed'; notify(); return Promise.resolve(false); },
        refresh() { return visible && current() ? operate('refresh') : Promise.resolve(!visible); },
        loadOlder() {
            if (!state().canLoadMore) return Promise.resolve(false);
            return operate(page.limit===HISTORY_SEGMENT_MAX ? 'segment' : 'grow');
        },
        invalidate(expectedOwner) {
            if (!current() || expectedOwner!==owner) return;
            retire(); fail('changed');
        },
        async refreshAfterDestruction(expectedOwner) {
            if (!current() || expectedOwner!==owner) return true;
            // Explicit/possibly partial destructive cleanup must never retain
            // a historical projection of records that may have been erased.
            forget(); status=pending ? 'unavailable' : 'loading'; reason=pending ? 'changed' : null; notify();
            return pending ? false : operate('refresh');
        }
    });
}


// A verified task mutation is not undone because an independent History
// presentation query failed. Keep actual task-refresh rejection unchanged.
export async function reconcileDeletionViews({ refreshTasks, refreshHistory }) {
    const historyResult = Promise.resolve().then(refreshHistory).catch(()=>false);
    const [taskResult, historyVerified] = await Promise.all([
        Promise.resolve().then(refreshTasks),historyResult
    ]);
    return {taskResult,historyVerified:historyVerified!==false};
}
