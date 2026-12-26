package es.codeoverdose.taskify.emulator

import es.codeoverdose.taskify.demo.MAX_DEMO_TASKS
import es.codeoverdose.taskify.demo.TaskRecord

class OrderConflictException : IllegalStateException("Confirmed task ordering or membership changed")

/** Only fields relevant to ordering; concurrent edits to unrelated text/date/extension fields survive. */
data class OrderMember(val id: String, val owner: String, val completed: Boolean, val order: Double)
data class OrderSnapshot private constructor(val owner: String, val members: List<OrderMember>) {
    val pendingIds: List<String> get() = members.filterNot { it.completed }
        .sortedWith(compareBy<OrderMember> { it.order }.thenBy { it.id }).map { it.id }

    fun verify(records: List<TaskRecord>) {
        if (capture(records, owner) != this) throw OrderConflictException()
    }

    companion object {
        fun capture(records: List<TaskRecord>, owner: String): OrderSnapshot {
            require(owner.isNotBlank())
            require(records.size <= MAX_DEMO_TASKS)
            require(records.all { it.userId == owner })
            require(records.map { it.id }.distinct().size == records.size)
            return OrderSnapshot(owner, records.map { OrderMember(it.id, it.userId, it.completed, it.order) }.sortedBy { it.id })
        }
    }
}

/** A one-step movement over the whole pending list. Never silently reorder a filtered subset. */
class PendingOrderPlan private constructor(val expected: OrderSnapshot, val orderedIds: List<String>) {
    val updates: Map<String, Long> get() {
        val existing = expected.members.associateBy { it.id }
        return orderedIds.mapIndexedNotNull { index, id ->
            if (existing.getValue(id).order != index.toDouble()) id to index.toLong() else null
        }.toMap()
    }

    /** A successful transaction can be followed by a second client's change before read-back. */
    fun matchesApplied(records: List<TaskRecord>): Boolean {
        val actual = try { OrderSnapshot.capture(records, expected.owner) } catch (_: IllegalArgumentException) { return false }
        val byId = actual.members.associateBy { it.id }
        // New legitimate creates have order >= 1000, so they may append after this 200-item plan.
        // Anything else that changes the known membership/order is shown as a later server change.
        if (actual.pendingIds.take(orderedIds.size) != orderedIds) return false
        val expectedIds = expected.members.map { it.id }.toSet()
        // Only a compatible pending create may be an extra: completed or arbitrarily positioned
        // documents signal concurrent membership/order changes, even when sorted after our prefix.
        if (actual.members.any { it.id !in expectedIds && (it.completed || it.order < 1000.0) }) return false
        return expected.members.all { before ->
            val after = byId[before.id] ?: return@all false
            if (before.completed) after == before
            else after.owner == before.owner && !after.completed && after.order == orderedIds.indexOf(before.id).toDouble()
        }
    }

    companion object {
        fun move(expected: OrderSnapshot, visibleIds: List<String>, taskId: String, direction: Int, search: String): PendingOrderPlan {
            require(search.isBlank()) { "Clear search before reordering" }
            require(direction == -1 || direction == 1)
            val pending = expected.pendingIds
            require(visibleIds == pending) { "Full pending list required" }
            val index = pending.indexOf(taskId)
            require(index >= 0 && index + direction in pending.indices)
            val next = pending.toMutableList()
            val moved = next.removeAt(index)
            next.add(index + direction, moved)
            return PendingOrderPlan(expected, next.toList())
        }
    }
}
