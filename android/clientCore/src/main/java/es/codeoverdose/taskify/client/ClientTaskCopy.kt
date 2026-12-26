package es.codeoverdose.taskify.client

/** Every task-state string that names an environment is selected together. In
 * particular, a real delete must NEVER promise it is only a synthetic mutation. */
internal data class ClientTaskCopy(
    val loading: Int, val saving: Int, val confirmed: Int,
    val deleteTitle: Int, val deleteDetail: Int, val historyError: Int,
)

internal fun ClientProfile.taskCopy(): ClientTaskCopy = when (this) {
    ClientProfile.PERSONAL_CONFIGURED -> ClientTaskCopy(
        R.string.personal_tasks_loading, R.string.personal_tasks_saving, R.string.personal_tasks_confirmed,
        R.string.personal_delete_title, R.string.personal_delete_detail, R.string.personal_history_error,
    )
    ClientProfile.PERSONAL_FIXTURE -> ClientTaskCopy(
        R.string.fixture_tasks_loading, R.string.fixture_tasks_saving, R.string.fixture_tasks_confirmed,
        R.string.fixture_delete_title, R.string.fixture_delete_detail, R.string.fixture_history_error,
    )
    // Unconfigured profiles have no task controls and cannot reach these states.
    else -> ClientTaskCopy(R.string.loading, R.string.saving, R.string.confirmed,
        R.string.delete_title, R.string.delete_detail, R.string.history_error)
}
