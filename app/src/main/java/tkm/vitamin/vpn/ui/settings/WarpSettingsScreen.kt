package tkm.vitamin.vpn.ui.settings

import android.content.Context
import android.content.Intent
import android.util.AttributeSet
import androidx.lifecycle.lifecycleScope
import androidx.preference.EditTextPreference
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceDataStore
import androidx.preference.SwitchPreference
import tkm.vitamin.vpn.Action
import tkm.vitamin.vpn.R
import tkm.vitamin.vpn.SagerNet
import tkm.vitamin.vpn.bg.PsiphonTunnel
import tkm.vitamin.vpn.database.DataStore
import tkm.vitamin.vpn.database.SettingValidators
import tkm.vitamin.vpn.database.SettingsRegistry
import tkm.vitamin.vpn.database.preference.OnPreferenceDataStoreChangeListener
import tkm.vitamin.vpn.ktx.Logs
import tkm.vitamin.vpn.ktx.needReload
import tkm.vitamin.vpn.ktx.readableMessage
import tkm.vitamin.vpn.ktx.runOnMainDispatcher
import tkm.vitamin.vpn.ui.MobileAlertDialogBuilder
import tkm.vitamin.vpn.ui.profile.ProfileSettingsActivity
import tkm.vitamin.vpn.ui.profile.profileSettingsIntent
import tkm.vitamin.vpn.ui.warp.WarpClient
import tkm.vitamin.vpn.ui.warp.WarpProfile
import tkm.vitamin.vpn.ui.warp.WarpFinder
import tkm.vitamin.vpn.ui.warp.WarpGenerate
import tkm.vitamin.vpn.ui.warp.WarpProfiles
import tkm.vitamin.vpn.validation.Validation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import moe.matsuri.nb4a.ui.SimpleMenuPreference
import tkm.vitamin.vpn.database.GroupRepo
import tkm.vitamin.vpn.database.ProfileManager
import tkm.vitamin.vpn.outbound.Outbound
import tkm.vitamin.vpn.outbound.types.Socks

/**
 * Routing Settings › WARP: the desktop Warp tab (dialog_manage_routes.cpp:433-503, 570-590), saved as it is edited.
 * The WARP fields only shape the generated config while WARP is enabled.
 */
class WarpSettingsFragment : SettingsScreenFragment(R.xml.settings_warp) {

    private var amneziaPending = false
    private var amneziaError = ""

