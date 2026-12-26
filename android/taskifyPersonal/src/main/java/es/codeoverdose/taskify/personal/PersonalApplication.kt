package es.codeoverdose.taskify.personal

import android.app.Application

/** Process application owns the live gateway and transport; no static Context or
 * Activity is retained, and Application startup creates no Firebase SDK objects. */
class PersonalApplication : Application() {
    private val localReminders by lazy { ReminderController(this) }
    internal fun reminders(): ReminderController = localReminders

    private var runtime: Pair<PersonalConfiguration, AndroidPersonalRuntime>? = null

    @Synchronized
    internal fun liveRuntime(verified: VerifiedPersonalConfiguration): AndroidPersonalRuntime {
        val config = verified.value
        runtime?.let {
            check(it.first == config) { "Personal process configuration mismatch" }
            return it.second
        }
        return AndroidPersonalRuntime(this, verified).also { runtime = config to it }
    }
}
