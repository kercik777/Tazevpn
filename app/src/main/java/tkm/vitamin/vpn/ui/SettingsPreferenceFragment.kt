package tkm.vitamin.vpn.ui

import android.os.Bundle
import android.view.View
import androidx.core.content.ContextCompat
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import tkm.vitamin.vpn.R
import tkm.vitamin.vpn.database.DataStore
import tkm.vitamin.vpn.ktx.FixedLinearLayoutManager
import tkm.vitamin.vpn.ktx.confirmAction
import tkm.vitamin.vpn.ktx.triggerFullRestart

/**
 * The settings root: one entry per sub-screen (tkm.vitamin.vpn.ui.settings, opened by [SettingsFragment]),
 * the backup screen and the reset action.
 */
open class SettingsPreferenceFragment(private val advanced: Boolean = false) : PreferenceFragmentCompat() {

    override fun onCreateAnimator(transit: Int, enter: Boolean, nextAnim: Int): android.animation.Animator? =
        MobileScreenMotion.create(this, nextAnim)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        listView.layoutManager = FixedLinearLayoutManager(listView)
        tkm.vitamin.vpn.ui.MobileSettingsStyle.apply(this, view)
    }

    /** The Logs entry of the root screen, kept while it is off the screen: the secret password puts it back. */
    private var logsEntry: Preference? = null

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceManager.preferenceDataStore = DataStore.configurationStore
        addPreferencesFromResource(if (advanced) R.xml.global_preferences else R.xml.qmobile_settings)
        findPreference<Preference>(KEY_LOGS)?.let { logs ->
            logs.setOnPreferenceClickListener {
                (activity as? MainActivity)?.displayFragment(LogcatFragment())
                true
            }
            logsEntry = logs
            // Off the screen until the password is entered on the title of this screen: a stranger to the app sees a
            // settings screen with nothing about logs on it.
            if (!DataStore.settingsLogsUnlocked) preferenceScreen.removePreference(logs)
        }

        // The update screen is the one the home screen's menu opens: the same installed version, the same places.
        findPreference<Preference>(KEY_UPDATES)?.setOnPreferenceClickListener {
            UpdatesSheet.show(this)
            true
        }

        // A user who already has a key still needs a way to write to the developer: the tiles of the activation
        // screen, in a dialog.
        findPreference<Preference>("qmobileSupport")?.setOnPreferenceClickListener {
            DeveloperContactsSheet.show(requireContext())
            true
        }

        // Backup lives on the tools screen. The advanced settings still list it, the simple ones no longer do.
        findPreference<Preference>(KEY_BACKUP)?.setOnPreferenceClickListener {
            (activity as? MainActivity)?.displayFragmentWithId(R.id.nav_tools)
            true
        }
    }

    /**
     * The password was entered: the entry takes its place in the list, in the order it was inflated with, and its
     * click is the one set above.
     */
    internal fun showLogsEntry() {
        val screen = preferenceScreen ?: return
        val entry = logsEntry ?: return
        if (findPreference<Preference>(KEY_LOGS) != null) return
        // MobileSettingsStyle has already styled this screen; the row carries what it would have given it.
        entry.icon = ContextCompat.getDrawable(requireContext(), R.drawable.ic_mobile_logs)
        entry.isIconSpaceReserved = true
        entry.isSingleLineTitle = false
        screen.addPreference(entry)
    }

    private companion object {
        const val KEY_LOGS = "qmobileLogs"
        const val KEY_UPDATES = "qmobileUpdate"
        const val KEY_BACKUP = "settingsBackup"
        const val KEY_RESET_SETTINGS = "resetSettings"
    }
}

class AdvancedSettingsPreferenceFragment : SettingsPreferenceFragment(true)
