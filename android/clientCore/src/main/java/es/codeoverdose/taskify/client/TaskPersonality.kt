package es.codeoverdose.taskify.client

/** Short Spanish adaptations of the existing web MessageProvider catalogue, not operational errors. */
enum class TaskFeedbackKind(val message: Int) {
    CREATED(R.string.personality_created),
    EDITED(R.string.personality_edited),
    COMPLETED(R.string.personality_completed),
    REOPENED(R.string.personality_reopened),
    DELETED(R.string.personality_deleted),
    REORDERED(R.string.personality_reordered),
}

/** One presentation receipt from the still-accepted lease and exact confirmed operation. */
data class TaskFeedback(val operationId: Long, val lease: Long, val kind: TaskFeedbackKind)

object TaskPersonality {
    fun workload(confirmedPendingCount: Int): Int {
        require(confirmedPendingCount >= 0)
        return when (confirmedPendingCount) {
            0 -> R.string.personality_empty
            in 1..3 -> R.string.personality_few
            in 4..7 -> R.string.personality_moderate
            else -> R.string.personality_many
        }
    }
}
