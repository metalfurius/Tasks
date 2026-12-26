package es.codeoverdose.taskify.personal

import android.content.Context
import androidx.work.Worker
import androidx.work.WorkerParameters

/** No background authentication, task read, network or retry. */
class LocalReminderWorker internal constructor(context: Context, parameters: WorkerParameters,
    private val deliver: (String) -> Unit) : Worker(context, parameters) {
    constructor(context: Context, parameters: WorkerParameters) : this(context, parameters, { token ->
        (context.applicationContext as? PersonalApplication)?.reminders()?.deliver(token)
    })
    override fun doWork(): Result {
        val token = inputData.getString(REMINDER_INPUT) ?: return Result.success()
        if (inputData.keyValueMap.keys != setOf(REMINDER_INPUT)) return Result.success()
        runCatching { deliver(token) }
        return Result.success()
    }
}
