package tkm.vitamin.vpn.appwidget

import android.app.Activity
import android.os.Bundle
import tkm.vitamin.vpn.SagerNet
import tkm.vitamin.vpn.aidl.ISagerNetService
import tkm.vitamin.vpn.bg.BaseService
import tkm.vitamin.vpn.bg.SagerConnection

/**
 * The status widget's power button and nothing else. A widget tap may start an activity, and only an activity can
 * raise the system VPN consent on a first run, so the toggle lives here: not exported, no shortcut intent filter, and
 * no way in from outside the app.
 */
class WidgetToggleActivity : Activity(), SagerConnection.Callback {

    private val connection = SagerConnection(SagerConnection.CONNECTION_ID_SHORTCUT)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        connection.connect(this, this)
    }

    override fun onServiceConnected(service: ISagerNetService) {
        if (BaseService.State.values()[service.state].canStop) SagerNet.stopService() else SagerNet.startService()
        finish()
    }

    override fun stateChanged(state: BaseService.State, profileName: String?, msg: String?) {}

    override fun onDestroy() {
        connection.disconnect(this)
        super.onDestroy()
    }
}
