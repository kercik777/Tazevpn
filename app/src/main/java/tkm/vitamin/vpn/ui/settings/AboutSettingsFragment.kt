package tkm.vitamin.vpn.ui.settings

import androidx.preference.Preference
import tkm.vitamin.vpn.R
import tkm.vitamin.vpn.SagerNet
import tkm.vitamin.vpn.ui.DeveloperContactsSheet

/** The version in use. The key's time left has its card on the home screen. */
class AboutSettingsFragment : SettingsScreenFragment(R.xml.settings_about) {
    override fun bind() {
        pref<Preference>("aboutVersion").apply {
            summary = SagerNet.appVersionNameForDisplay
        }
        // The same tiles the activation screen shows, for whoever already has a key.
        pref<Preference>("aboutSupport").setOnPreferenceClickListener {
            DeveloperContactsSheet.show(requireContext())
            true
        }
    }
}
