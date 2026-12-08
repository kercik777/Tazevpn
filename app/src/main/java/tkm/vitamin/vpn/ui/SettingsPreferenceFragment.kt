package tkm.vitamin.vpn.ui

import android.os.Bundle
import android.view.View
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

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceManager.preferenceDataStore = DataStore.configurationStore
        addPreferencesFromResource(if (advanced) R.xml.global_preferences else R.xml.qmobile_settings)
        findPreference<Preference>("qmobileLogs")?.setOnPreferenceClickListener {
            (activity as? MainActivity)?.displayFragment(LogcatFragment())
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

    private companion object {
        const val KEY_BACKUP = "settingsBackup"
        const val KEY_RESET_SETTINGS = "resetSettings"
    }
}

class AdvancedSettingsPreferenceFragment : SettingsPreferenceFragment(true)
