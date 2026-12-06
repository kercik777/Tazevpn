package tkm.vitamin.vpn.ui.profile

import androidx.preference.PreferenceFragmentCompat
import tkm.vitamin.vpn.R
import tkm.vitamin.vpn.outbound.types.Juicity

class JuicitySettingsActivity : BindingSettingsActivity<Juicity>() {

    override fun createEntity() = Juicity()
    override val preferencesResource = R.xml.juicity_preferences

    init {
        pbm.text("name")
        pbm.text("server")
        pbm.int("serverPort")
        pbm.text("uuid")
        pbm.text("password")
        pbm.text("pinned_certchain_sha256")
        TlsBlock.bind(pbm)
    }

    override fun Juicity.serialize() {
        pbm.fromCacheAll(this)
        pinned_certchain_sha256 = pinned_certchain_sha256.trim()
    }

    override fun PreferenceFragmentCompat.onPreferencesCreated() {
        portInput("serverPort")
        passwordSummary("password")
        TlsBlock.setup(this, mustTls = true)
    }

}
