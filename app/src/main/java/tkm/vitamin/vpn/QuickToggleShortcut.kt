package tkm.vitamin.vpn

import android.app.Activity
import android.content.Intent
import android.content.pm.ShortcutManager
import android.os.Build
import android.os.Bundle
import androidx.core.content.getSystemService
import androidx.core.content.pm.ShortcutInfoCompat
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.graphics.drawable.IconCompat
import tkm.vitamin.vpn.aidl.ISagerNetService
import tkm.vitamin.vpn.bg.BaseService
import tkm.vitamin.vpn.bg.SagerConnection
import tkm.vitamin.vpn.database.DataStore
import tkm.vitamin.vpn.utils.ShortcutAuthorization

/**
 * The launcher shortcut that stops the tunnel when the chosen profile runs, or starts it otherwise; a shortcut made for
 * one profile ("profile" extra) selects that profile first. It also answers ACTION_CREATE_SHORTCUT, which is how a
 * launcher pins it by hand.
 */
@Suppress("DEPRECATION")
class QuickToggleShortcut : Activity(), SagerConnection.Callback {
    private val connection = SagerConnection(SagerConnection.CONNECTION_ID_SHORTCUT)
    private var profileId = -1L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ShortcutAuthorization.run(this, intent) {
            if (intent.action == Intent.ACTION_CREATE_SHORTCUT) {
                setResult(
                    RESULT_OK, ShortcutManagerCompat.createShortcutResultIntent(
                        this,
                        ShortcutInfoCompat.Builder(this, "toggle")
                            .setIntent(
                                Intent(this, QuickToggleShortcut::class.java).setAction(Intent.ACTION_MAIN)
                                    .let { ShortcutAuthorization.sign(this, it) },
                            )
                            .setIcon(IconCompat.createWithResource(this, R.drawable.ic_qu_shadowsocks_launcher))
                            .setShortLabel(getString(R.string.quick_toggle))
                            .build(),
                    ),
                )
                finish()
            } else {
                profileId = intent.getLongExtra("profile", -1L)
                connection.connect(this, this)
                if (Build.VERSION.SDK_INT >= 25) {
                    getSystemService<ShortcutManager>()!!.reportShortcutUsed(if (profileId >= 0) "shortcut-profile-$profileId" else "toggle")
                }
            }
        }
    }

    override fun onServiceConnected(service: ISagerNetService) {
        val state = BaseService.State.values()[service.state]
        when {
            state.canStop -> {
                if (profileId == DataStore.selectedProxy || profileId == -1L) {
                    SagerNet.stopService()
                } else {
                    DataStore.selectedProxy = profileId
                    SagerNet.reloadService()
                }
            }

            state == BaseService.State.Stopped -> {
                if (profileId >= 0L) DataStore.selectedProxy = profileId
                SagerNet.startService()
            }
        }
        finish()
    }

    override fun stateChanged(state: BaseService.State, profileName: String?, msg: String?) {}

    override fun onDestroy() {
        connection.disconnect(this)
        super.onDestroy()
    }
}
