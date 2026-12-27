package es.codeoverdose.taskify.personal

import es.codeoverdose.taskify.platform.taskResourceContext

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
import androidx.work.WorkInfo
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
internal const val REMINDER_TAG = "checkin-slot-"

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
    private val base = File(context.noBackupFilesDir, "task0s-reminders-v1.bin")
    private val file = AtomicFile(base)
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
        } catch (missing: java.io.FileNotFoundException) {
            // FileNotFoundException may also mean inaccessible existing data. Only a
            // directory listing proving no base or AtomicFile sidecar means empty.
            val entries = base.parentFile?.list() ?: throw missing
            if (entries.any { it == base.name || it == base.name + ".new" || it == base.name + ".bak" }) throw missing
            return ReminderLedger()
        }
        return ReminderLedgerCodec.decode(bytes)
    }
    fun write(ledger: ReminderLedger) {
        val bytes = ReminderLedgerCodec.encode(ledger)
        val stream = file.startWrite()
        try { stream.write(bytes); stream.fd.sync(); file.finishWrite(stream) }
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
    private var cleanupFailed = false
    private var checkedToken: String? = null
    private var checkingToken: String? = null
    private var recheckToken: String? = null
    private val directExecutor = java.util.concurrent.Executor { it.run() }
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

    init { synchronized(lock) { refreshLocked(reconcile = false) } }

    fun permissionGranted(): Boolean = Build.VERSION.SDK_INT < 33 ||
        context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    private fun systemAllowed(): Boolean = permissionGranted() && notifications.areNotificationsEnabled() &&
        notifications.getNotificationChannel(REMINDER_CHANNEL)?.importance?.let { it != NotificationManager.IMPORTANCE_NONE } == true

    private fun cancelQueuedLocked(): Boolean = runCatching { work().cancelUniqueWork(REMINDER_WORK) }.isSuccess
    private fun cancelPostedLocked(): Boolean = runCatching { notifications.cancel(REMINDER_NOTIFICATION) }.isSuccess
    private fun cancelLocked() {
        val workCancelled = cancelQueuedLocked()
        val notificationCancelled = cancelPostedLocked()
        cleanupFailed = !workCancelled || !notificationCancelled
    }
    private fun commitLocked(value: ReminderLedger): Boolean {
        if (poisoned) return false
        return try {
            if (value != ledger) storage.write(value)
            if (value.plan?.token != ledger.plan?.token) { checkedToken = null; checkingToken = null; recheckToken = null }
            ledger = value
            true
        } catch (_: Exception) {
            // No failure of local storage may enable a notification or block actual logout.
            // Remove any readable old capability; remove the channel as a last local fence
            // if durable replacement cannot be proven. Worker never creates a channel.
            failed = true; poisoned = true; checkedToken = null; checkingToken = null; recheckToken = null; ledger = ReminderLedger(ledger.quiet)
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
    private fun revokeSystemLocked() {
        val current = projection
        invalidateLocked(true)
        // OS permission/channel loss revokes the local grant, not an otherwise
        // exact still-fresh server projection. Re-enable remains explicit.
        if (!poisoned) projection = current?.takeIf { it.identity == authority && ReminderPolicy.coherent(it.at, now()) }
        blocked = true
    }
    private fun publishLocked() {
        val current = projection
        val fresh = current != null && current.identity == authority && ReminderPolicy.coherent(current.at, now())
        mutableState.value = ClientReminderState(enabled = ledger.grant != null && !poisoned,
            canEnable = fresh && !poisoned, scheduled = ledger.plan?.token?.let { it == checkedToken } == true && !poisoned,
            preparing = ledger.plan != null && checkedToken != ledger.plan?.token && !failed && !poisoned,
            blocked = blocked, failed = failed || cleanupFailed, startMinute = ledger.quiet.start, endMinute = ledger.quiet.end)
    }
    private fun refreshLocked(reconcile: Boolean = true) {
        if (poisoned) {
            runCatching { storage.erase() }; cancelLocked()
            runCatching { notifications.deleteNotificationChannel(REMINDER_CHANNEL) }
            publishLocked(); return
        }
        val grant = ledger.grant
        if (grant == null && blocked && permissionGranted() && notifications.areNotificationsEnabled() &&
            notifications.getNotificationChannel(REMINDER_CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE) blocked = false
        if (grant != null) {
            val binding = ReminderBinding.read(context)
            if (binding?.digest != grant.binding) {
                blocked = false; invalidateLocked(true)
            } else if (!systemAllowed()) revokeSystemLocked()
            else {
                val time = now()
                ledger.plan?.let { plan ->
                    if (!ReminderPolicy.withinHorizon(plan, time)) {
                        commitLocked(ledger.copy(plan = null))
                        cancelLocked()
                    }
                }
                if (time.valid() && ledger.consumedThrough != 0L && time.wall > ledger.consumedThrough + REMINDER_HORIZON)
                    commitLocked(ledger.copy(consumedThrough = 0))
                if (reconcile) {
                    val current = projection
                    if (current != null && current.at.zone != time.zone &&
                        ReminderPolicy.coherent(current.at, time)) {
                        enabling = null
                        projection = current.copy(at = current.at.copy(zone = time.zone))
                        replanLocked()
                    } else ledger.plan?.let(::ensureScheduledLocked)
                }
            }
        }
        publishLocked()
    }
    fun refresh() = synchronized(lock) {
        refreshLocked()
        // Locale settings can change while this process/notification channel
        // exists. Rename only an existing opted-in channel; never enable one.
        if (ledger.grant != null && !poisoned) runCatching {
            val channel = notifications.getNotificationChannel(REMINDER_CHANNEL) ?: return@runCatching
            val copy = taskResourceContext(context)
            val name = copy.getString(R.string.reminder_channel)
            val description = copy.getString(R.string.reminder_channel_detail)
            if (channel.name.toString() != name || channel.description != description) {
                channel.name = name
                channel.description = description
                notifications.createNotificationChannel(channel)
            }
        }
        Unit
    }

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
        if (active == null && ledger.grant == null && ledger.plan == null && projection == null) return@synchronized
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
            if (ledger.grant?.binding != binding.digest) {
                blocked = false; invalidateLocked(true)
            } else if (!systemAllowed()) revokeSystemLocked()
            else {
                if (ledger.consumedThrough != 0L && ledger.consumedThrough !in due) {
                    if (!cancelPostedLocked()) cleanupFailed = true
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
            old.generation == grant.generation && ReminderPolicy.withinHorizon(old, time)) {
            ensureScheduledLocked(old); return
        }
        if (candidate == null && old == null) {
            if (consumed != ledger.consumedThrough) commitLocked(ledger.copy(consumedThrough = consumed))
            return
        }
        if (!commitLocked(ledger.copy(plan = candidate, consumedThrough = consumed))) return
        // A later unrelated slot must not erase a previously delivered generic
        // notification. Known projection invalidation/quiet/logout still cancel both.
        if (!cancelQueuedLocked()) cleanupFailed = true
        candidate?.let(::ensureScheduledLocked)
    }

    private fun active(info: WorkInfo): Boolean = info.state == WorkInfo.State.ENQUEUED ||
        info.state == WorkInfo.State.RUNNING || info.state == WorkInfo.State.BLOCKED
    private fun checking(plan: ReminderPlan): Boolean =
        !poisoned && checkingToken == plan.token && ledger.plan?.token == plan.token
    private fun recheckIfRequestedLocked(plan: ReminderPlan) {
        if (recheckToken != plan.token) return
        recheckToken = null
        if (ledger.plan?.token == plan.token) ensureScheduledLocked(plan)
    }
    private fun scheduleFailedLocked(plan: ReminderPlan) {
        if (!checking(plan)) return
        checkingToken = null; checkedToken = null; failed = true; publishLocked()
        recheckIfRequestedLocked(plan)
    }
    private fun verifyReceiptLocked(plan: ReminderPlan) {
        if (!checking(plan)) return
        val grant = ledger.grant
        if (grant == null || ReminderBinding.read(context)?.digest != grant.binding ||
            !systemAllowed() || !ReminderPolicy.withinHorizon(plan, now())) {
            refreshLocked(reconcile = false)
            if (checking(plan)) scheduleFailedLocked(plan)
            return
        }
        checkedToken = plan.token; checkingToken = null; failed = false; publishLocked()
        recheckIfRequestedLocked(plan)
    }

    /** A committed ledger is not a WorkManager receipt. Reconcile the exact opaque
     * plan tag against durable active work after refresh or an equivalent fresh
     * projection. A crash between ledger commit and enqueue leaves a repairable
     * orphan, not a permanently false "prepared" badge. No main-thread blocking. */
    private fun ensureScheduledLocked(plan: ReminderPlan) {
        if (poisoned || ledger.plan?.token != plan.token) return
        if (checkingToken == plan.token) { recheckToken = plan.token; return }
        checkedToken = null; checkingToken = plan.token
        val manager = try { work() } catch (_: Exception) { scheduleFailedLocked(plan); return }
        val query = try { manager.getWorkInfosForUniqueWork(REMINDER_WORK) }
            catch (_: Exception) { scheduleFailedLocked(plan); return }
        query.addListener({
            synchronized(lock) queryGate@ {
                if (!checking(plan)) return@queryGate
                val infos = runCatching { query.get() }.getOrNull()
                if (infos == null) { scheduleFailedLocked(plan); return@queryGate }
                val running = infos.filter(::active)
                if (running.size == 1 && REMINDER_TAG + plan.token in running.single().tags) {
                    verifyReceiptLocked(plan)
                } else enqueueExactLocked(manager, plan)
            }
        }, directExecutor)
    }

    private fun enqueueExactLocked(manager: WorkManager, plan: ReminderPlan) {
        if (!checking(plan)) return
        val grant = ledger.grant
        val time = now()
        if (grant == null || grant.generation != plan.generation || ReminderBinding.read(context)?.digest != grant.binding ||
            !systemAllowed() || !ReminderPolicy.withinHorizon(plan, time)) {
            refreshLocked(reconcile = false)
            if (checking(plan)) scheduleFailedLocked(plan)
            return
        }
        val request = OneTimeWorkRequestBuilder<LocalReminderWorker>()
            .setInputData(workDataOf(REMINDER_INPUT to plan.token))
            .addTag(REMINDER_TAG + plan.token)
            .setInitialDelay((plan.due - time.wall).coerceAtLeast(0), TimeUnit.MILLISECONDS)
            .build()
        try {
            val enqueued = manager.enqueueUniqueWork(REMINDER_WORK, ExistingWorkPolicy.REPLACE, request).result
            enqueued.addListener({
                synchronized(lock) enqueueGate@ {
                    if (!checking(plan)) return@enqueueGate
                    if (runCatching { enqueued.get() }.isFailure) { scheduleFailedLocked(plan); return@enqueueGate }
                    val receipt = try { manager.getWorkInfoById(request.id) }
                        catch (_: Exception) { scheduleFailedLocked(plan); return@enqueueGate }
                    receipt.addListener({
                        synchronized(lock) receiptGate@ {
                            if (!checking(plan)) return@receiptGate
                            val info = runCatching { receipt.get() }.getOrNull()
                            if (info != null && active(info) && REMINDER_TAG + plan.token in info.tags) {
                                verifyReceiptLocked(plan)
                            } else scheduleFailedLocked(plan)
                        }
                    }, directExecutor)
                }
            }, directExecutor)
        } catch (_: Exception) { scheduleFailedLocked(plan) }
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
        val copy = taskResourceContext(context)
        val channel = NotificationChannel(REMINDER_CHANNEL, copy.getString(R.string.reminder_channel),
            NotificationManager.IMPORTANCE_DEFAULT).apply {
            description = copy.getString(R.string.reminder_channel_detail)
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
        if (!poisoned && !cleanupFailed) failed = false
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
        refreshLocked(reconcile = false)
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
                val copy = taskResourceContext(context)
                val public = Notification.Builder(context, REMINDER_CHANNEL)
                    .setSmallIcon(R.drawable.ic_task0s_reminder).setContentTitle(copy.getString(R.string.reminder_title))
                    .setContentText(copy.getString(R.string.reminder_generic_public)).build()
                val body = copy.getString(R.string.reminder_body)
                val notification = Notification.Builder(context, REMINDER_CHANNEL)
                    .setSmallIcon(R.drawable.ic_task0s_reminder).setContentTitle(copy.getString(R.string.reminder_title))
                    .setContentText(body).setStyle(Notification.BigTextStyle().bigText(body))
                    .setVisibility(Notification.VISIBILITY_SECRET).setPublicVersion(public)
                    .setContentIntent(open).setAutoCancel(true).setOnlyAlertOnce(true)
                    .setTimeoutAfter(minOf(plan.expiry - time.wall, plan.expiry - plan.confirmedWall - (time.elapsed - plan.confirmedElapsed)).coerceAtLeast(1L)).build()
                // Runtime permission and channel were rechecked above; Android may also
                // refuse a concurrent user/system permission revocation.
                // Local I/O, certificate read and notification assembly can cross due,
                // quiet, or expiry boundaries. Consume stays durable; never post late.
                if (ReminderPolicy.eligible(plan, now(), ledger.quiet) && systemAllowed())
                    notifications.notify(REMINDER_NOTIFICATION, notification)
            } catch (_: SecurityException) {
                revokeSystemLocked()
            } catch (_: Exception) { failed = true }
        }
        publishLocked()
    }
}
