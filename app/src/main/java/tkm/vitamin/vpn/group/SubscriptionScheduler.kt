package tkm.vitamin.vpn.group

import android.content.Context
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequest
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequest
import androidx.work.WorkerParameters
import androidx.work.multiprocess.RemoteCoroutineWorker
import androidx.work.multiprocess.RemoteListenableWorker
import androidx.work.multiprocess.RemoteWorkManager
import androidx.work.multiprocess.RemoteWorkerService
import com.google.common.util.concurrent.ListenableFuture
import tkm.vitamin.vpn.R
import tkm.vitamin.vpn.database.DataStore
import tkm.vitamin.vpn.database.GroupRepo
import tkm.vitamin.vpn.database.ProxyGroup
import tkm.vitamin.vpn.ktx.Logs
import tkm.vitamin.vpn.ktx.app
import tkm.vitamin.vpn.ktx.runOnDefaultDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * The automatic subscription update (GroupUpdater::CheckAutoUpdate on PeriodicRunner, mainwindow_setup.cpp): each
 * group follows its own [interval] and is due exactly that long after its last successful update or automatic
 * attempt - never earlier. The worker looks at the due times every [POLL_MINUTES] and queues the groups whose period
 * is over, so a group starts within a quarter of an hour of its time, not before it.
 *
 * The previous build polled once per period and took every group due before the middle of the next period, which
 * started a subscription up to half its period early: an hour-long subscription could refresh after thirty minutes.
 */
object SubscriptionScheduler {

    const val MIN_INTERVAL_MINUTES = 30

    /** How often the poll looks at the due times: the WorkManager minimum, so an update is late, never early. */
    private const val POLL_MINUTES = 15
    private const val POLL_SECONDS = POLL_MINUTES * 60L

    private const val WORK_NAME = "RawlineSubscriptionScheduler"
    private const val OLD_WORK_NAME = "SubscriptionScheduler"

    /** The per-group updater of v11 and older, whose worker class is gone. */
    private const val LEGACY_WORK_NAME = "SubscriptionUpdater"

    private const val KEY_PERIOD = "period"

    /** The one-time job the alarm queues as a safety net, and the window a wake-up uses for the download itself. */
    private const val ALARM_WORK_NAME = "RawlineSubscriptionAlarmRun"
    private const val ALARM_WINDOW_MS = 8_000L

    /**
     * One automatic pass at a time. The alarm, the periodic poll and the watch while a profile runs all come here, so
     * a subscription is updated once: whichever comes second finds the due time already moved.
     */
    private val autoUpdateLock = Mutex()

    /** autoAttempts (GroupUpdater.hpp): in :bg memory, so a new :bg process retries a failing group once. */
    private val attempts = ConcurrentHashMap<Long, Long>()

    /** Keep manual updates alive after the activity closes, without a foreground notification. */
    fun holdQueue() {
        runOnDefaultDispatcher {
            try {
                val request=OneTimeWorkRequest.Builder(QueueTask::class.java).setInputData(
                    Data.Builder()
                        .putString(RemoteListenableWorker.ARGUMENT_PACKAGE_NAME,app.packageName)
                        .putString(RemoteListenableWorker.ARGUMENT_CLASS_NAME,RemoteWorkerService::class.java.name)
                        .build()
                ).build()
                RemoteWorkManager.getInstance(app).enqueueUniqueWork("SubscriptionQueue",ExistingWorkPolicy.APPEND_OR_REPLACE,listOf(request)).await()
            } catch(e: Exception) { Logs.w("SubscriptionScheduler: queue worker failed",e) }
        }
    }

    class QueueTask(appContext: Context,params: WorkerParameters):RemoteCoroutineWorker(appContext,params) {
        override suspend fun doRemoteWork(): Result {
            SubscriptionQueue.awaitIdle()
            return Result.success()
        }
    }

    /** The group's own period, else sub_auto_update, in minutes; null when it is not updated automatically. */
    fun intervalOf(group: tkm.vitamin.vpn.database.ProxyGroup): Int? {
        val seconds = interval(group)
        return if (seconds <= 0L) null else (seconds / 60L).toInt()
    }

    /** The period has passed: the update starts when it is over and not a second earlier. */
    private fun due(group: tkm.vitamin.vpn.database.ProxyGroup, interval: Int, now: Long) =
        now - group.subLastUpdate >= interval * 60L

    /**
     * ResolveAutoUpdate (GroupUpdater.cpp:429-440) in seconds, 0 = not updated automatically: the group's own period,
     * else sub_auto_update. The provider's profile-update-interval is never followed, and nothing is automatic while
     * sub_auto_update is off.
     */
    fun interval(
        group: ProxyGroup,
        global: Int = DataStore.subAutoUpdate,
        @Suppress("UNUSED_PARAMETER") respectServer: Boolean = DataStore.subRespectServerInterval,
    ): Long {
        if (global < MIN_INTERVAL_MINUTES || group.url.isEmpty() || group.archive || group.skipAutoUpdate) return 0L
        val options = group.subOptions
        // profile-update-interval from the provider is deliberately ignored: the period set in the app wins, so a
        // subscription cannot make itself refresh every hour behind the user's back. The group's own period comes
        // before the common one - both the background poll and the watch while connected read this single number.
        val own = options.autoUpdateMinutes.takeIf { it >= MIN_INTERVAL_MINUTES } ?: options.updateInterval
        if (own > 0) return maxOf(own, MIN_INTERVAL_MINUTES).toLong() * 60L
        return global * 60L
    }

