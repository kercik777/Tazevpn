package tkm.vitamin.vpn.activation

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import tkm.vitamin.vpn.ktx.Logs

/** Key ID, expiry and the latest time the app has seen, in EncryptedSharedPreferences. */
internal class ActivationStore(context: Context) {

    private val preferences: SharedPreferences = try {
        val masterKey = MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        EncryptedSharedPreferences.create(
            context,
            FILE,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    } catch (e: Exception) {
        // The key is checked against its signature on every use, so a device without a working keystore still works.
        Logs.w("Encrypted preferences are unavailable; using plain ones", e)
        context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
    }

    /** The whole key, so that every check verifies the signature again. */
    var key: String
        get() = preferences.getString(KEY, "").orEmpty()
        set(value) = preferences.edit().putString(KEY, value).apply()

    var keyId: String
        get() = preferences.getString(KEY_ID, "").orEmpty()
        set(value) = preferences.edit().putString(KEY_ID, value).apply()

    /** `yyyy-MM-dd`. */
    var expiry: String
        get() = preferences.getString(EXPIRY, "").orEmpty()
        set(value) = preferences.edit().putString(EXPIRY, value).apply()

    /** The generated code of a device without an Android ID. */
    var deviceCode: String
        get() = preferences.getString(DEVICE_CODE, "").orEmpty()
        set(value) = preferences.edit().putString(DEVICE_CODE, value).apply()

    /** The latest wall-clock time the app has seen; a clock behind it is not trusted. */
    var maxSeenTime: Long
        get() = preferences.getLong(MAX_SEEN_TIME, 0L)
        set(value) = preferences.edit().putLong(MAX_SEEN_TIME, value).apply()

    private companion object {
        const val FILE = "activation"
        const val KEY = "key"
        const val KEY_ID = "key_id"
        const val EXPIRY = "expiry"
        const val MAX_SEEN_TIME = "max_seen_time"
        const val DEVICE_CODE = "device_code"
    }
}
