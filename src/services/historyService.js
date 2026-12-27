// src/services/historyService.js
import { RateLimiter } from './rateLimiter.js?v=tasks-untrusted-content-rendering-v1';
import { Validator } from '../utils/validation.js?v=tasks-untrusted-content-rendering-v1';
import { auth, db } from './firebase.js?v=tasks-untrusted-content-rendering-v1';
import { createHistoryController } from './historyPaging.js?v=tasks-history-integrity-v1';
import authService from './authService.js?v=tasks-untrusted-content-rendering-v1';
import ToastService from './toastService.js?v=tasks-untrusted-content-rendering-v1';
import { runOwnedDeletion } from './dataDeletion.js?v=tasks-untrusted-content-rendering-v1';
import {
    collection, addDoc, query, where, writeBatch, getDocs, limit
} from "https://www.gstatic.com/firebasejs/9.23.0/firebase-firestore.js";

const MAX_HISTORY_AGE = 30 * 24 * 60 * 60 * 1000; // Existing deletion policy, independent of civil browsing window.
let liteReader;
const acceptedOwner = () => authService.currentUser && auth.currentUser === authService.currentUser ? authService.currentUser : null;
const controller = createHistoryController({
    getOwner: acceptedOwner,
    read: async request => {
        // History alone depends on Lite; a failed CDN import must not break
        // the existing Full-SDK application, task operations or cleanup.
        if (!liteReader) {
            const {createHistoryLiteReader} = await import('./historyLiteRead.js?v=tasks-history-integrity-v1');
            liteReader=createHistoryLiteReader(auth.app);
        }
        // Importing the optional module is asynchronous; recheck the captured
        // viewing session before any actual SDK request after that await.
        if (!request.isCurrent()) throw Error('History viewing session retired');
        return liteReader(request);
    }
});
const historyService = {
    controller,
    init() {
        authService.onAuthStateChanged(async user => {
            void controller.ownerChanged();
            if (user) {
                try {
                    await this.scheduleCleanup();
                } catch (error) {
                    console.error('Failed to schedule cleanup:', error);
                    ToastService.error('Failed to schedule history cleanup');
                }
            }
        });
    },
    async refresh(expectedOwner = authService.currentUser) {
        if (acceptedOwner() !== expectedOwner) return true;
        // The controller publishes truthful unavailable/historical status on
        // read failure; audit/task deletion success is not a read result.
        return controller.refresh();
    },
    async refreshAfterDestruction(expectedOwner) {
        return controller.refreshAfterDestruction(expectedOwner);
    },
    async scheduleCleanup() {
        // Run cleanup once a day
        setInterval(async () => {
            try {
                await this.cleanupOldHistory();
            } catch (error) {
                console.error('Scheduled history cleanup failed:', error);
                ToastService.error('Scheduled history cleanup failed');
            }
        }, 24 * 60 * 60 * 1000);
    },

    async cleanupOldHistory(clearAll = false, options = {}) {
        const expectedOwner = authService.currentUser;
        const userId = authService.getCurrentUserId();
        if (!userId) return { status: 'cancelled', deleted: 0, completedCollections: 0 };

        try {
            const cutoffDate = new Date(Date.now() - MAX_HISTORY_AGE);
            const ageFilter = clearAll ? [] : [where('timestamp', '<=', cutoffDate)];
            const result = await runOwnedDeletion({
                collections: [{
                    name: 'history',
                    queryPage: async batchSize => {
                        const q = query(
                            collection(db, 'history'),
                            where('userId', '==', userId),
                            ...ageFilter,
                            limit(batchSize)
                        );
                        const snapshot = await getDocs(q);
                        return { docs: snapshot.docs };
                    },
                    deleteBatch: async docs => {
                        const batch = writeBatch(db);
                        docs.forEach(historyDoc => batch.delete(historyDoc.ref));
                        await batch.commit();
                    },
                    verifyRemaining: async () => {
                        const q = query(
                            collection(db, 'history'),
                            where('userId', '==', userId),
                            ...ageFilter,
                            limit(1)
                        );
                        return (await getDocs(q)).size;
                    }
                }],
                shouldCancel: () => Boolean(options.signal?.aborted),
                onProgress: options.onProgress
            });

            await this.refreshAfterDestruction(expectedOwner);
            if (result.status === 'complete' && result.deleted > 0) {
                ToastService.info(`Cleaned up ${result.deleted} history items`);
            } else if (result.status === 'partial-failure') {
                ToastService.error(`History cleanup incomplete after ${result.deleted} items. Retry to resume.`);
            }
            return result;
        } catch (error) {
            console.error('Error cleaning up history:', error);
            ToastService.error('Failed to cleanup history');
            throw error;
        }
    },

    async logAction(action, taskText) {
        const expectedOwner = authService.currentUser;
        const userId = authService.getCurrentUserId();
        if (!userId) throw new Error("Authentication required");

        try {
            RateLimiter.checkLimit('logHistory', userId);

            const historyData = {
                action,
                taskText,
                userId,
                timestamp: new Date()
            };

            Validator.history(historyData);
            await addDoc(collection(db, 'history'), historyData);
            controller.invalidate(expectedOwner);
        } catch (error) {
            console.error('Error logging action:', error);
            ToastService.error('Failed to log action');
            throw error;
        }
    }
};

historyService.init();
export default historyService;
