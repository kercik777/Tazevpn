package moe.matsuri.nb4a

import android.content.Context
import tkm.vitamin.vpn.R
import tkm.vitamin.vpn.ktx.app
import tkm.vitamin.vpn.ktx.getColorAttr

// Settings for all protocols
object Protocols {

    // Display

    @Suppress("UNUSED_PARAMETER")
    fun Context.getProtocolColor(type: String): Int {
        return getColorAttr(R.attr.accentOrTextSecondary)
    }

    // Test

    fun genFriendlyMsg(msg: String): String {
        val msgL = msg.lowercase()
        return when {
            msgL.contains("timeout") || msgL.contains("deadline") -> {
                app.getString(R.string.connection_test_timeout_error)
            }

            msgL.contains("refused") || msgL.contains("closed pipe") -> {
                app.getString(R.string.connection_test_refused)
            }

            else -> msg
        }
    }

}
