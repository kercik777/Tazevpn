package tkm.vitamin.vpn.activation

import android.content.Context
import android.provider.Settings
import tkm.vitamin.vpn.SagerNet
import tkm.vitamin.vpn.config.AppConfig
import tkm.vitamin.license.LicenseDevice
import tkm.vitamin.license.LicenseKeys
import tkm.vitamin.license.LicensePayload
import tkm.vitamin.license.LicenseTime
import tkm.vitamin.license.Reason
import tkm.vitamin.license.VerifyResult
import java.util.Locale

/** Offline key activation: every check is local, the key is verified against the embedded public key. */
object ActivationManager {

    enum class State { ACTIVE, NOT_ACTIVATED, EXPIRED, INVALID }

    class Status(val state: State, val payload: LicensePayload?, val time: LicenseTime?, val message: String) {
        val isActive: Boolean get() = state == State.ACTIVE
    }

    sealed class ActivationResult {
        data class Activated(val time: LicenseTime) : ActivationResult()
        /** The same key again, or one that would not last longer: nothing is extended. */
        data class AlreadyActive(val time: LicenseTime) : ActivationResult()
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
     * The code that identifies this device for a key: the phone's hardware identity, which does not change when the
     * app is updated, reinstalled or signed with another key. It is what the activation screen shows and what KeyGen
     * signs a key for.
     */
    fun deviceCode(context: Context): String = LicenseDevice.hardwareCode()

    /**
     * The code older builds used: `ANDROID_ID`, or a generated one when the device has none. It is scoped to the
     * app's signing key, so it changes with the key and cannot name a phone for good; keys issued against it are
     * still accepted while it stays the same.
     */
    fun legacyDeviceCode(context: Context): String {
        val androidId = Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
            .orEmpty().trim().lowercase(Locale.US)
        if (androidId.isNotEmpty()) return androidId
        val store = store(context)
        store.deviceCode.takeIf { it.isNotEmpty() }?.let { return it }
        val generated = LicenseKeys.newDeviceCode()
        store.deviceCode = generated
        return generated
    }

    /** Every code this phone answers to, the current one first. */
    fun deviceCodes(context: Context): List<String> =
        listOf(deviceCode(context), legacyDeviceCode(context)).filter { it.isNotEmpty() }.distinct()

    /** A key works until its own deadline, however late it is activated; the time left is what it shows. */
    fun status(context: Context): Status {
        val key = store(context).key
        if (key.isEmpty()) return Status(State.NOT_ACTIVATED, null, null, "")
        return when (val result = LicenseKeys.verify(key, AppConfig.PUBLIC_KEY_BASE64, deviceCodes(context))) {
            is VerifyResult.Valid -> Status(State.ACTIVE, result.payload, result.time, "")
            is VerifyResult.Invalid -> Status(
                if (result.reason == Reason.EXPIRED) State.EXPIRED else State.INVALID,
                null, null, result.message,
            )
        }
    }

    fun isActive(context: Context): Boolean = status(context).isActive

    fun activate(context: Context, key: String): ActivationResult {
        val input = key.trim()
        val verified = LicenseKeys.verify(input, AppConfig.PUBLIC_KEY_BASE64, deviceCodes(context))
        val valid = verified as? VerifyResult.Valid
            ?: return ActivationResult.Failure((verified as VerifyResult.Invalid).message)
        val payload = valid.payload
        val current = status(context)
        val currentPayload = current.payload
        // A new key replaces the old one only when it lasts longer.
        if (current.isActive && currentPayload != null &&
            LicenseKeys.deadlineMillis(payload) <= LicenseKeys.deadlineMillis(currentPayload)
        ) {
            return ActivationResult.AlreadyActive(current.time ?: valid.time)
        }
        store(context).apply {
            this.key = input
            keyId = payload.id
            expiry = payload.expires
        }
        return ActivationResult.Activated(valid.time)
    }
}
