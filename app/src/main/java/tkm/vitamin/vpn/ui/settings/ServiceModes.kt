package tkm.vitamin.vpn.ui.settings

import android.content.Context
import android.widget.Toast
import androidx.annotation.StringRes
import tkm.vitamin.vpn.Key
import tkm.vitamin.vpn.R
import tkm.vitamin.vpn.SagerNet
import tkm.vitamin.vpn.bg.BaseService
import tkm.vitamin.vpn.bg.root.RootClient
import tkm.vitamin.vpn.bg.root.RootExtras
import tkm.vitamin.vpn.database.DataStore
import tkm.vitamin.vpn.ktx.Logs
import tkm.vitamin.vpn.ktx.runOnDefaultDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/** The service modes on offer and the way from one to another, for the settings and the home screen. */
object ServiceModes {

    private const val ROOT_STOP_TIMEOUT_MS = 5000L

    /** Root shows only where this app could get it, or while it is in use, so that it can be left. */
    fun offered(): List<Pair<String, Int>> = listOfNotNull(
        Key.MODE_VPN to R.string.service_mode_vpn,
        Key.MODE_PROXY to R.string.service_mode_proxy,
        (Key.MODE_ROOT to R.string.service_mode_root).takeIf { DataStore.rootMode || RootClient.available },
    )

    /** The mode behind a home switch: with Root chosen, the TUN switch runs Root's tun. */
    fun ofSwitch(mode: String): String = if (mode == Key.MODE_VPN && DataStore.rootMode) Key.MODE_ROOT else mode

    /**
     * Stops what runs and moves to [mode]; false when the root manager refused Root. The root service stops before the
     * mode changes and its rules go after it: rules a kill switch kept at that stop would block the apps they captured
     * in the new mode. [write] stores the mode.
     */
    suspend fun change(context: Context, mode: String, write: (String) -> Unit = { DataStore.serviceMode = it }): Boolean {
        if (mode == DataStore.serviceMode) return true
        if (mode == Key.MODE_ROOT && !runCatching { RootClient.requestRoot() }.getOrDefault(false)) {
            message(context, R.string.root_no_access)
            return false
        }
        if (DataStore.rootMode) {
            if (running()) {
                SagerNet.stopService()
                withTimeoutOrNull(ROOT_STOP_TIMEOUT_MS) { while (running()) delay(100L) }
            }
        } else {
            if (running()) {
                SagerNet.stopService()
                withTimeoutOrNull(ROOT_STOP_TIMEOUT_MS) { while (running()) delay(100L) }
            }
        }
        store(context, mode, write)
        return true
    }

    /** Stores [mode] with nothing running. */
    fun store(context: Context, mode: String, write: (String) -> Unit = { DataStore.serviceMode = it }) {
        val fromRoot = DataStore.rootMode && mode != Key.MODE_ROOT
        // The main activity binds the new mode's service as soon as the mode is written.
        RootExtras.syncVpnServiceComponent(context, mode)
        write(mode)
        if (fromRoot) cleanUpRoot()
    }

    fun cleanUpRoot() {
        // granted is false in a fresh UI process; the bridge asks :bg, which has its own grant.
        if (RootClient.notDenied) runOnDefaultDispatcher { runCatching { RootClient.cleanup() }.onFailure { Logs.w(it) } }
    }

    private fun running() = DataStore.serviceState.canStop || DataStore.serviceState == BaseService.State.Stopping

    private fun message(context: Context, @StringRes text: Int) = Toast.makeText(context, text, Toast.LENGTH_LONG).show()
}
