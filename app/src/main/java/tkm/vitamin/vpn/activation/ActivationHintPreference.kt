package tkm.vitamin.vpn.activation

import android.content.Context

/** Persists the first-install copy-code hint; cleared with app data and on uninstall. */
internal object ActivationHintPreference {
    private const val PREFS = "activation_hint"
    private const val KEY_SHOWN = "copy_code_hint_shown"

    fun wasShown(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_SHOWN, false)

    fun markShown(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_SHOWN, true).apply()
    }
}
