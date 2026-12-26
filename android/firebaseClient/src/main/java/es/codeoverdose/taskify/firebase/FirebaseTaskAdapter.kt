package es.codeoverdose.taskify.firebase

import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.MetadataChanges
import com.google.firebase.firestore.Source
import es.codeoverdose.taskify.demo.MAX_DEMO_TASKS
import es.codeoverdose.taskify.demo.TaskInstant
import es.codeoverdose.taskify.demo.TaskOperations
import es.codeoverdose.taskify.demo.TaskRecord
import es.codeoverdose.taskify.client.*

object FirebaseTaskProjection {
    fun read(doc: DocumentSnapshot, owner: String): TaskRecord {
        require(doc.exists() && doc.getString("userId") == owner)
        val timestamp = doc.getTimestamp("timestamp") ?: error("Unconfirmed or missing timestamp")
        val due = doc.getTimestamp("dueDate")
        require(doc.contains("dueDate") && (doc.get("dueDate") == null || due != null))
        val order = doc.get("order") as? Number ?: error("Missing numeric order")
        return TaskRecord(
            doc.id, doc.getString("text") ?: error("Missing text"),
            doc.get("completed") as? Boolean ?: error("Missing completion"), owner, order.toDouble(),
            TaskInstant(timestamp.seconds, timestamp.nanoseconds),
            due?.let { TaskInstant(it.seconds, it.nanoseconds) },
            doc.getString("priority") ?: "none",
        )
    }
    fun timestamp(instant: TaskInstant): Timestamp = Timestamp(instant.seconds, instant.nanoseconds)

}