    /** The provider's profile-update-interval is never followed; the switch is hidden from the settings. */
    @Suppress("UNUSED_PARAMETER")
    fun followsServerInterval(group: ProxyGroup): Boolean = false

    /**
     * Whether [group]'s automatic update is due now: the app was opened after its period passed, so the poll that
     * should have run in the background did not. Nothing is due while automatic updates are off.
     */
    fun isDue(group: ProxyGroup, now: Long = nowSeconds()): Boolean {
        val interval = interval(group)
        if (interval <= 0) return false
        val last = maxOf(group.subLastUpdate, attempts[group.id] ?: 0L)
        return last <= 0 || now - last >= interval
    }

    /** autoUpdateDue (GroupUpdater.cpp:519-523): a failed attempt waits the interval too. */
    private fun due(group: ProxyGroup, interval: Long): Long {
        val last = maxOf(group.subLastUpdate, attempts[group.id] ?: 0L)
        return if (last <= 0) 0 else last + interval
    }

    private class Plan(val period: Long, val initialDelay: Long)

    /** The earliest due time across the groups, epoch seconds; null while nothing is updated automatically. */
    private fun earliestDue(): Long? {
        val global = DataStore.subAutoUpdate
        if (global < MIN_INTERVAL_MINUTES) return null
        val respectServer = DataStore.subRespectServerInterval
        var next = Long.MAX_VALUE
        for (group in GroupRepo.all()) {
            val interval = interval(group, global, respectServer)
            if (interval <= 0) continue
            next = minOf(next, due(group, interval))
        }
        return if (next == Long.MAX_VALUE) null else next
    }

    /**
     * The moment the soonest group is due, epoch seconds, never in the past; null while nothing is updated
     * automatically. This is the time the alarm is set for - the poll below only ever adds its own cap on top.
     */
    fun nextDueAt(now: Long = nowSeconds()): Long? = earliestDue()?.let { maxOf(it, now) }

    /**
     * The poll period is fixed at [POLL_MINUTES]; the first run waits for the earliest due time, at most one period
     * away. null = nothing is updated automatically.
     */
    private fun plan(now: Long): Plan? {
        val next = earliestDue() ?: return null
        return Plan(POLL_SECONDS, (next - now).coerceIn(0L, POLL_SECONDS))
    }

    private fun nowSeconds(): Long = System.currentTimeMillis() / 1000

    /**
     * Plans the periodic poll from the groups and the settings, or cancels it while nothing is updated automatically.
     * UPDATE (app start included) registers the job again whatever happened to it, and keeps the current period's start.
     */
    fun schedule() {
        runOnDefaultDispatcher {
            try {
                val workManager = RemoteWorkManager.getInstance(app)
                workManager.cancelUniqueWork(LEGACY_WORK_NAME).await()
                workManager.cancelUniqueWork(OLD_WORK_NAME).await()
                val plan = plan(nowSeconds())
                if (plan == null) {
                    workManager.cancelUniqueWork(WORK_NAME).await()
                    SubscriptionAlarm.armNow()
                    return@runOnDefaultDispatcher
                }
                val request = PeriodicWorkRequest.Builder(UpdateTask::class.java, plan.period, TimeUnit.SECONDS)
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .setInitialDelay(plan.initialDelay, TimeUnit.SECONDS)
                    .setInputData(
                        // The worker runs in the :bg process, where the queue lives.
                        Data.Builder()
                            .putString(RemoteListenableWorker.ARGUMENT_PACKAGE_NAME, app.packageName)
                            .putString(RemoteListenableWorker.ARGUMENT_CLASS_NAME, RemoteWorkerService::class.java.name)
                            .putLong(KEY_PERIOD, plan.period)
                            .build()
                    )
                    .build()
                workManager.enqueueUniquePeriodicWork(WORK_NAME, ExistingPeriodicWorkPolicy.UPDATE, request).await()
                // The poll is the safety net; the alarm is the one that lands on the due time itself.
                SubscriptionAlarm.armNow()
            } catch (e: Throwable) {
                Logs.w("SubscriptionScheduler: scheduling failed", e)
            }
        }
    }

    /**
     * The provider's list of links, asked for right before the servers it names. A list that cannot be fetched keeps
     * the one the app has and the update goes on; only a cancelled coroutine stops here.
     */
    private suspend fun askForTheList() {
        try {
            SubscriptionLinks.refresh(force = true, interactive = false)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Logs.w("SubscriptionScheduler: the list could not be asked for", e)
        }
    }

