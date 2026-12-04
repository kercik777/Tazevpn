package tkm.vitamin.vpn.ui.settings

import androidx.preference.Preference
import tkm.vitamin.license.LicenseKeys
import tkm.vitamin.vpn.R
import tkm.vitamin.vpn.SagerNet
import tkm.vitamin.vpn.activation.ActivationActivity
import tkm.vitamin.vpn.activation.ActivationManager
import tkm.vitamin.vpn.ui.LicenseKeyDialog

/**
 * The version in use and the time left of the key. The key used to have a card above the home screen; it lives here
 * now: a row that says how long the key lasts and opens the screen that replaces it.
 */
class AboutSettingsFragment : SettingsScreenFragment(R.xml.settings_about) {
    override fun bind() {
        pref<Preference>("aboutVersion").apply {
            summary = SagerNet.appVersionNameForDisplay
        }
        pref<Preference>("aboutKey").setOnPreferenceClickListener {
            val activity = activity ?: return@setOnPreferenceClickListener false
            val status = ActivationManager.status(activity)
            val time = status.time
            if (time == null) {
                activity.startActivity(ActivationActivity.renewIntent(activity))
            } else {
                // A new key replaces the old one rather than adding to it: say so before it is entered.
                val until = status.payload?.let { LicenseKeys.deadlineText(it) }.orEmpty()
                LicenseKeyDialog.show(activity, time.text, until) {
                    activity.startActivity(ActivationActivity.renewIntent(activity))
                }
            }
            true
        }
    }

    override fun onResume() {
        super.onResume()
        val time = ActivationManager.status(requireContext()).time
        pref<Preference>("aboutKey").summary = time?.text ?: getString(R.string.license_activate_key)
    }
}