class FirebaseTaskAdapter(private val auth: FirebaseAuth, private val db: FirebaseFirestore, private val gate: SessionGate, private val writes: WriteFence, private val acceptedIdentity: () -> ClientIdentity?) : ClientTaskRepository {
    private var lastRead: Pair<SessionTicket, WriteFence.ReadToken>? = null
    override fun hasRecovery(ticket: SessionTicket): Boolean {
        checkSession(ticket)
        return writes.hasRecovery(ticket.uid)
    }
    override fun recover(ticket: SessionTicket): Boolean {
        checkSession(ticket)
        val read = checkNotNull(lastRead) { "Recovery requires a confirmed server read" }
        check(read.first == ticket) { "Recovery read belongs to a different session" }
        lastRead = null
        return writes.recover(read.second)
    }
    private suspend fun <T> commit(ticket: SessionTicket, operation: () -> com.google.android.gms.tasks.Task<T>): T {
        checkSession(ticket)
        val task = writes.start(ticket.uid) { checkSession(ticket); operation() }
        val result = task.confirmed()
        // Retain even a successful write until a subsequent server read reconciles the UI.
        checkSession(ticket)
        return result
    }
    private fun acceptsSession(ticket: SessionTicket): Boolean {
        val accepted = acceptedIdentity()
        return accepted != null && accepted.uid == auth.currentUser?.uid && gate.accepts(ticket, accepted)
    }
    private fun checkSession(ticket: SessionTicket) {
        check(acceptsSession(ticket)) { "Session changed or SDK identity was not accepted" }
    }
    private fun query(ticket: SessionTicket) = db.collection("tasks").whereEqualTo("userId", ticket.uid).limit((MAX_DEMO_TASKS + 1).toLong())
    private fun project(documents: List<DocumentSnapshot>, ticket: SessionTicket): List<TaskRecord> {
        if (documents.size > MAX_DEMO_TASKS) throw ConfirmedCapacityExceeded(CapacityKind.TASKS, documents.size)
        return TaskOperations.owned(documents.map { FirebaseTaskProjection.read(it, ticket.uid) }, ticket.uid)
    }
    override suspend fun list(ticket: SessionTicket): List<TaskRecord> {
        checkSession(ticket)
        lastRead = null
        val receipt = writes.beginRead(ticket.uid)
        val result = query(ticket).get(Source.SERVER).confirmed()
        checkSession(ticket)
        check(!result.metadata.isFromCache && !result.metadata.hasPendingWrites()) { "Unconfirmed task snapshot" }
        // Confirm the read token before even reporting a bounded overflow.
        writes.verifyRead(receipt)
        val rows = project(result.documents, ticket)
        writes.verifyRead(receipt)
        lastRead = ticket to receipt
        return rows
    }
    override fun watch(ticket: SessionTicket, changed: (List<TaskRecord>?, Exception?, Boolean) -> Unit): ClientSubscription {
        checkSession(ticket)
        val registration = query(ticket).addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
            if (!acceptsSession(ticket)) return@addSnapshotListener
            if (error != null) changed(null, error, false)
            else if (snapshot != null) {
                if (snapshot.metadata.isFromCache || snapshot.metadata.hasPendingWrites()) changed(null, null, true)
                else try { changed(project(snapshot.documents, ticket), null, false) }
                catch (invalid: Exception) { changed(null, invalid, false) }
            }
        }
        return ClientSubscription { registration.remove() }
    }
    private fun historyQuery(ticket: SessionTicket, cutoff: TaskInstant) = db.collection("history")
        .whereEqualTo("userId", ticket.uid)
        .whereGreaterThanOrEqualTo("timestamp", FirebaseTaskProjection.timestamp(cutoff))
        .orderBy("timestamp", com.google.firebase.firestore.Query.Direction.DESCENDING)
        .limit((MAX_HISTORY_ITEMS + 1).toLong())

    private fun projectHistory(documents: List<DocumentSnapshot>, ticket: SessionTicket, cutoff: TaskInstant): List<HistoryRecord> {
        if (documents.size > MAX_HISTORY_ITEMS) throw ConfirmedCapacityExceeded(CapacityKind.HISTORY, documents.size)
        val records = documents.map { doc ->
            require(doc.exists() && doc.getString("userId") == ticket.uid)
            val timestamp = doc.getTimestamp("timestamp") ?: error("Missing confirmed history timestamp")
            HistoryRecord(doc.id, ticket.uid, doc.getString("action") ?: error("Missing history action"),
                doc.getString("taskText") ?: error("Missing history text"), TaskInstant(timestamp.seconds, timestamp.nanoseconds))
        }
        return TaskifyViews.history(records, ticket.uid, cutoff, "")
    }
    override suspend fun listHistory(ticket: SessionTicket, cutoff: TaskInstant): List<HistoryRecord> {
        checkSession(ticket)
        val receipt = writes.beginRead(ticket.uid)
        val result = historyQuery(ticket, cutoff).get(Source.SERVER).confirmed()
        checkSession(ticket)
        check(!result.metadata.isFromCache && !result.metadata.hasPendingWrites()) { "Unconfirmed history snapshot" }
        writes.verifyRead(receipt)
        val rows = projectHistory(result.documents, ticket, cutoff)
        writes.verifyRead(receipt)
        return rows
    }
    override fun watchHistory(ticket: SessionTicket, cutoff: TaskInstant, changed: (List<HistoryRecord>?, Exception?, Boolean) -> Unit): ClientSubscription {
        checkSession(ticket)
        val registration = historyQuery(ticket, cutoff).addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
            if (!acceptsSession(ticket)) return@addSnapshotListener
            if (error != null) changed(null, error, false)
            else if (snapshot != null) {
                if (snapshot.metadata.isFromCache || snapshot.metadata.hasPendingWrites()) changed(null, null, true)
                else try { changed(projectHistory(snapshot.documents, ticket, cutoff), null, false) }
                catch (invalid: Exception) { changed(null, invalid, false) }
            }
        }
        return ClientSubscription { registration.remove() }
    }

    /** The token never leaves this process, and only this adapter can use it.
     * A real SDK DocumentSnapshot cursor preserves the backend's document-key
     * tie-break for equal timestamps without changing the query/index shape. */
    private class SegmentCursor(
        val adapter: FirebaseTaskAdapter,
        val ticket: SessionTicket,
        val window: HistoryWindow,
        val snapshot: DocumentSnapshot,
    ) : HistoryCursor

    private fun segmentQuery(ticket: SessionTicket, window: HistoryWindow, after: HistoryCursor?, limit: Int): com.google.firebase.firestore.Query {
        checkSession(ticket)
        require(limit in HISTORY_PAGE_SIZE..HISTORY_SEGMENT_MAX && limit % HISTORY_PAGE_SIZE == 0)
        var query = db.collection("history")
            .whereEqualTo("userId", ticket.uid)
            .whereGreaterThanOrEqualTo("timestamp", FirebaseTaskProjection.timestamp(window.cutoff))
            .orderBy("timestamp", com.google.firebase.firestore.Query.Direction.DESCENDING)
        if (after != null) {
            val cursor = after as? SegmentCursor ?: throw IllegalArgumentException("Unknown history cursor")
            require(cursor.adapter === this && cursor.ticket == ticket && cursor.window == window) { "History cursor belongs to a different session or window" }
            query = query.startAfter(cursor.snapshot)
        }
        return query.limit((limit + 1).toLong())
    }

    private fun projectSegment(documents: List<DocumentSnapshot>, ticket: SessionTicket, window: HistoryWindow, limit: Int): HistorySegment {
        require(documents.size <= limit + 1)
        // Validate the sentinel too; do not silently discard malformed or foreign
        // records, and do not reorder or post-filter the SDK's raw ordered result.
        val ids = HashSet<String>()
        val lowerBound = FirebaseTaskProjection.timestamp(window.cutoff)
        var previous: Timestamp? = null
        val records = documents.map { doc ->
            require(doc.exists() && doc.getString("userId") == ticket.uid && ids.add(doc.id))
            val timestamp = doc.getTimestamp("timestamp") ?: error("Missing confirmed history timestamp")
            require(timestamp >= lowerBound && (previous?.let { timestamp <= it } ?: true))
            previous = timestamp
            HistoryRecord(doc.id, ticket.uid, doc.getString("action") ?: error("Missing history action"),
                doc.getString("taskText") ?: error("Missing history text"), TaskInstant(timestamp.seconds, timestamp.nanoseconds))
        }
        val more = records.size > limit
        val displayed = records.take(limit)
        // Anchor the last displayed raw row, never the invisible n+1 sentinel.
        val next = if (more) SegmentCursor(this, ticket, window, documents[limit - 1]) else null
        return HistorySegment(displayed, more, next)
    }

    override suspend fun readHistorySegment(ticket: SessionTicket, window: HistoryWindow, after: HistoryCursor?, limit: Int): HistorySegment {
        val query = segmentQuery(ticket, window, after, limit)
        val receipt = writes.beginRead(ticket.uid)
        val result = query.get(Source.SERVER).confirmed()
        checkSession(ticket)
        check(!result.metadata.isFromCache && !result.metadata.hasPendingWrites()) { "Unconfirmed history snapshot" }
        writes.verifyRead(receipt)
        val segment = projectSegment(result.documents, ticket, window, limit)
        writes.verifyRead(receipt)
        checkSession(ticket)
        return segment
    }

    override fun watchHistorySegment(ticket: SessionTicket, window: HistoryWindow, after: HistoryCursor?, limit: Int,
        changed: (HistorySegment?, Exception?, Boolean) -> Unit): ClientSubscription {
        val registration = segmentQuery(ticket, window, after, limit).addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
            if (!acceptsSession(ticket)) return@addSnapshotListener
            if (error != null) changed(null, error, false)
            else if (snapshot != null) {
                if (snapshot.metadata.isFromCache || snapshot.metadata.hasPendingWrites()) changed(null, null, true)
                else try {
                    val segment = projectSegment(snapshot.documents, ticket, window, limit)
                    if (acceptsSession(ticket)) changed(segment, null, false)
                } catch (invalid: Exception) {
                    if (acceptsSession(ticket)) changed(null, invalid, false)
                }
            }
        }
        return ClientSubscription { registration.remove() }
    }

    private fun history(ticket: SessionTicket, action: String, text: String): Map<String, Any> = mapOf(
        "userId" to ticket.uid, "action" to action, "taskText" to text, "timestamp" to Timestamp.now(),
    )
    override suspend fun create(ticket: SessionTicket, text: String, due: TaskInstant?): String {
        require(text.trim().length in 3..500)
        val before = list(ticket)
        checkSession(ticket)
        if (before.size == MAX_DEMO_TASKS) throw CreateCapacityReached(before)
        val ref = db.collection("tasks").document()
        val entry = db.collection("history").document()
        val next = TaskOperations.add(before, ticket.uid, ref.id, text, TaskInstant.now()).single { it.id == ref.id }
        checkSession(ticket)
        commit(ticket) {
            // A new random document is not readable under owner-only rules before it exists.
            // Like the web addDoc path, do not require a read of that nonexistent document.
            // Keep the task and its compatible history entry atomic, with IDs allocated only once.
            db.batch().apply {
                set(ref, mapOf(
                    "text" to next.text, "completed" to false, "userId" to ticket.uid, "order" to next.order,
                    "timestamp" to FieldValue.serverTimestamp(), "dueDate" to due?.let(FirebaseTaskProjection::timestamp), "priority" to "none",
                ))
                set(entry, history(ticket, "Task created", next.text))
            }.commit()
        }
        checkSession(ticket)
        return ref.id
    }
    override suspend fun edit(ticket: SessionTicket, id: String, text: String, due: TaskInstant?, changeDue: Boolean) {
        require(text.trim().length in 3..500)
        require(id.isNotBlank() && !id.contains('/'))
        checkSession(ticket)
        val ref = db.collection("tasks").document(id)
        val entry = db.collection("history").document()
        commit(ticket) { db.runTransaction { transaction ->
            checkSession(ticket)
            FirebaseTaskProjection.read(transaction.get(ref), ticket.uid)
            // Field-scoped updates preserve server extensions, created timestamp and identity.
            val updates = mutableMapOf<String, Any?>("text" to text.trim())
            if (changeDue) updates["dueDate"] = due?.let(FirebaseTaskProjection::timestamp)
            checkSession(ticket)
            transaction.update(ref, updates)
            transaction.set(entry, history(ticket, "Task edited", text.trim()))
            null
        } }
        checkSession(ticket)
    }
    override suspend fun setCompleted(ticket: SessionTicket, id: String, completed: Boolean) {
        require(id.isNotBlank() && !id.contains('/'))
        val before = list(ticket)
        val existing = before.single { it.id == id }
        if (existing.completed == completed) return
        val order = TaskOperations.setCompleted(before, ticket.uid, id, completed).single { it.id == id }.order
        checkSession(ticket)
        val ref = db.collection("tasks").document(id)
        val entry = db.collection("history").document()
        commit(ticket) { db.runTransaction { transaction ->
            checkSession(ticket)
            val current = FirebaseTaskProjection.read(transaction.get(ref), ticket.uid)
            checkSession(ticket)
            if (current.completed != completed) {
                transaction.update(ref, mapOf("completed" to completed, "order" to order))
                transaction.set(entry, history(ticket, if (completed) "Task completed" else "Task marked incomplete", current.text))
            }
            null
        } }
        checkSession(ticket)
    }
    override suspend fun reorder(ticket: SessionTicket, plan: PendingOrderPlan) = prepareReorder(ticket, plan).invoke()

    /** The one-shot prepared operation lets instrumentation exercise the actual post-preflight race. */
    suspend fun prepareReorder(ticket: SessionTicket, plan: PendingOrderPlan): suspend () -> Unit {
        checkSession(ticket)
        require(plan.expected.owner == ticket.uid)
        require(plan.orderedIds.size == plan.expected.pendingIds.size &&
            plan.orderedIds.toSet() == plan.expected.pendingIds.toSet() &&
            plan.orderedIds != plan.expected.pendingIds)
        // The Android SDK's Transaction.get takes document refs, not a collection query.
        // Check the complete owner query immediately before beginning the transaction.
        plan.expected.verify(list(ticket))
        val members = plan.expected.members
        val refs = members.associate { it.id to db.collection("tasks").document(it.id) }
        val updates = plan.updates
        check(updates.isNotEmpty() && updates.size <= MAX_DEMO_TASKS)
        val used = java.util.concurrent.atomic.AtomicBoolean(false)
        return {
            check(used.compareAndSet(false, true)) { "Prepared movement already attempted" }
            checkSession(ticket)
            commit(ticket) { db.runTransaction { transaction ->
                checkSession(ticket)
                // All known docs, including completed tasks, are read BEFORE any write. A concurrently
                // reopened/deleted/reordered known doc invalidates the intent, including on SDK retry.
                val current = members.map { member ->
                    FirebaseTaskProjection.read(transaction.get(refs.getValue(member.id)), ticket.uid)
                }
                plan.expected.verify(current)
                checkSession(ticket)
                // Existing arbitrary fields, completed tasks, history and timestamps are untouched.
                updates.forEach { (id, order) -> transaction.update(refs.getValue(id), "order", order) }
                null
            } }
            checkSession(ticket)
        }
    }
    override suspend fun delete(ticket: SessionTicket, id: String) {
        require(id.isNotBlank() && !id.contains('/'))
        checkSession(ticket)
        val ref = db.collection("tasks").document(id)
        val entry = db.collection("history").document()
        commit(ticket) { db.runTransaction { transaction ->
            checkSession(ticket)
            val current = FirebaseTaskProjection.read(transaction.get(ref), ticket.uid)
            checkSession(ticket)
            transaction.delete(ref)
            transaction.set(entry, history(ticket, "Task deleted", current.text))
            null
        } }
        checkSession(ticket)
    }
}
