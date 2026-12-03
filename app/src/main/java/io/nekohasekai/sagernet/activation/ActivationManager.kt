package tkm.vitamin.vpn.activation

import android.content.Context
import android.provider.Settings
import tkm.vitamin.vpn.SagerNet
import tkm.vitamin.vpn.config.AppConfig
import tkm.vitamin.license.LicenseKeys
import tkm.vitamin.license.LicensePayload
import tkm.vitamin.license.Reason
import tkm.vitamin.license.VerifyResult
import java.util.Locale

/** Offline key activation: every check is local, the key is verified against the embedded public key. */
object ActivationManager {

    enum class State { ACTIVE, NOT_ACTIVATED, EXPIRED, INVALID }

    class Status(val state: State, val payload: LicensePayload?, val daysLeft: Int, val message: String) {
        val isActive: Boolean get() = state == State.ACTIVE
    }

    sealed class ActivationResult {
        data class Activated(val daysLeft: Int) : ActivationResult()
        /** The same key again, or one that would not last longer: nothing is extended. */
        data class AlreadyActive(val daysLeft: Int) : ActivationResult()
        data class Failure(val message: String) : ActivationResult()
    }

    private val lock = Any()
    private var cached: ActivationStore? = null

    /**
     * The store of this process. The :bg process never keeps one: the main process may have activated since it
     * last read, and SharedPreferences do not see another process's writes.
     */
    internal fun store(context: Context): ActivationStore {
        val application = context.applicationContext
        if (application is SagerNet && application.isBgProcess) return ActivationStore(application)
        return cached ?: synchronized(lock) { cached ?: ActivationStore(application).also { cached = it } }
    }

    /**
     * The code that identifies this device for a key: its Android ID, or a generated one when the device has none.
     * It is what the activation screen shows and what KeyGen signs a key for.
     */
    fun deviceCode(context: Context): String {
        val androidId = Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
            .orEmpty().trim().lowercase(Locale.US)
        if (androidId.isNotEmpty()) return androidId
        val store = store(context)
        store.deviceCode.takeIf { it.isNotEmpty() }?.let { return it }
        val generated = LicenseKeys.newDeviceCode()
        store.deviceCode = generated
        return generated
    }

    fun status(context: Context): Status {
        val key = store(context).key
        if (key.isEmpty()) return Status(State.NOT_ACTIVATED, null, 0, "")
        val result = LicenseKeys.verify(key, AppConfig.PUBLIC_KEY_BASE64, deviceCode(context), checkActivateBy = false)
        return when (result) {
            is VerifyResult.Valid -> Status(State.ACTIVE, result.payload, result.daysLeft, "")
            is VerifyResult.Invalid -> Status(
                if (result.reason == Reason.EXPIRED) State.EXPIRED else State.INVALID,
                null, 0, result.message,
            )
        }
    }

    fun isActive(context: Context): Boolean = status(context).isActive

    fun activate(context: Context, key: String): ActivationResult {
        val input = key.trim()
        val result = LicenseKeys.verify(input, AppConfig.PUBLIC_KEY_BASE64, deviceCode(context), checkActivateBy = true)
        if (result is VerifyResult.Invalid) return ActivationResult.Failure(result.message)
        val payload = (result as VerifyResult.Valid).payload
        val current = status(context)
        if (current.isActive && current.payload != null && payload.expires <= current.payload.expires) {
            return ActivationResult.AlreadyActive(current.daysLeft)
        }
        store(context).apply {
            this.key = input
            keyId = payload.id
            expiry = payload.expires
        }
        return ActivationResult.Activated(result.daysLeft)
    }
}
