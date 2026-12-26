package es.codeoverdose.taskify.personal

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.AtomicFile
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.workDataOf
import es.codeoverdose.taskify.client.ClientIdentity
import es.codeoverdose.taskify.client.ClientReminderHooks
import es.codeoverdose.taskify.client.ClientReminderState
import es.codeoverdose.taskify.demo.TaskInstant
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.security.MessageDigest
import java.time.ZoneId
import java.util.concurrent.TimeUnit

internal const val REMINDER_CHANNEL = "task0s_local_checkin_v1"
internal const val REMINDER_WORK = "task0s_local_checkin"
internal const val REMINDER_NOTIFICATION = 7001
internal const val REMINDER_INPUT = "checkin_token"

internal class ReminderBinding private constructor(val owner: String, val digest: String) {
    override fun toString() = "ReminderBinding(redacted)"
    companion object {
        /** Only local asset/installed identity. Never obtain a runtime, open Auth, or use
         * an SDK. A cold Worker can verify this separate historical timing capability. */
        fun read(context: Context): ReminderBinding? = runCatching {
            val installed = InstalledIdentity.read(context)
            val config = if (BuildConfig.PERSONAL_LIVE) PersonalConfiguration.readAsset(context)
                else PersonalConfiguration.fixture(installed)
            config.verify(installed)
            val digest = MessageDigest.getInstance("SHA-256")
            for (field in listOf(config.mode.name, config.applicationId, config.projectId, config.projectNumber,
                config.firebaseApplicationId, config.webOAuthClientId, config.apiKey, config.owner.firebaseUid,
                config.owner.googleSubject, config.signingSha256)) {
                digest.update(field.toByteArray(Charsets.UTF_8)); digest.update(0.toByte())
            }
            ReminderBinding(config.owner.firebaseUid, digest.digest().joinToString("") {
                "%02x".format(java.util.Locale.ROOT, it.toInt() and 255)
            })
        }.getOrNull()
    }
}

internal class ReminderStorage(context: Context) {
    private val file = AtomicFile(File(context.noBackupFilesDir, "task0s-reminders-v1.bin"))
    fun read(): ReminderLedger {
        val bytes = try {
            file.openRead().use { stream ->
                val buffer = ByteArray(ReminderLedgerCodec.MAX_BYTES + 1)
                var size = 0
                while (size < buffer.size) {
                    val count = stream.read(buffer, size, buffer.size - size)
                    if (count < 0) break
                    require(count > 0); size += count
                }
                buffer.copyOf(size)
            }
        } catch (_: java.io.FileNotFoundException) { return ReminderLedger() }
        return ReminderLedgerCodec.decode(bytes)
    }
    fun write(ledger: ReminderLedger) {
        val bytes = ReminderLedgerCodec.encode(ledger)
        val stream = file.startWrite()
        try { stream.write(bytes); file.finishWrite(stream) }
        catch (failure: Exception) { file.failWrite(stream); throw failure }
        // AtomicFile.sync failure is implementation-dependent; verify durable replacement.
        check(read() == ledger)
    }
    fun erase() = file.delete()
}

/** One application-process serial gate for both mutations and delivery. No owner/task data
 * beyond an opaque configuration binding and historical time slot leaves memory. All
 * generation changes are durable before cancellation; cancellation is only a second fence. */
