// DOM-only history renderer. Stored history values are written as text nodes.
import { createTextElement } from '../../utils/dom.js?v=tasks-untrusted-content-rendering-v1';

export function createHistoryItemElement(historyItem, zone) {
    const stamp=historyItem.timestamp;
    // Display precision is milliseconds; the paging controller retains the
    // exact seconds/nanoseconds separately for comparison and cursor identity.
    const date = typeof stamp.toDate === 'function' ? stamp.toDate()
        : Number.isSafeInteger(stamp.seconds) && Number.isInteger(stamp.nanoseconds)
            ? new Date(stamp.seconds*1000 + Math.floor(stamp.nanoseconds/1000000))
            : new Date(stamp);
    const options=zone ? {timeZone:zone} : {};
    const formattedDate = `${date.toLocaleDateString(undefined,options)} ${date.toLocaleTimeString(undefined,options)}`;

    const historyElement = document.createElement('div');
    historyElement.className = 'history-item';

    const actionElement = document.createElement('div');
    actionElement.appendChild(createTextElement('strong', historyItem.action));

    historyElement.append(
        actionElement,
        createTextElement('div', historyItem.taskText),
        createTextElement('div', formattedDate, 'history-timestamp')
    );

    return historyElement;
}