    /**
     * CheckAutoUpdate (GroupUpdater.cpp:525-535): queues every group whose period is over, in tab order; returns how
     * many queued. A group that is not due yet is left for a later poll, however close its time is.
     *
     * The list of links is asked for first, and only when something is due: the provider may have replaced the links,
     * and the servers are taken by the links it names now. A list that cannot be fetched keeps the one the app has and
     * the update goes on - the document is the map, not the road.
     */
    private suspend fun checkAutoUpdate(): Int {
        val now = nowSeconds()
        val global = DataStore.subAutoUpdate
        val respectServer = DataStore.subRespectServerInterval
        val dueGroups = GroupRepo.all().filter { group ->
            val interval = interval(group, global, respectServer)
            interval > 0 && due(group, interval) <= now
        }
        if (dueGroups.isEmpty()) return 0
        askForTheList()
        for (group in dueGroups) {
            attempts[group.id] = now
            Logs.i(app.getString(R.string.subs_auto_update_running, group.displayName()))
            // Failures go to the log only (notifyErrors is off for a background refresh).
            SubscriptionQueue.refreshGroup(group.id, showDiff = false, foreground = false)
        }
        return dueGroups.size
    }

    private suspend fun <T> ListenableFuture<T>.await(): T = suspendCancellableCoroutine { cont ->
        addListener({
            try {
                cont.resume(get())
            } catch (e: Throwable) {
                cont.resumeWithException(e)
            }
        }, { it.run() })
    }

    /**
     * One automatic pass, serialized with the other two paths and with the next wake-up re-armed whatever it did: a
     * pass that failed must still be followed by the next one.
     */
    private suspend fun runAutoUpdate(): Int = autoUpdateLock.withLock {
        try {
            checkAutoUpdate()
        } finally {
            SubscriptionAlarm.armNow()
        }
    }

    /**
     * The pass the alarm asked for: queued as a one-time job first, so a process taken away mid-download is picked up
     * by WorkManager, then run here, in the window the wake-up gave us. KEEP makes the queued copy a no-op when this
     * path got there first.
     */
    suspend fun runFromAlarm() {
        runNow()
        if (runAutoUpdate() > 0) {
            withTimeoutOrNull(ALARM_WINDOW_MS) { SubscriptionQueue.awaitIdle() }
        }
    }

    /** Queues one pass as a one-time remote job; the same class the poll uses, so both share one code path. */
    private suspend fun runNow() {
        try {
            val request = OneTimeWorkRequest.Builder(UpdateTask::class.java)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setInputData(
                    Data.Builder()
                        .putString(RemoteListenableWorker.ARGUMENT_PACKAGE_NAME, app.packageName)
                        .putString(RemoteListenableWorker.ARGUMENT_CLASS_NAME, RemoteWorkerService::class.java.name)
                        // No period: this run only does the pass, it never re-plans the periodic job.
                        .putLong(KEY_PERIOD, 0L)
                        .build()
                )
                .build()
            RemoteWorkManager.getInstance(app).enqueueUniqueWork(ALARM_WORK_NAME, ExistingWorkPolicy.KEEP, listOf(request)).await()
        } catch (e: Throwable) {
            Logs.w("SubscriptionScheduler: the alarm's pass could not be queued", e)
        }
    }

    class UpdateTask(appContext: Context, params: WorkerParameters) : RemoteCoroutineWorker(appContext, params) {
        override suspend fun doRemoteWork(): Result {
            val period = inputData.getLong(KEY_PERIOD, 0L)
            runAutoUpdate()
            // Whatever this pass queued - or what the alarm started a moment ago - has to finish before the process
            // is allowed to fall asleep again.
            SubscriptionQueue.awaitIdle()
            // The plan moved without a reschedule (a restored backup, a server interval, a removed group): follow it.
            if (period > 0 && plan(nowSeconds())?.period != period) schedule()
            return Result.success()
        }
    }

    /** Refreshes the subscriptions whose period has passed; the worker, the alarm and [watch] share the lock. */
    suspend fun refreshDue() = autoUpdateLock.withLock {
        try {
            val now = System.currentTimeMillis() / 1000
            val groups = GroupRepo.all().filter { group -> intervalOf(group)?.let { due(group, it, now) } == true }
            if (groups.isEmpty()) return@withLock
            // The same order as the worker's: the list of links first, then the servers it names.
            askForTheList()
            DataStore.subAutoUpdateLast = now
            Logs.i(app.getString(R.string.subs_auto_update_running, app.getString(R.string.subs_auto_update_task)))
            for (group in groups) SubscriptionQueue.refreshGroup(group.id, false, foreground = false)
            SubscriptionQueue.awaitIdle()
        } finally {
            SubscriptionAlarm.armNow()
        }
    }

    /**
     * While a profile runs, its foreground service keeps :bg awake, so the service looks for due subscriptions itself:
     * vivo and Xiaomi defer WorkManager's periodic work for hours, and updates stopped until the app was opened.
     */
    fun watch(): kotlinx.coroutines.Job = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.IO).launch {
        while (isActive) {
            delay(5 * 60_000L)
            try { refreshDue() } catch (e: Exception) { Logs.w("SubscriptionScheduler: update while connected failed", e) }
        }
    }
}
