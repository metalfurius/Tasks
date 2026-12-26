package es.codeoverdose.taskify.client

import es.codeoverdose.taskify.demo.MAX_DEMO_TASKS
import es.codeoverdose.taskify.demo.TaskRecord

/** A confirmed owner query read the overflow sentinel, not an exact total. */
enum class CapacityKind(val limit: Int) { TASKS(MAX_DEMO_TASKS), HISTORY(MAX_HISTORY_ITEMS) }
class ConfirmedCapacityExceeded(val kind: CapacityKind, val atLeast: Int) :
    IllegalArgumentException("Confirmed ${kind.name.lowercase()} projection exceeds supported capacity") {
    init { require(atLeast > kind.limit) }
}

/** An exact full preflight server projection, before any create SDK Task starts. */
class CreateCapacityReached(confirmedTasks: List<TaskRecord>) :
    IllegalStateException("Creation refused before write: confirmed task capacity reached") {
    val confirmedTasks: List<TaskRecord> = confirmedTasks.toList()
    init { require(this.confirmedTasks.size == MAX_DEMO_TASKS) }
}
