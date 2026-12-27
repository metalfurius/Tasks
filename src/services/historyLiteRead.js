// The pinned Full SDK sorts/trims locally with UTF-16 document keys. Lite's
// read-only RunQuery API preserves authenticated server membership and order.
// No separate login, token handling, writes, persistence or new project.
import { getFirestore, collection, query, where, orderBy, limit, startAfter, getDocs, Timestamp }
    from 'https://www.gstatic.com/firebasejs/9.23.0/firebase-firestore-lite.js';

export function createHistoryLiteReader(app) {
    const db = getFirestore(app);
    return async ({owner,cutoff,after,limit:count}) => {
        if (typeof owner !== 'string' || !owner || !Number.isInteger(count) || count < 1 || count > 251) {
            throw Error('Invalid bounded history request');
        }
        const filters = [where('userId','==',owner),
            where('timestamp','>=',new Timestamp(cutoff.seconds,cutoff.nanoseconds)),
            orderBy('timestamp','desc')];
        if (after !== null) filters.push(startAfter(after));
        const snapshot=await getDocs(query(collection(db,'history'),...filters,limit(count)));
        return snapshot.docs.map(cursor => {
            const data=cursor.data();
            if (!(data.timestamp instanceof Timestamp)) throw Error('Invalid history timestamp');
            return {cursor,row:{id:cursor.id,userId:data.userId,action:data.action,
                taskText:data.taskText,timestamp:{seconds:data.timestamp.seconds,nanoseconds:data.timestamp.nanoseconds}}};
        });
    };
}
