package tkm.vitamin.vpn.ui.settings

import androidx.preference.Preference
import tkm.vitamin.vpn.R
import tkm.vitamin.vpn.SagerNet

/** The version in use. The key's time left has its card on the home screen. */
class AboutSettingsFragment : SettingsScreenFragment(R.xml.settings_about) {
    override fun bind() {
        pref<Preference>("aboutVersion").apply {
            summary = SagerNet.appVersionNameForDisplay
        }
    }
}