internal class ReminderController(
    private val context: Application,
    private val now: () -> ReminderClock = {
        ReminderClock(System.currentTimeMillis(), SystemClock.elapsedRealtime(),
            runCatching { Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT) }.getOrDefault(-1),
            ZoneId.systemDefault())
    },
    private val work: () -> WorkManager = { WorkManager.getInstance(context) },
) : ClientReminderHooks {
    private val lock = Any()
    private val storage = ReminderStorage(context)
    private val notifications = checkNotNull(context.getSystemService(NotificationManager::class.java))
    private var failed = false
    private var poisoned = false
    private var blocked = false
    private var ledger = runCatching { storage.read() }.getOrElse {
        failed = true; poisoned = true; ReminderLedger()
    }
    private var authority: ClientIdentity? = null
    private data class Projection(val identity: ClientIdentity, val at: ReminderClock, val dueDates: List<Long>)
    private var projection: Projection? = null
    private data class EnableRequest(val token: String, val projection: Projection)
    private var enabling: EnableRequest? = null
    private val mutableState = MutableStateFlow(ClientReminderState())
    val state = mutableState.asStateFlow()

    init { synchronized(lock) { refreshLocked() } }

    fun permissionGranted(): Boolean = Build.VERSION.SDK_INT < 33 ||
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    private fun systemAllowed(): Boolean = permissionGranted() && notifications.areNotificationsEnabled() &&
        notifications.getNotificationChannel(REMINDER_CHANNEL)?.importance?.let { it != NotificationManager.IMPORTANCE_NONE } == true

    private fun cancelLocked() {
        runCatching { work().cancelUniqueWork(REMINDER_WORK) }.onFailure { failed = true }
        runCatching { notifications.cancel(REMINDER_NOTIFICATION) }.onFailure { failed = true }
    }
    private fun commitLocked(value: ReminderLedger): Boolean {
        if (poisoned) return false
        return try {
            if (value != ledger) storage.write(value)
            ledger = value
            true
        } catch (_: Exception) {
            // No failure of local storage may enable a notification or block actual logout.
            // Remove any readable old capability; remove the channel as a last local fence
            // if durable replacement cannot be proven. Worker never creates a channel.
            failed = true; poisoned = true; ledger = ReminderLedger(ledger.quiet)
            runCatching { storage.erase() }
            cancelLocked()
            runCatching { notifications.deleteNotificationChannel(REMINDER_CHANNEL) }
            false
        }
    }
    private fun invalidateLocked(revoke: Boolean) {
        projection = null; enabling = null
        val next = if (revoke) ReminderLedger(ledger.quiet) else ledger.copy(plan = null)
        commitLocked(next)
        cancelLocked()
    }
    private fun publishLocked() {
        val current = projection
        val fresh = current != null && current.identity == authority && ReminderPolicy.coherent(current.at, now())
        mutableState.value = ClientReminderState(enabled = ledger.grant != null && !poisoned,
            canEnable = fresh && !poisoned, scheduled = ledger.plan != null && !poisoned,
            blocked = blocked, failed = failed, startMinute = ledger.quiet.start, endMinute = ledger.quiet.end)
    }
    private fun refreshLocked() {
        if (poisoned) {
            runCatching { storage.erase() }; cancelLocked()
            runCatching { notifications.deleteNotificationChannel(REMINDER_CHANNEL) }
            publishLocked(); return
        }
        val grant = ledger.grant
        if (grant != null) {
            val binding = ReminderBinding.read(context)
            if (binding?.digest != grant.binding || !systemAllowed()) {
                blocked = binding?.digest == grant.binding
                invalidateLocked(true)
            } else ledger.plan?.let { plan ->
                if (!ReminderPolicy.withinHorizon(plan, now())) {
                    commitLocked(ledger.copy(plan = null))
                    cancelLocked()
                }
            }
        }
        publishLocked()
    }
    fun refresh() = synchronized(lock) { refreshLocked() }

    override fun loginStarted() = synchronized(lock) {
        if (authority == null) invalidateLocked(false)
        publishLocked()
    }

    override fun accepted(identity: ClientIdentity) = synchronized(lock) {
        val previous = authority
        if (previous != null && identity.uid == previous.uid && identity.lease < previous.lease) return@synchronized
        val binding = ReminderBinding.read(context)
        if (binding?.owner != identity.uid) {
            authority = null
            invalidateLocked(true)
        } else if (identity != previous) {
            // A new accepted model claims a new lease; the grant is local, but its plan
            // must be replaced only by a new confirmed projection of that lease.
            invalidateLocked(ledger.grant?.binding?.let { it != binding.digest } ?: false)
            authority = identity
        }
        publishLocked()
    }
    override fun invalidate(identity: ClientIdentity) = synchronized(lock) {
        if (authority != identity) return@synchronized
        invalidateLocked(false); publishLocked()
    }
    override fun revoked(identity: ClientIdentity?) = synchronized(lock) {
        val active = authority
        // An old UI cannot revoke a newer same-owner lease. The synchronous process
        // gateway may revoke its freshly rotated lease before that model publishes it.
        if (identity != null && active != null &&
            (identity.uid != active.uid || identity.lease < active.lease)) return@synchronized
        authority = null
        invalidateLocked(true); publishLocked()
    }
    override fun confirmed(identity: ClientIdentity, dueDates: List<TaskInstant>) = synchronized(lock) {
        if (authority != identity) return@synchronized
        val binding = ReminderBinding.read(context)
        if (binding?.owner != identity.uid) { authority = null; invalidateLocked(true); publishLocked(); return@synchronized }
        val clock = now()
        if (!clock.valid() || dueDates.size > 200) { invalidateLocked(false); publishLocked(); return@synchronized }
        val due = dueDates.map(ReminderPolicy::dueMillis).distinct().sorted()
        val previous = projection
        // Preserve an in-flight permission request only for the exact same projection.
        if (previous == null || previous.identity != identity || previous.dueDates != due ||
            !ReminderPolicy.coherent(previous.at, clock)) {
            enabling = null
            projection = Projection(identity, clock, due)
        } else if (enabling == null) projection = Projection(identity, clock, due)
        if (ledger.grant != null) {
            if (ledger.grant?.binding != binding.digest || !systemAllowed()) {
                blocked = !systemAllowed(); invalidateLocked(true)
            } else {
                if (ledger.consumedThrough != 0L && ledger.consumedThrough !in due) {
                    runCatching { notifications.cancel(REMINDER_NOTIFICATION) }
                }
                replanLocked()
            }
        }
        publishLocked()
    }
    private fun replanLocked() {
        val current = projection ?: return
        val grant = ledger.grant ?: return
        if (current.identity != authority || !systemAllowed() || poisoned) return
        val time = now()
        val consumed = ledger.consumedThrough.takeIf { it >= time.wall - REMINDER_HORIZON } ?: 0L
        val candidate = ReminderPolicy.choose(grant, current.at, time, ledger.quiet, current.dueDates, consumed)
        val old = ledger.plan
        if (candidate != null && old != null && candidate.due == old.due &&
            old.generation == grant.generation && ReminderPolicy.withinHorizon(old, time)) return
        if (candidate == null && old == null) return
        if (!commitLocked(ledger.copy(plan = candidate, consumedThrough = consumed))) return
        cancelLocked()
        if (candidate != null) {
            val request = OneTimeWorkRequestBuilder<LocalReminderWorker>()
                .setInputData(workDataOf(REMINDER_INPUT to candidate.token))
                .setInitialDelay((candidate.due - time.wall).coerceAtLeast(0), TimeUnit.MILLISECONDS)
                .build()
            try {
                val completion = work().enqueueUniqueWork(REMINDER_WORK, ExistingWorkPolicy.REPLACE, request).result
                completion.addListener({
                    if (runCatching { completion.get() }.isFailure) synchronized(lock) {
                        if (ledger.plan?.token == candidate.token) {
                            failed = true; commitLocked(ledger.copy(plan = null)); cancelLocked(); publishLocked()
                        }
                    }
                }, java.util.concurrent.Executor { it.run() })
            }
            catch (_: Exception) {
                failed = true; commitLocked(ledger.copy(plan = null)); cancelLocked()
            }
        }
    }

    /** Called only by a deliberate UI enable action, before requesting Android permission. */
    fun beginEnable(): String? = synchronized(lock) {
        refreshLocked()
        val current = projection ?: return@synchronized null
        if (poisoned || ledger.grant != null || current.identity != authority ||
            !ReminderPolicy.coherent(current.at, now())) return@synchronized null
        EnableRequest(reminderToken(), current).also { enabling = it }.token
    }
    fun finishEnable(token: String, granted: Boolean) = synchronized(lock) {
        val request = enabling?.takeIf { it.token == token } ?: return@synchronized
        enabling = null
        if (request.projection !== projection || request.projection.identity != authority ||
            !ReminderPolicy.coherent(request.projection.at, now()) || poisoned) { publishLocked(); return@synchronized }
        if (!granted || !permissionGranted() || !notifications.areNotificationsEnabled()) {
            blocked = true; publishLocked(); return@synchronized
        }
        val binding = ReminderBinding.read(context)
        if (binding?.owner != authority?.uid || binding == null) { invalidateLocked(true); publishLocked(); return@synchronized }
        val channel = NotificationChannel(REMINDER_CHANNEL, context.getString(R.string.reminder_channel),
            NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = context.getString(R.string.reminder_channel_detail)
            setShowBadge(false)
        }
        try { notifications.createNotificationChannel(channel) } catch (_: Exception) {
            failed = true; publishLocked(); return@synchronized
        }
        if (!systemAllowed()) { blocked = true; publishLocked(); return@synchronized }
        blocked = false
        if (commitLocked(ledger.copy(grant = ReminderGrant(binding.digest), plan = null, consumedThrough = 0))) replanLocked()
        publishLocked()
    }
    fun disable() = synchronized(lock) {
        // Preserve a currently fresh exact projection in memory (not its old consent).
        val current = projection
        invalidateLocked(true)
        if (!poisoned) projection = current?.takeIf { it.identity == authority }
        blocked = false; publishLocked()
    }
    fun quietHours(start: Int, end: Int) = synchronized(lock) {
        val quiet = runCatching { ReminderQuiet(start, end) }.getOrNull() ?: return@synchronized
        if (quiet == ledger.quiet) return@synchronized
        enabling = null
        if (commitLocked(ledger.copy(quiet = quiet, plan = null))) {
            cancelLocked()
            replanLocked()
        }
        publishLocked()
    }

    /** A Worker owns only an opaque token. The serial section covers exact validation,
     * durable consume, and notification posting. No runtime/SDK or network is consulted. */
    fun deliver(token: String) = synchronized(lock) {
        refreshLocked()
        val plan = ledger.plan ?: return@synchronized
        val grant = ledger.grant ?: return@synchronized
        if (poisoned || token != plan.token || grant.generation != plan.generation) return@synchronized
        val time = now()
        if (!ReminderPolicy.eligible(plan, time, ledger.quiet) || !systemAllowed()) {
            commitLocked(ledger.copy(plan = null)); cancelLocked(); publishLocked(); return@synchronized
        }
        if (!commitLocked(ledger.copy(plan = null, consumedThrough = plan.due))) { publishLocked(); return@synchronized }
        // At-most-once: an interrupted attempt after the durable consume may miss the
        // alert, never replay it. No retry, no claim that a task remains pending.
        if (systemAllowed() && ReminderBinding.read(context)?.digest == grant.binding) {
            try {
                val open = PendingIntent.getActivity(context, 0, Intent(context, PersonalActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
                val public = Notification.Builder(context, REMINDER_CHANNEL)
                    .setSmallIcon(R.drawable.ic_task0s_reminder).setContentTitle(context.getString(R.string.reminder_title))
                    .setContentText(context.getString(R.string.reminder_generic_public)).build()
                val body = context.getString(R.string.reminder_body)
                val notification = Notification.Builder(context, REMINDER_CHANNEL)
                    .setSmallIcon(R.drawable.ic_task0s_reminder).setContentTitle(context.getString(R.string.reminder_title))
                    .setContentText(body).setStyle(Notification.BigTextStyle().bigText(body))
                    .setVisibility(Notification.VISIBILITY_SECRET).setPublicVersion(public)
                    .setContentIntent(open).setAutoCancel(true).setOnlyAlertOnce(true).build()
                // Runtime permission and channel were rechecked above; Android may also
                // refuse a concurrent user/system permission revocation.
                if (Build.VERSION.SDK_INT < 33 || context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)
                    notifications.notify(REMINDER_NOTIFICATION, notification)
            } catch (_: Exception) { failed = true }
        }
        publishLocked()
    }
}
