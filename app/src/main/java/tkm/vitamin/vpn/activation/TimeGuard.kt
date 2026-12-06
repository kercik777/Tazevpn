package tkm.vitamin.vpn.activation

import android.app.Activity
import android.content.Intent
import android.provider.Settings
import androidx.appcompat.app.AlertDialog
import tkm.vitamin.vpn.R
import tkm.vitamin.vpn.ui.MobileAlertDialogBuilder
import java.util.WeakHashMap

/**
 * The clock has to be automatic, and it must never run behind the latest time the app has seen.
 * Otherwise an expired key could be made to look valid by moving the date back.
 */
object TimeGuard {

    /** A clock that jumped by less than this (NTP corrections, the user changing the time zone) is fine. */
    private const val ROLLBACK_TOLERANCE_MS = 120_000L

    private val shown = WeakHashMap<Activity, AlertDialog>()

    fun isTrustworthy(context: android.content.Context): Boolean {
        val resolver = context.contentResolver
        // A device that does not define the setting at all is taken as automatic.
        val automaticTime = Settings.Global.getInt(resolver, Settings.Global.AUTO_TIME, 1) == 1
        val automaticZone = Settings.Global.getInt(resolver, Settings.Global.AUTO_TIME_ZONE, 1) == 1
        if (!automaticTime || !automaticZone) return false
        val seen = ActivationManager.store(context).maxSeenTime
        return seen <= 0L || System.currentTimeMillis() >= seen - ROLLBACK_TOLERANCE_MS
    }

    /** Remembers the current time as the latest one seen. */
    fun remember(context: android.content.Context) {
        val store = ActivationManager.store(context)
        val now = System.currentTimeMillis()
        if (now > store.maxSeenTime) store.maxSeenTime = now
    }

    /**
     * Shows the blocking dialog when the clock cannot be trusted, and returns true then.
     * Call from onResume: the dialog comes back until the date and time are automatic again.
     */
    fun showDialogIfNeeded(activity: Activity): Boolean {
        if (activity.isFinishing || activity.isDestroyed) return false
        if (isTrustworthy(activity)) {
            shown.remove(activity)?.dismiss()
            remember(activity)
            return false
        }
        if (shown[activity]?.isShowing == true) return true
        val dialog = MobileAlertDialogBuilder(activity)
            .setTitle(R.string.time_guard_title)
            .setMessage(R.string.time_guard_message)
            .setPositiveButton(R.string.time_guard_open) { _, _ ->
                runCatching { activity.startActivity(Intent(Settings.ACTION_DATE_SETTINGS)) }
            }
            .setCancelable(false)
            .create()
        dialog.setOnDismissListener { shown.remove(activity) }
        shown[activity] = dialog
        return runCatching { dialog.show() }.isSuccess
    }
}
