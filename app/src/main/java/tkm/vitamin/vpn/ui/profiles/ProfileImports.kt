package tkm.vitamin.vpn.ui.profiles

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.view.Menu
import android.view.MenuItem
import androidx.activity.result.contract.ActivityResultContracts
import tkm.vitamin.vpn.R
import tkm.vitamin.vpn.SagerNet
import tkm.vitamin.vpn.database.ProfileManager
import tkm.vitamin.vpn.database.SettingsMapper
import tkm.vitamin.vpn.ktx.Logs
import tkm.vitamin.vpn.ktx.readableMessage
import tkm.vitamin.vpn.ktx.snackbar
import tkm.vitamin.vpn.ktx.startFilesForResult
import tkm.vitamin.vpn.outbound.Outbound
import tkm.vitamin.vpn.outbound.`import`.ImportReport
import tkm.vitamin.vpn.outbound.`import`.ProfileImport
import tkm.vitamin.vpn.ui.ConfigurationFragment
import tkm.vitamin.vpn.ui.ScannerActivity
import tkm.vitamin.vpn.ui.SubscribeFlows
import tkm.vitamin.vpn.ui.SubscriptionReportDialog
import tkm.vitamin.vpn.ui.profile.AnyTLSSettingsActivity
import tkm.vitamin.vpn.ui.profile.AutoSelectorSettingsActivity
import tkm.vitamin.vpn.ui.profile.ChainSettingsActivity
import tkm.vitamin.vpn.ui.profile.CustomSettingsActivity
import tkm.vitamin.vpn.ui.profile.DirectSettingsActivity
import tkm.vitamin.vpn.ui.profile.DnsttSettingsActivity
import tkm.vitamin.vpn.ui.profile.HttpSettingsActivity
import tkm.vitamin.vpn.ui.profile.HysteriaSettingsActivity
import tkm.vitamin.vpn.ui.profile.JuicitySettingsActivity
import tkm.vitamin.vpn.ui.profile.MasqueSettingsActivity
import tkm.vitamin.vpn.ui.profile.MasterDnsSettingsActivity
import tkm.vitamin.vpn.ui.profile.MieruSettingsActivity
import tkm.vitamin.vpn.ui.profile.NaiveSettingsActivity
import tkm.vitamin.vpn.ui.profile.OpenConnectSettingsActivity
import tkm.vitamin.vpn.ui.profile.OpenVpnSettingsActivity
import tkm.vitamin.vpn.ui.profile.SSHSettingsActivity
import tkm.vitamin.vpn.ui.profile.ShadowTLSSettingsActivity
import tkm.vitamin.vpn.ui.profile.ShadowsocksSettingsActivity
import tkm.vitamin.vpn.ui.profile.ShadowsocksRSettingsActivity
import tkm.vitamin.vpn.ui.profile.SnellSettingsActivity
import tkm.vitamin.vpn.ui.profile.SocksSettingsActivity
import tkm.vitamin.vpn.ui.profile.TrojanSettingsActivity
import tkm.vitamin.vpn.ui.profile.TrustTunnelSettingsActivity
import tkm.vitamin.vpn.ui.profile.TuicSettingsActivity
import tkm.vitamin.vpn.ui.profile.VMessSettingsActivity
import tkm.vitamin.vpn.ui.profile.VlessSettingsActivity
import tkm.vitamin.vpn.ui.profile.WireGuardSettingsActivity
import tkm.vitamin.vpn.ui.profile.XrayVlessSettingsActivity

/** The "+" menu: scan, clipboard, file and the new-profile editors. Imports go to the current tab's group. */
class ProfileImports(private val host: ConfigurationFragment) {

    private val importFile = host.registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) importFile(uri)
    }

    /** Devices without a camera (TVs) have nothing to scan with. */
    fun prepare(menu: Menu) {
        menu.findItem(R.id.action_scan_qr_code)?.isVisible = hasCamera(host.requireContext())
    }

    private fun hasCamera(context: Context) =
        context.packageManager.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)

    fun onMenuItemClick(item: MenuItem): Boolean {
        when (item.itemId) {
            R.id.action_scan_qr_code -> host.startActivity(Intent(host.requireContext(), ScannerActivity::class.java))
            R.id.action_import_clipboard -> importClipboard()
            R.id.action_import_file -> host.startFilesForResult(importFile, "*/*")
            else -> {
                val editor = editorFor(item.itemId) ?: return false
                host.startActivity(Intent(host.requireContext(), editor))
            }
        }
        return true
    }

    /** import_or_handle_deeplink: links, documents, deep links and subscription URLs, into the current tab's group. */
    private fun importClipboard() {
        val text = SagerNet.getClipboardText()
        if (text.isBlank()) {
            host.snackbar(R.string.clipboard_empty).show()
        } else {
            SubscribeFlows.importText(host.requireActivity(), text)
        }
    }

    private fun importFile(uri: Uri) = SubscribeFlows.importFile(host.requireActivity(), uri)

    private fun editorFor(itemId: Int): Class<*>? = when (itemId) {
        R.id.action_new_auto_selector -> AutoSelectorSettingsActivity::class.java
        R.id.action_new_socks -> SocksSettingsActivity::class.java
        R.id.action_new_http -> HttpSettingsActivity::class.java
        R.id.action_new_ss -> ShadowsocksSettingsActivity::class.java
        R.id.action_new_ssr -> ShadowsocksRSettingsActivity::class.java
        R.id.action_new_vmess -> VMessSettingsActivity::class.java
        R.id.action_new_vless -> VlessSettingsActivity::class.java
        R.id.action_new_xray_vless -> XrayVlessSettingsActivity::class.java
        R.id.action_new_trojan -> TrojanSettingsActivity::class.java
        R.id.action_new_mieru -> MieruSettingsActivity::class.java
        R.id.action_new_naive -> NaiveSettingsActivity::class.java
        R.id.action_new_hysteria -> HysteriaSettingsActivity::class.java
        R.id.action_new_tuic -> TuicSettingsActivity::class.java
        R.id.action_new_juicity -> JuicitySettingsActivity::class.java
        R.id.action_new_ssh -> SSHSettingsActivity::class.java
        R.id.action_new_snell -> SnellSettingsActivity::class.java
        R.id.action_new_wg -> WireGuardSettingsActivity::class.java
        R.id.action_new_shadowtls -> ShadowTLSSettingsActivity::class.java
        R.id.action_new_anytls -> AnyTLSSettingsActivity::class.java
        R.id.action_new_trusttunnel -> TrustTunnelSettingsActivity::class.java
        R.id.action_new_dnstt -> DnsttSettingsActivity::class.java
        R.id.action_new_masterdns -> MasterDnsSettingsActivity::class.java
        R.id.action_new_direct -> DirectSettingsActivity::class.java
        R.id.action_new_masque -> MasqueSettingsActivity::class.java
        R.id.action_new_openvpn -> OpenVpnSettingsActivity::class.java
        R.id.action_new_openconnect -> OpenConnectSettingsActivity::class.java
        R.id.action_new_config -> CustomSettingsActivity::class.java
        R.id.action_new_chain -> ChainSettingsActivity::class.java
        else -> null
    }
}
