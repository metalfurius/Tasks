// Production binding: the same view/controller/reader are exercised by the
// authenticated synthetic emulator browser journey, not a copied UI.
import historyService from '../../services/historyService.js?v=tasks-history-integrity-v1';
import searchService from '../../services/searchService.js?v=tasks-untrusted-content-rendering-v1';
import TabManager from '../ui/tabs.js?v=tasks-untrusted-content-rendering-v1';
import { createHistoryView } from './historyView.js?v=tasks-history-integrity-v1';

export default createHistoryView({controller:historyService.controller,searchService,tabManager:TabManager});
