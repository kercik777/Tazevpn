package tkm.vitamin.vpn.group

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import tkm.vitamin.vpn.ktx.Logs
import tkm.vitamin.vpn.ktx.app
import tkm.vitamin.vpn.ktx.runOnDefaultDispatcher

/**
 * The wake-up the system cannot put off as far as it puts off a periodic job: an alarm set for the exact moment the
 * soonest subscription is due (the period from the settings, counted from its last update), which wakes the app and
 * runs the same automatic update the poll runs - only on time.
 *
 * The alarm never replaces the poll: WorkManager stays the safety net for a wake-up that was lost to a reboot, a
 * forced stop or a manufacturer's own battery manager, and both paths share one lock and the same due times, so a
 * subscription is updated once, not twice. The alarm is always re-armed from the pass that just ran, so it follows
 * the new times - a successful update moves the next one a whole period ahead, a failed attempt the same.
 *
 * `setExactAndAllowWhileIdle` fires in Doze and is used wherever Android allows it without a permission (all
 * versions below 12, and above it only if the user granted the exact-alarm one). Where it is refused,
 * `setAndAllowWhileIdle` takes over: the system may still postpone it by a few minutes, which no app can avoid
 * without a permanent foreground service - the case that never applies while the VPN is off.
 */
object SubscriptionAlarm {

    const val ACTION_FIRE = "tkm.vitamin.vpn.action.SUBSCRIPTION_DUE"

    /** One id for the pending intent: there is exactly one wake-up, always the soonest due time. */
    private const val REQUEST_CODE = 2408

    /**
     * A due time that has already passed is honoured this soon rather than immediately: the pass marks the attempt,
     * which moves the next due time a whole period ahead, so this delay also keeps a broken clock from spinning.
     */
    private const val OVERDUE_DELAY_MS = 30_000L

    private fun pendingIntent(flags: Int): PendingIntent = PendingIntent.getBroadcast(
        app,
        REQUEST_CODE,
        Intent(app, SubscriptionAlarmReceiver::class.java).setAction(ACTION_FIRE),
        flags,
    )

    /** Sets (or moves) the wake-up from a background thread. */
    fun arm() = runOnDefaultDispatcher { armNow() }

    /**
     * Sets the wake-up to the earliest due time of any group, or cancels it while nothing is updated automatically.
     * Safe to call from anywhere and as often as wanted: the same pending intent is only moved.
     */
    fun armNow() {
        try {
            val manager = app.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val pending = pendingIntent(PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
            val now = System.currentTimeMillis()
            val due = SubscriptionScheduler.nextDueAt(now / 1000)
            if (due == null) {
                manager.cancel(pending)
                return
            }
            val triggerAt = maxOf(due * 1000, now + OVERDUE_DELAY_MS)
            val inMinutes = (triggerAt - now) / 60_000L
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || manager.canScheduleExactAlarms()) {
                try {
                    manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pending)
                    Logs.i("Subscription alarm: next wake-up in $inMinutes min")
                    return
                } catch (e: SecurityException) {
                    Logs.w("Subscription alarm: the exact wake-up was refused, using an inexact one", e)
                }
            }
            manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pending)
            Logs.i("Subscription alarm: next wake-up in $inMinutes min (inexact)")
        } catch (e: Throwable) {
            Logs.w("Subscription alarm: arming failed", e)
        }
    }
}

/**
 * The wake-up itself: the next alarm is set first, then the pass runs inside the window the system gives a broadcast.
 * The pass is also queued as a one-time job, so a process taken away mid-download is picked up by WorkManager; the
 * shared lock and the due times make whichever path comes second find nothing to do.
 */
class SubscriptionAlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != SubscriptionAlarm.ACTION_FIRE) return
        val pending = goAsync()
        runOnDefaultDispatcher {
            try {
                SubscriptionAlarm.armNow()
                SubscriptionScheduler.runFromAlarm()
            } catch (e: Throwable) {
                Logs.w("Subscription alarm: the pass failed", e)
            } finally {
                pending.finish()
            }
        }
    }
}

/**
 * An alarm does not survive a reboot and WorkManager only reschedules once the app is opened: this receiver puts the
 * wake-up back. It starts nothing else, so the VPN's own boot behaviour (`BootReceiver`, off unless the user asked
 * for it) is untouched.
 */
class SubscriptionAlarmBootReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val pending = goAsync()
        runOnDefaultDispatcher {
            try {
                SubscriptionAlarm.armNow()
            } catch (e: Throwable) {
                Logs.w("Subscription alarm: arming after a reboot failed", e)
            } finally {
                pending.finish()
            }
        }
    }
}
