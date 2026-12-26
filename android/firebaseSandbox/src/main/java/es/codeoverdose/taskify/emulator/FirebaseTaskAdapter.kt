package es.codeoverdose.taskify.emulator

import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.MetadataChanges
import com.google.firebase.firestore.Source
import es.codeoverdose.taskify.demo.MAX_DEMO_TASKS
import es.codeoverdose.taskify.demo.TaskInstant
import es.codeoverdose.taskify.demo.TaskOperations
import es.codeoverdose.taskify.demo.TaskRecord
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle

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
    fun parseDue(input: String, zone: ZoneId = ZoneId.systemDefault(), now: LocalDateTime = LocalDateTime.now(zone)): TaskInstant? {
        if (input.isBlank()) return null
        val date = LocalDateTime.parse(input.trim(), DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm").withResolverStyle(ResolverStyle.STRICT))
        require(!date.toLocalDate().isBefore(now.toLocalDate()) && !date.isAfter(now.plusYears(1)))
        // Do not silently reinterpret a nonexistent/ambiguous wall-clock time.
        val offsets = zone.rules.getValidOffsets(date)
        require(offsets.size == 1)
        val instant = date.toInstant(offsets.single())
        return TaskInstant(instant.epochSecond, instant.nano)
    }
}

class FirebaseTaskAdapter(private val auth: FirebaseAuth, private val db: FirebaseFirestore, private val gate: SessionGate, private val writes: WriteFence) {
    fun hasRecovery(ticket: SessionTicket): Boolean = writes.hasRecovery(ticket.uid)
    fun recover(ticket: SessionTicket): Boolean {
        checkSession(ticket)
        return writes.recover(ticket.uid)
    }
    private suspend fun <T> commit(ticket: SessionTicket, operation: () -> com.google.android.gms.tasks.Task<T>): T {
        checkSession(ticket)
        val task = writes.start(ticket.uid, operation)
        val result = task.confirmed()
        // Retain even a successful write until a subsequent server read reconciles the UI.
        checkSession(ticket)
        return result
    }
    private fun checkSession(ticket: SessionTicket) {
        check(gate.accepts(ticket, auth.currentUser?.uid)) { "Session changed" }
    }
    private fun query(ticket: SessionTicket) = db.collection("tasks").whereEqualTo("userId", ticket.uid).limit((MAX_DEMO_TASKS + 1).toLong())
    private fun project(documents: List<DocumentSnapshot>, ticket: SessionTicket): List<TaskRecord> {
        require(documents.size <= MAX_DEMO_TASKS) { "Test dataset exceeds supported limit" }
        return TaskOperations.owned(documents.map { FirebaseTaskProjection.read(it, ticket.uid) }, ticket.uid)
    }
    suspend fun list(ticket: SessionTicket): List<TaskRecord> {
        checkSession(ticket)
        writes.ensureSettled(ticket.uid)
        val result = query(ticket).get(Source.SERVER).confirmed()
        checkSession(ticket)
        check(!result.metadata.isFromCache && !result.metadata.hasPendingWrites()) { "Unconfirmed task snapshot" }
        return project(result.documents, ticket)
    }
    fun watch(ticket: SessionTicket, changed: (List<TaskRecord>?, Exception?, Boolean) -> Unit): ListenerRegistration {
        checkSession(ticket)
        return query(ticket).addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
            if (!gate.accepts(ticket, auth.currentUser?.uid)) return@addSnapshotListener
            if (error != null) changed(null, error, false)
            else if (snapshot != null) {
                if (snapshot.metadata.isFromCache || snapshot.metadata.hasPendingWrites()) changed(null, null, true)
                else try { changed(project(snapshot.documents, ticket), null, false) }
                catch (invalid: Exception) { changed(null, invalid, false) }
            }
        }
    }
    private fun historyQuery(ticket: SessionTicket, cutoff: TaskInstant) = db.collection("history")
        .whereEqualTo("userId", ticket.uid)
        .whereGreaterThanOrEqualTo("timestamp", FirebaseTaskProjection.timestamp(cutoff))
        .orderBy("timestamp", com.google.firebase.firestore.Query.Direction.DESCENDING)
        .limit((MAX_HISTORY_ITEMS + 1).toLong())

    private fun projectHistory(documents: List<DocumentSnapshot>, ticket: SessionTicket, cutoff: TaskInstant): List<HistoryRecord> {
        require(documents.size <= MAX_HISTORY_ITEMS) { "Test history exceeds supported limit" }
        val records = documents.map { doc ->
            require(doc.exists() && doc.getString("userId") == ticket.uid)
            val timestamp = doc.getTimestamp("timestamp") ?: error("Missing confirmed history timestamp")
            HistoryRecord(doc.id, ticket.uid, doc.getString("action") ?: error("Missing history action"),
                doc.getString("taskText") ?: error("Missing history text"), TaskInstant(timestamp.seconds, timestamp.nanoseconds))
        }
        return TaskifyViews.history(records, ticket.uid, cutoff, "")
    }
    suspend fun listHistory(ticket: SessionTicket, cutoff: TaskInstant): List<HistoryRecord> {
        checkSession(ticket)
        writes.ensureSettled(ticket.uid)
        val result = historyQuery(ticket, cutoff).get(Source.SERVER).confirmed()
        checkSession(ticket)
        check(!result.metadata.isFromCache && !result.metadata.hasPendingWrites()) { "Unconfirmed history snapshot" }
        return projectHistory(result.documents, ticket, cutoff)
    }
    fun watchHistory(ticket: SessionTicket, cutoff: TaskInstant, changed: (List<HistoryRecord>?, Exception?, Boolean) -> Unit): ListenerRegistration {
        checkSession(ticket)
        return historyQuery(ticket, cutoff).addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, error ->
            if (!gate.accepts(ticket, auth.currentUser?.uid)) return@addSnapshotListener
            if (error != null) changed(null, error, false)
            else if (snapshot != null) {
                if (snapshot.metadata.isFromCache || snapshot.metadata.hasPendingWrites()) changed(null, null, true)
                else try { changed(projectHistory(snapshot.documents, ticket, cutoff), null, false) }
                catch (invalid: Exception) { changed(null, invalid, false) }
            }
        }
    }

    private fun history(ticket: SessionTicket, action: String, text: String): Map<String, Any> = mapOf(
        "userId" to ticket.uid, "action" to action, "taskText" to text, "timestamp" to Timestamp.now(),
    )
    suspend fun create(ticket: SessionTicket, text: String, due: TaskInstant?): String {
        require(text.trim().length in 3..500)
        val before = list(ticket)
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
    suspend fun edit(ticket: SessionTicket, id: String, text: String, due: TaskInstant?, changeDue: Boolean = true) {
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
            transaction.update(ref, updates)
            transaction.set(entry, history(ticket, "Task edited", text.trim()))
            null
        } }
        checkSession(ticket)
    }
    suspend fun setCompleted(ticket: SessionTicket, id: String, completed: Boolean) {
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
            if (current.completed != completed) {
                transaction.update(ref, mapOf("completed" to completed, "order" to order))
                transaction.set(entry, history(ticket, if (completed) "Task completed" else "Task marked incomplete", current.text))
            }
            null
        } }
        checkSession(ticket)
    }
    suspend fun reorder(ticket: SessionTicket, plan: PendingOrderPlan) = prepareReorder(ticket, plan).invoke()

    /** The one-shot prepared operation lets instrumentation exercise the actual post-preflight race. */
    internal suspend fun prepareReorder(ticket: SessionTicket, plan: PendingOrderPlan): suspend () -> Unit {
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
    suspend fun delete(ticket: SessionTicket, id: String) {
        require(id.isNotBlank() && !id.contains('/'))
        checkSession(ticket)
        val ref = db.collection("tasks").document(id)
        val entry = db.collection("history").document()
        commit(ticket) { db.runTransaction { transaction ->
            checkSession(ticket)
            val current = FirebaseTaskProjection.read(transaction.get(ref), ticket.uid)
            transaction.delete(ref)
            transaction.set(entry, history(ticket, "Task deleted", current.text))
            null
        } }
        checkSession(ticket)
    }
}
