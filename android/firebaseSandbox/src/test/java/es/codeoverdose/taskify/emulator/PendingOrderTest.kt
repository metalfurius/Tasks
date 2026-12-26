package es.codeoverdose.taskify.emulator

import es.codeoverdose.taskify.client.*

import es.codeoverdose.taskify.demo.MAX_DEMO_TASKS
import es.codeoverdose.taskify.demo.TaskInstant
import es.codeoverdose.taskify.demo.TaskRecord
import org.junit.Assert.*
import org.junit.Test

class PendingOrderTest {
    private fun task(id: String, order: Double, completed: Boolean = false, owner: String = "a") =
        TaskRecord(id, "Task " + id, completed, owner, order, TaskInstant(1, 123456789), null)
    private val tasks = listOf(task("c", 900.0), task("done", 35.0, true), task("b", -5.0), task("a", -5.0))
    private val snapshot = OrderSnapshot.capture(tasks, "a")

    @Test fun movesExactlyOneNeighborAndNormalizesFullPendingListWithoutCompleted() {
        assertEquals(listOf("a", "b", "c"), snapshot.pendingIds)
        val up = PendingOrderPlan.move(snapshot, snapshot.pendingIds, "b", -1, "")
        assertEquals(listOf("b", "a", "c"), up.orderedIds)
        assertEquals(mapOf("b" to 0L, "a" to 1L, "c" to 2L), up.updates)
        assertFalse(up.updates.containsKey("done"))
        val down = PendingOrderPlan.move(snapshot, snapshot.pendingIds, "a", 1, " ")
        assertEquals(up.orderedIds, down.orderedIds)
    }
    @Test fun rejectsFilteredPartialStaleDuplicateCompletedAndOutOfBoundsIntent() {
        for (visible in listOf(listOf("a","b"), listOf("a","a","c"), listOf("b","a","c"))) {
            assertThrows(IllegalArgumentException::class.java) { PendingOrderPlan.move(snapshot, visible, "a", 1, "") }
        }
        assertThrows(IllegalArgumentException::class.java) { PendingOrderPlan.move(snapshot, snapshot.pendingIds, "a", 1, "match") }
        assertThrows(IllegalArgumentException::class.java) { PendingOrderPlan.move(snapshot, snapshot.pendingIds, "done", 1, "") }
        assertThrows(IllegalArgumentException::class.java) { PendingOrderPlan.move(snapshot, snapshot.pendingIds, "a", -1, "") }
        assertThrows(IllegalArgumentException::class.java) { PendingOrderPlan.move(snapshot, snapshot.pendingIds, "c", 1, "") }
        assertThrows(IllegalArgumentException::class.java) { PendingOrderPlan.move(snapshot, snapshot.pendingIds, "a", 0, "") }
        assertThrows(IllegalArgumentException::class.java) { OrderSnapshot.capture(tasks + task("foreign", 0.0, owner = "b"), "a") }
        assertThrows(IllegalArgumentException::class.java) { OrderSnapshot.capture(tasks + tasks.first(), "a") }
    }
    @Test fun conflictChecksAllKnownMembersIncludingCompletedButIgnoreUnrelatedFields() {
        snapshot.verify(tasks.map { it.copy(text = "New " + it.id, dueDate = TaskInstant(2, 123456000)) })
        assertThrows(OrderConflictException::class.java) { snapshot.verify(tasks.drop(1)) }
        assertThrows(OrderConflictException::class.java) { snapshot.verify(tasks + task("new", 1000.0)) }
        assertThrows(OrderConflictException::class.java) { snapshot.verify(tasks.map { if (it.id == "done") it.copy(completed = false) else it }) }
        assertThrows(OrderConflictException::class.java) { snapshot.verify(tasks.map { if (it.id == "a") it.copy(order = -4.0) else it }) }
        assertThrows(OrderConflictException::class.java) { snapshot.verify(tasks.map { if (it.id == "b") it.copy(completed = true) else it }) }
        assertThrows(IllegalArgumentException::class.java) { snapshot.verify(tasks.map { if (it.id == "b") it.copy(userId = "b") else it }) }
    }
    @Test fun postReadVerifiesExactResultAndDoesNotMistakeLaterChangesForCurrentOrder() {
        val plan = PendingOrderPlan.move(snapshot, snapshot.pendingIds, "b", -1, "")
        val committed = tasks.map { if (it.completed) it else it.copy(order = plan.orderedIds.indexOf(it.id).toDouble()) }
        assertTrue(plan.matchesApplied(committed))
        assertTrue(plan.matchesApplied(committed + task("new", 1000.0)))
        assertFalse(plan.matchesApplied(committed + task("new", -1.0)))
        assertFalse(plan.matchesApplied(committed + task("z-tie", 2.0)))
        assertFalse(plan.matchesApplied(committed + task("new", 2.5)))
        assertFalse(plan.matchesApplied(committed + task("new", 4.0)))
        assertFalse(plan.matchesApplied(committed + task("new-done", 1000.0, completed = true)))
        assertFalse(plan.matchesApplied(committed.filterNot { it.id == "a" }))
        assertFalse(plan.matchesApplied(committed.map { if (it.id == "done") it.copy(completed = false) else it }))
        assertFalse(plan.matchesApplied(committed.map { if (it.id == "c") it.copy(order = 40.0) else it }))
    }
    @Test fun boundsTwoHundredAndWritesOnlyChangedNumericOrderFields() {
        val all = (0 until MAX_DEMO_TASKS).map { task("id-" + it, it.toDouble()) }
        val full = OrderSnapshot.capture(all, "a")
        val move = PendingOrderPlan.move(full, full.pendingIds, "id-100", 1, "")
        assertEquals(mapOf("id-101" to 100L, "id-100" to 101L), move.updates)
        assertThrows(IllegalArgumentException::class.java) { OrderSnapshot.capture(all + task("extra", 200.0), "a") }
    }
}