    override fun bind() {
        val enable = pref<SwitchPreference>(SettingsRegistry.ENABLE_WARP.key)
        enable.setOnPreferenceChangeListener { _, newValue ->
            val enabled = newValue as Boolean
            if (enabled && !WarpClient.isGenerated()) {
                DataStore.enableWarp = false
                toast(R.string.warp_not_generated)
                return@setOnPreferenceChangeListener false
            }
            DataStore.enableWarp = enabled
            if (DataStore.serviceState.started) SagerNet.reloadService()
            true
        }

        val wireGuard = pref<PreferenceCategory>(KEY_WIREGUARD)
        val masque = pref<PreferenceCategory>(KEY_MASQUE)
        val mode = pref<SimpleMenuPreference>(SettingsRegistry.WARP_MODE.key)
        mode.summaryProvider = Preference.SummaryProvider<SimpleMenuPreference> {
            getString(R.string.warp_mode_sum, it.entry ?: "")
        }
        fun showMode(value: String?) {
            masque.isVisible = value == WarpClient.TUNNEL_MASQUE
            wireGuard.isVisible = !masque.isVisible
            if (value == WarpClient.MODE_AMNEZIA && DataStore.warpAmneziaPackets.isEmpty()) generateAmneziaPackets()
        }
        showMode(mode.value)
        mode.setOnPreferenceChangeListener { _, newValue ->
            showMode(newValue as String)
            // The row in the list follows the stored mode: the watcher below rebuilds it once the value is written,
            // since this listener runs before the preference stores it.
            reloadIfEnabled()
            true
        }
        validation.addRule(listOf(enable.key, mode.key), label = mode.title?.toString()) {
            when {
                !enable.isChecked || mode.value != WarpClient.MODE_AMNEZIA -> ""
                DataStore.warpAmneziaPackets.isNotEmpty() -> ""
                amneziaPending -> getString(R.string.warp_amnezia_generating)
                else -> amneziaError.ifEmpty { getString(R.string.warp_amnezia_missing) }
            }
        }

        for (setting in listOf(
            SettingsRegistry.WARP_EP, SettingsRegistry.WARP_PRIVATE_KEY, SettingsRegistry.WARP_PUBLIC_KEY,
            SettingsRegistry.WARP_MASQUE_EP, SettingsRegistry.WARP_MASQUE_PRIVATE_KEY,
            SettingsRegistry.WARP_MASQUE_PEER_PUBLIC_KEY, SettingsRegistry.WARP_MASQUE_SNI,
        )) trimmedText(setting.key)
        for (setting in listOf(SettingsRegistry.WARP_PRIVATE_KEY, SettingsRegistry.WARP_MASQUE_PRIVATE_KEY)) {
            pref<EditTextPreference>(setting.key).summaryProvider = ProfileSettingsActivity.PasswordSummaryProvider
        }
        for (setting in listOf(
            SettingsRegistry.WARP_IFC_ADDRS, SettingsRegistry.WARP_RESERVED, SettingsRegistry.WARP_MASQUE_IFC_ADDRS,
        )) itemList(setting.key)

        val httpMode = pref<SimpleMenuPreference>(SettingsRegistry.WARP_MASQUE_HTTP_MODE.key)
        httpMode.summaryProvider = Preference.SummaryProvider<SimpleMenuPreference> {
            getString(R.string.warp_http_version_sum, it.entry ?: "")
        }
        httpMode.setOnPreferenceChangeListener { _, _ ->
            reloadIfEnabled()
            true
        }

        pref<Preference>(KEY_GENERATE).setOnPreferenceClickListener { button ->
            // The row this identity builds is the one the running tunnel was made from: stop it first.
            if (DataStore.serviceState.canStop) {
                MobileAlertDialogBuilder(requireContext())
                    .setTitle(R.string.warp_vpn_running_title)
                    .setMessage(R.string.warp_vpn_running_sum)
                    .setPositiveButton(R.string.vpn_turn_off) { _, _ ->
                        requireContext().sendBroadcast(
                            Intent(Action.CLOSE).setPackage(requireContext().packageName)
                        )
                    }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
                return@setOnPreferenceClickListener true
            }
            val masqueMode = mode.value == WarpClient.TUNNEL_MASQUE
            val tunnelType = if (masqueMode) WarpClient.TUNNEL_MASQUE else WarpClient.TUNNEL_WIREGUARD
            val onPackets = if (mode.value == WarpClient.MODE_AMNEZIA) ::packetsGenerated else null
            WarpGenerate.generate(
                this, requireContext(), button, tunnelType, R.string.warp_generate_failed, onPackets,
            ) { fill(it, masqueMode) }
            true
        }

        // editWarpApiHosts (dialog_manage_routes.cpp:51-81): shows the default host while empty, saves normalised.
        val hosts = pref<StringListPreference>(SettingsRegistry.WARP_API_HOSTS.key)
        hosts.dialogMessage = getString(R.string.warp_api_hosts_message, WarpClient.DEFAULT_API_HOST)
        hosts.summaryProvider = Preference.SummaryProvider<StringListPreference> {
            if (it.text.isNullOrBlank()) {
                getString(R.string.setting_default_value, WarpClient.DEFAULT_API_HOST)
            } else {
                LinesSummaryProvider(maxLines = 3).provideSummary(it)
            }
        }
        hosts.setOnBindEditTextListener { editText ->
            if (editText.text.isNullOrBlank()) editText.setText(WarpClient.DEFAULT_API_HOST)
            editText.setHorizontallyScrolling(true)
            editText.setSelection(editText.text.length)
        }
        hosts.setOnPreferenceChangeListener { _, newValue ->
            hosts.text = WarpClient.normalizeApiHosts(newValue as String?).joinToString("\n")
            false
        }

        val fragment = pref<SwitchPreference>(SettingsRegistry.WARP_API_TLS_FRAGMENT.key)
        val fallbackDelay = pref<EditTextPreference>(SettingsRegistry.WARP_API_TLS_FRAGMENT_FALLBACK_DELAY.key)
        fallbackDelay.isEnabled = fragment.isChecked
        fragment.setOnPreferenceChangeListener { _, newValue ->
            fallbackDelay.isEnabled = newValue as Boolean
            validation.refresh()
            true
        }
        gateText(
            fallbackDelay.key, Validation.Rules.duration(), reload = false,
            invalid = R.string.invalid_duration, valid = SettingValidators::isDurationOrEmpty,
        )
        fallbackDelay.summaryProvider = DefaultSummaryProvider("500ms")

        // CheckWarp: opens a page through the WARP the app keeps, without saving anything; the summary keeps the answer.
        // Behind the selected server it is Cloudflare's view of that server's egress that answers.
        pref<Preference>(KEY_CHECK).setOnPreferenceClickListener { row ->
            val outbound = WarpProfile.outbound()
            if (outbound == null) {
                toast(R.string.warp_not_generated)
                return@setOnPreferenceClickListener true
            }
            val serverId = DataStore.selectedProxy
            if (serverId <= 0 || WarpProfile.isWarp(serverId)) {
                runCheck(row, outbound, 0L)
                return@setOnPreferenceClickListener true
            }
            val server = ProfileManager.getProfile(serverId)?.displayName().orEmpty()
            MobileAlertDialogBuilder(requireContext())
                .setTitle(R.string.warp_check)
                .setItems(
                    arrayOf(getString(R.string.warp_check_direct), getString(R.string.warp_check_behind, server)),
                ) { _, which -> runCheck(row, outbound, if (which == 1) serverId else 0L) }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            true
        }

        // Psiphon: a tunnel of its own, offered as an ordinary SOCKS5 server — the build carries the binary or not.
        val psiphon = pref<Preference>(KEY_PSIPHON)
        psiphon.isVisible = PsiphonTunnel.available(requireContext())
        PsiphonTunnel.running()?.let { psiphon.summary = getString(R.string.psiphon_running, it.region.ifEmpty { getString(R.string.psiphon_region_auto) }, it.port) }
        psiphon.setOnPreferenceClickListener { row ->
            val running = PsiphonTunnel.running()
            val regions = PsiphonTunnel.REGIONS
            val labels = ArrayList<String>(regions.size + 1)
            if (running != null) labels.add(getString(R.string.psiphon_stop))
            regions.forEach { labels.add(if (it.isEmpty()) getString(R.string.psiphon_region_auto) else it) }
            MobileAlertDialogBuilder(requireContext())
                .setTitle(R.string.psiphon_region)
                .setItems(labels.toTypedArray()) { _, which ->
                    if (running != null && which == 0) {
                        PsiphonTunnel.stop()
                        row.summary = getString(R.string.psiphon_sum)
                        return@setItems
                    }
                    startPsiphon(row, regions[which - if (running != null) 1 else 0])
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            true
        }

        // The finder: the stored identity against the seeded ranges, one probe build for the whole list.
        pref<Preference>(KEY_FIND).setOnPreferenceClickListener { row ->
            val outbound = WarpProfile.outbound()
            if (outbound == null) {
                toast(R.string.warp_not_generated)
                return@setOnPreferenceClickListener true
            }
            val masque = WarpFinder.isMasque(outbound)
            MobileAlertDialogBuilder(requireContext())
                .setTitle(R.string.warp_find_ports)
                .setItems(
                    arrayOf(getString(R.string.warp_find_primary), getString(R.string.warp_find_extended)),
                ) { _, which -> findEndpoints(row, outbound, masque, which == 1) }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            true
        }

        pref<Preference>(KEY_PROFILE_CREATE).setOnPreferenceClickListener { button ->
            val modes = arrayOf(WarpClient.TUNNEL_WIREGUARD, WarpClient.MODE_AMNEZIA, WarpClient.TUNNEL_MASQUE)
            MobileAlertDialogBuilder(requireContext())
                .setTitle(R.string.warp_profile_create)
                .setItems(modes.map(WarpClient::modeName).toTypedArray()) { _, which ->
                    createSeparateProfile(modes[which], button)
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
            true
        }
        reloadSeparateProfiles()
    }

    override fun onResume() {
        super.onResume()
        reloadSeparateProfiles()
    }

    private fun reloadSeparateProfiles() {
        if (!isAdded) return
        lifecycleScope.launch {
            val profiles = withContext(Dispatchers.IO) {
                WarpProfiles.all().map { profile ->
                    Triple(profile, WarpClient.modeName(WarpProfiles.mode(profile.outbound)), profile.displayAddress())
                }
            }
            if (!isAdded) return@launch
            val category = pref<PreferenceCategory>(KEY_PROFILES)
            for (index in category.preferenceCount - 1 downTo 0) {
                val key = category.getPreference(index).key
                if (key != KEY_PROFILE_CREATE && key != KEY_CHECK && key != KEY_FIND) {
                    category.removePreference(category.getPreference(index))
                }
            }
            for ((profile, mode, address) in profiles) category.addPreference(Preference(requireContext()).apply {
                key = "warpProfile${profile.id}"
                isPersistent = false
                title = profile.displayName()
                summary = listOf(mode, address).filter(String::isNotBlank).joinToString(" · ")
                setIcon(R.drawable.ic_baseline_vpn_key_24)
                setOnPreferenceClickListener {
                    startActivity(profile.profileSettingsIntent(requireContext(), false))
                    true
                }
            })
        }
    }

    /** Starts the tunnel and adds what it gives as a server of the current subscription. */
    private fun startPsiphon(row: Preference, region: String) {
        row.summary = getString(R.string.psiphon_starting)
        lifecycleScope.launch {
            val result = PsiphonTunnel.start(requireContext(), region)
            if (!isAdded) return@launch
            result.onSuccess { tunnel ->
                val name = "Psiphon · " + tunnel.region.ifEmpty { "AUTO" }
                val saved = withContext(Dispatchers.IO) {
                    ProfileManager.createProfile(GroupRepo.currentId(), Socks().apply {
                        this.name = name
                        server = "127.0.0.1"
                        serverPort = tunnel.port
                        version = 5
                    })
                }
                row.summary = getString(R.string.psiphon_running, tunnel.region.ifEmpty { getString(R.string.psiphon_region_auto) }, tunnel.port)
                toast(R.string.psiphon_added, saved.displayName())
            }.onFailure { error ->
                row.summary = getString(R.string.psiphon_failed, error.readableMessage)
            }
        }
    }

    private fun runCheck(row: Preference, outbound: Outbound, serverId: Long) {
        row.summary = getString(R.string.warp_checking)
        lifecycleScope.launch {
            val check = WarpClient.check(outbound, serverId)
            if (!isAdded) return@launch
            row.summary = if (check.connected) {
                getString(R.string.warp_check_ok, check.latency)
            } else {
                getString(
                    R.string.warp_check_failed,
                    check.error.ifBlank { getString(R.string.warp_check_unsupported) },
                )
            }
        }
    }

    /** One run of the finder; what answered is offered, fastest first, and a pick becomes the WARP server. */
    private fun findEndpoints(row: Preference, outbound: Outbound, masque: Boolean, extended: Boolean) {
        val idle = row.summary
        row.isEnabled = false
        row.summary = getString(R.string.warp_find_progress)
        lifecycleScope.launch {
            val found = try {
                WarpFinder.run(outbound, masque, extended)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logs.w(e)
                emptyList()
            }
            row.summary = idle
            row.isEnabled = true
            if (!isAdded) return@launch
            if (found.isEmpty()) {
                MobileAlertDialogBuilder(requireContext())
                    .setTitle(R.string.warp_find_failed)
                    .setPositiveButton(android.R.string.ok, null)
                    .show()
                return@launch
            }
            MobileAlertDialogBuilder(requireContext())
                .setTitle(getString(R.string.warp_find_found, found.size))
                .setItems(found.map { "${it.host}:${it.port} · ${it.latency} ms" }.toTypedArray()) { _, which ->
                    applyEndpoint(found[which], masque)
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    private fun applyEndpoint(found: WarpFinder.Found, masque: Boolean) {
        val value = "${found.host}:${found.port}"
        setText(if (masque) SettingsRegistry.WARP_MASQUE_EP else SettingsRegistry.WARP_EP, value)
        lifecycleScope.launch {
            WarpProfile.create(GroupRepo.currentId())
            reloadIfEnabled()
            if (isAdded) toast(R.string.warp_find_applied, value)
        }
    }

    private fun createSeparateProfile(mode: String, button: Preference) {
        var packets: Result<List<String>>? = null
        val tunnelType = if (mode == WarpClient.TUNNEL_MASQUE) WarpClient.TUNNEL_MASQUE else WarpClient.TUNNEL_WIREGUARD
        WarpGenerate.generate(
            this, requireContext(), button, tunnelType, R.string.warp_profile_create_failed,
            if (mode == WarpClient.MODE_AMNEZIA) { result -> packets = result } else null,
        ) { identity ->
            if (!isAdded || packets?.isFailure == true) return@generate
            lifecycleScope.launch {
                val saved = withContext(Dispatchers.IO) {
                    val name = WarpProfiles.nextName(WarpProfiles.all().map { it.displayName() })
                    WarpProfiles.save(WarpProfiles.outbound(mode, name, identity, packets?.getOrNull().orEmpty()))
                }
                if (!isAdded) return@launch
                reloadSeparateProfiles()
                toast(R.string.warp_profile_added, saved.displayName())
            }
        }
    }

    /** The fields of the generated mode (dialog_manage_routes.cpp:480-495), saved at once. */
    private fun fill(identity: WarpClient.Identity, masque: Boolean) {
        val addresses = identity.addresses.joinToString("\n")
        if (masque) {
            setText(SettingsRegistry.WARP_MASQUE_PRIVATE_KEY, identity.privateKey)
            setText(SettingsRegistry.WARP_MASQUE_PEER_PUBLIC_KEY, identity.peerPublicKey)
            setText(SettingsRegistry.WARP_MASQUE_EP, identity.endpoint)
            setText(SettingsRegistry.WARP_MASQUE_IFC_ADDRS, addresses)
        } else {
            setText(SettingsRegistry.WARP_PRIVATE_KEY, identity.privateKey)
            setText(SettingsRegistry.WARP_PUBLIC_KEY, identity.peerPublicKey)
            setText(SettingsRegistry.WARP_EP, identity.endpoint)
            setText(SettingsRegistry.WARP_IFC_ADDRS, addresses)
            setText(SettingsRegistry.WARP_RESERVED, identity.reserved.joinToString("\n"))
        }
        // The WARP server in the list follows the identity the generator just wrote, whichever mode it is (WarpProfile).
        lifecycleScope.launch { WarpProfile.create(GroupRepo.currentId()) }
        reloadIfEnabled()
    }

    /** generate_amnezia_packets (dialog_manage_routes.cpp): picking the amnezia mode without packets makes them. */
    private fun generateAmneziaPackets() {
        if (amneziaPending) return
        amneziaPending = true
        validation.refresh()
        lifecycleScope.launch {
            val result = WarpClient.generateCamouflage()
            amneziaPending = false
            packetsGenerated(result)
            if (result.isSuccess && DataStore.warpMode == WarpClient.MODE_AMNEZIA) reloadIfEnabled()
        }
    }

    /** New packets are saved at once; a failure keeps the old ones and is shown on the mode row. */
    private fun packetsGenerated(result: Result<List<String>>) {
        result.onSuccess { DataStore.warpAmneziaPackets = it }
        amneziaError = result.exceptionOrNull()?.readableMessage.orEmpty()
        validation.refresh()
    }

    private fun setText(setting: SettingsRegistry.Setting<*>, value: String) {
        pref<EditTextPreference>(setting.key).text = value
    }

    private fun reloadIfEnabled() {
        if (DataStore.enableWarp) needReload()
    }

    private fun trimmedText(key: String) {
        val preference = pref<EditTextPreference>(key)
        preference.setOnPreferenceChangeListener { _, newValue ->
            val raw = newValue?.toString().orEmpty()
            val value = raw.trim()
            if (value != preference.text) reloadIfEnabled()
            if (value != raw) {
                preference.text = value
                return@setOnPreferenceChangeListener false
            }
            true
        }
    }

    /** One item per line; commas separate items too, as in the desktop's single-line fields. */
    private fun itemList(key: String) {
        val preference = pref<StringListPreference>(key)
        preference.setOnPreferenceChangeListener { _, newValue ->
            val text = newValue?.toString().orEmpty().split('\n', ',').map { it.trim() }.filter { it.isNotEmpty() }
                .joinToString("\n")
            if (text != preference.text) {
                preference.text = text
                reloadIfEnabled()
            }
            false
        }
    }

    /**
     * The row in the list carries the transport and the endpoint it was built with. A preference listener runs before
     * the value is stored, so the rebuild hangs off the store change instead: the row is always built for what is
     * saved, and changing the mode or an endpoint shows up in the list without a restart.
     */
    private val warpWatcher = object : OnPreferenceDataStoreChangeListener {
        override fun onPreferenceDataStoreChanged(store: PreferenceDataStore, key: String) {
            if (key !in REBUILD_KEYS) return
            lifecycleScope.launch {
                // An endpoint only refreshes a row the list already keeps; the mode switch builds it as it used to.
                if (key != SettingsRegistry.WARP_MODE.key && !WarpProfile.exists()) return@launch
                val mode = DataStore.warpMode
                val done = WarpProfile.create(GroupRepo.currentId())
                // Only a mode switch can be missing an identity, and only then is there something to say.
                if (!done && key == SettingsRegistry.WARP_MODE.key) {
                    toast(R.string.warp_identity_missing, WarpClient.modeName(mode))
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        DataStore.configurationStore.registerChangeListener(warpWatcher)
    }

    override fun onStop() {
        DataStore.configurationStore.unregisterChangeListener(warpWatcher)
        super.onStop()
    }

    private companion object {
        const val KEY_WIREGUARD = "warpWireGuard"

        /** Every setting the WARP row of the list is built from: a change of any of them rebuilds it. */
        val REBUILD_KEYS = setOf(
            SettingsRegistry.WARP_MODE.key,
            SettingsRegistry.WARP_EP.key,
            SettingsRegistry.WARP_MASQUE_EP.key,
            SettingsRegistry.WARP_MASQUE_SNI.key,
            SettingsRegistry.WARP_MASQUE_HTTP_MODE.key,
        )
        const val KEY_MASQUE = "warpMasque"
        const val KEY_GENERATE = "warpGenerate"
        const val KEY_PROFILES = "warpProfiles"
        const val KEY_CHECK = "warpCheck"
        const val KEY_FIND = "warpFind"
        const val KEY_PSIPHON = "warpPsiphon"
        const val KEY_PROFILE_CREATE = "warpProfileCreate"
    }
}

/**
 * The Settings › Routing row of the WARP screen, summarised as "On · WireGuard" or "Off"; the summary follows
 * changes made elsewhere on the screen (the route quick switch toggles WARP).
 */
class WarpEntryPreference @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : Preference(context, attrs), OnPreferenceDataStoreChangeListener {

    override fun getSummary(): CharSequence = if (DataStore.enableWarp) {
        context.getString(R.string.warp_state_on, WarpClient.modeName(DataStore.warpMode))
    } else {
        context.getString(R.string.warp_state_off)
    }

    override fun onAttached() {
        super.onAttached()
        DataStore.configurationStore.registerChangeListener(this)
    }

    override fun onDetached() {
        DataStore.configurationStore.unregisterChangeListener(this)
        super.onDetached()
    }

    override fun onPreferenceDataStoreChanged(store: PreferenceDataStore, key: String) {
        if (key == SettingsRegistry.ENABLE_WARP.key || key == SettingsRegistry.WARP_MODE.key) {
            runOnMainDispatcher { notifyChanged() }
        }
    }
}
