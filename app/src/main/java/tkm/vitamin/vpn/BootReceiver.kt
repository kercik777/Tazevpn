package tkm.vitamin.vpn

import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import tkm.vitamin.vpn.database.DataStore
import tkm.vitamin.vpn.ktx.app

class BootReceiver : BroadcastReceiver() {
    companion object {
        private val componentName by lazy { ComponentName(app, BootReceiver::class.java) }
        var enabled: Boolean
            get() = app.packageManager.getComponentEnabledSetting(componentName) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED
            set(value) = app.packageManager.setComponentEnabledSetting(
                componentName, if (value) PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                else PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP
            )
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (!DataStore.rememberEnable) {   // sanity check
            enabled = false
            return
        }

        val doStart = when (intent.action) {
            Intent.ACTION_LOCKED_BOOT_COMPLETED -> false // DataStore.directBootAware
            else -> Build.VERSION.SDK_INT < 24 || SagerNet.user.isUserUnlocked
        } && DataStore.selectedProxy > 0

        if (doStart) SagerNet.startService()
    }
}

/**
 * Always enabled, unlike [BootReceiver]: after MY_PACKAGE_REPLACED (the app was updated from outside) it
 * auto-connects when remember_enable is on.
 */
class PackageReplacedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        // An update can clear what the system had queued for us: the subscription wake-up is put back here, since the
        // app may not be opened for days after one.
        tkm.vitamin.vpn.group.SubscriptionAlarm.arm()
        if (DataStore.rememberEnable && DataStore.selectedProxy > 0 && (Build.VERSION.SDK_INT < 24 || SagerNet.user.isUserUnlocked)) {
            SagerNet.startService()
        }
    }
}
