import { createEmptyState, createSearchEmptyState, createTextElement } from '../../utils/dom.js?v=tasks-untrusted-content-rendering-v1';
import { createHistoryItemElement } from './historyRenderer.js?v=tasks-history-integrity-v1';

const formatTime = (ms,zone) => new Intl.DateTimeFormat(undefined,{
    dateStyle:'medium',timeStyle:'short',timeZone:zone
}).format(new Date(ms));

export function createHistoryView({controller,searchService,tabManager}) {
    let container, status, scope, rows, more, refresh;
    function button(label, className, action) {
        const element=document.createElement('button');
        element.type='button'; element.textContent=label; element.className=className;
        element.addEventListener('click',()=>void action());
        return element;
    }
    function render(state=controller.state()) {
        if (!container) return;
        // A closed view/changed account never keeps another session's DOM rows.
        if (!state.visible || state.status==='signed-out') {
            rows.replaceChildren(); status.textContent=''; scope.textContent='';
            more.hidden=true; refresh.disabled=true; refresh.hidden=true; return;
        }
        const confirmed=state.confirmedAt!==null;
        if (state.status==='ready') status.textContent='Last server-confirmed read: '+formatTime(state.confirmedAt,state.zone)+'.';
        else if (state.status==='loading') status.textContent=confirmed
            ? 'Reading server… Showing the previous confirmed records until this read finishes.'
            : 'Reading history from the server…';
        else if (state.status==='waiting') status.textContent='Waiting for the previous request to finish.';
        else if (confirmed) status.textContent='Historical, unverified now. Last server-confirmed read: '+formatTime(state.confirmedAt,state.zone)+
            (state.reason==='changed' ? '. History changed; refresh from the beginning.' : '. Refresh to verify current history.');
        else status.textContent='History is unavailable. No server-confirmed records are loaded.';
        if (state.reason==='timeout') status.textContent+=' The request timed out. Wait for it to settle or reload this page before retrying.';
        else if (state.requestPending && state.status!=='loading') status.textContent+=' An earlier request is still settling; reload this page if it does not finish.';
        scope.textContent='History window: since '+formatTime(state.cutoffMs,state.zone)+' (inclusive, 30 local calendar days). '+
            'Segment '+state.segment+': '+state.rows.length+' loaded. Search matches only this loaded segment. '+
            'External changes may require Refresh; separate segments are not one atomic snapshot.';
        refresh.hidden=false;
        refresh.disabled=!state.canRefresh;
        more.hidden=!state.hasMore;
        more.disabled=!state.canLoadMore;
        more.textContent=state.nextKind==='segment'?'Show older segment':'Load up to 200 more';
        const filtered=searchService.filterBySearchTerm(state.rows,'taskText');
        if (filtered.length) {
            rows.replaceChildren(...filtered.map(item=>createHistoryItemElement(item,state.zone)));
        } else if (confirmed && state.rows.length && searchService.isSearchActive()) {
            rows.replaceChildren(createSearchEmptyState('No history in this loaded segment',searchService.getSearchTerm()));
        } else if (confirmed && state.status==='ready' && !state.rows.length) {
            rows.replaceChildren(createEmptyState('No history in this 30-day window'));
        } else {
            rows.replaceChildren();
        }
    }
    function tabChanged(name) {
        if (name==='history') void controller.open();
        else controller.close();
    }
    return Object.freeze({
        init() {
            container=document.getElementById('history-tasks');
            if (!container) return;
            status=createTextElement('p','','history-status');
            status.id='history-read-status'; status.setAttribute('role','status'); status.setAttribute('aria-live','polite');
            scope=createTextElement('p','','history-scope');
            refresh=button('Refresh from the beginning','load-more-btn history-refresh',()=>controller.refresh());
            refresh.id='history-refresh';
            rows=document.createElement('div'); rows.id='history-rows';
            more=button('Load more','load-more-btn',()=>controller.loadOlder()); more.id='history-more';
            container.replaceChildren(status,scope,refresh,rows,more);
            controller.subscribe(render);
            searchService.onSearchChanged(()=>render());
            tabManager.onTabChange(tabChanged);
            tabChanged(tabManager.getActiveTab());
        },
        renderHistory:render
    });
}
