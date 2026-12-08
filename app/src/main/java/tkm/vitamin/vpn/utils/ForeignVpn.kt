package tkm.vitamin.vpn.utils

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import tkm.vitamin.vpn.database.DataStore

/**
 * Another app's VPN, while ours is not running. Android gives no API to stop it: a VPN is only replaced by the user
 * accepting another one, or turned off in the system VPN settings, so a ping measured under it is that tunnel's ping
 * and nothing the app does can change that on its own. Detecting it is therefore what the app can offer - a dialog
 * that names the case and opens the settings page where the other VPN is switched off.
 */
object ForeignVpn {

    /** Whether a VPN this app does not run is the current default network right now. */
    fun active(context: Context): Boolean {
        // Our own tunnel is a VPN too; while it runs, the VPN in the system is this app's.
        if (DataStore.serviceState.canStop) return false
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        return try {
            manager.allNetworks.any { network ->
                manager.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
            }
        } catch (_: SecurityException) {
            false
        }
    }
}
