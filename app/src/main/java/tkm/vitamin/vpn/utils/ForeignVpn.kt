package tkm.vitamin.vpn.utils

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Process
import tkm.vitamin.vpn.database.DataStore

/**
 * Another app's VPN, while ours is not the one in the system.
 *
 * Android gives no API to stop it: a VPN is only replaced by the user accepting another one, or turned off in the
 * system VPN settings, so a ping measured under it is that tunnel's ping and nothing the app does can change that on
 * its own. Detecting it is therefore what the app can offer - a dialog that names the case and opens the settings page
 * where the other VPN is switched off.
 *
 * The VPN that this app runs must not count as somebody else's: it outlives the screen that started it, so after the
 * app was closed and opened again its own tunnel is exactly what the check meets first. A VPN network carries the UID
 * of the app that owns it, which tells the two apart; where that is not reported, the system's answer to VpnService
 * prepare does: it hands back an Intent exactly when this app is not the prepared one.
 */
object ForeignVpn {

    /** Whether a VPN this app does not run is the current default network right now. */
    fun active(context: Context): Boolean {
        // Our own tunnel is a VPN too, and the state of the service settles it without asking the system.
        if (DataStore.serviceState.canStop) return false
        val manager = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val vpnNetworks = try {
            manager.allNetworks.filter { network ->
                manager.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
            }
        } catch (_: SecurityException) {
            return false
        }
        if (vpnNetworks.isEmpty()) return false
        if (Build.VERSION.SDK_INT >= 29) {
            val owners = vpnNetworks.mapNotNull { network ->
                manager.getNetworkCapabilities(network)?.ownerUid?.takeIf { it != Process.INVALID_UID }
            }
            if (owners.isNotEmpty()) return owners.none { it == Process.myUid() }
        }
        // No owner reported: an Intent means this app is not the one holding the VPN slot.
        return android.net.VpnService.prepare(context) != null
    }
}
