package tkm.vitamin.license

import android.util.Base64
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.PublicKey
import java.security.SecureRandom
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec

/** Why a key was rejected. */
enum class Reason { NOT_CONFIGURED, FORMAT, SIGNATURE, DEVICE, ACTIVATE_BY, EXPIRED }

sealed class VerifyResult {
    /** [daysLeft] counts the days from today to the expiry date; 0 on the last day. */
    data class Valid(val payload: LicensePayload, val daysLeft: Int) : VerifyResult()
    data class Invalid(val reason: Reason, val message: String) : VerifyResult()
}

/** ECDSA P-256 with SHA-256, the standard Java/Kotlin providers. */
object LicenseKeys {

    const val ALGORITHM = "SHA256withECDSA"
    const val CURVE = "secp256r1"

    private const val ID_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789"
    private val random = SecureRandom()

    fun generateKeyPair(): KeyPair = KeyPairGenerator.getInstance("EC").apply {
        initialize(ECGenParameterSpec(CURVE))
    }.generateKeyPair()

    /** A new key ID; the alphabet leaves out characters that are easy to confuse. */
    fun newKeyId(): String = buildString(9) {
        append('V')
        repeat(8) { append(ID_ALPHABET[random.nextInt(ID_ALPHABET.length)]) }
    }

    /** A random code for a device whose Android ID is missing: 16 hex characters. */
    fun newDeviceCode(): String = buildString(16) {
        repeat(16) { append("0123456789abcdef"[random.nextInt(16)]) }
    }

    fun privateKey(pkcs8: ByteArray): PrivateKey =
        KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(pkcs8))

    /** The public key as Base64 (X.509 SubjectPublicKeyInfo), the form `PUBLIC_KEY_BASE64` holds. */
    fun publicKeyBase64(key: PublicKey): String = Base64.encodeToString(key.encoded, Base64.NO_WRAP)

    fun publicKey(base64: String): PublicKey? {
        val bytes = try {
            Base64.decode(base64.filterNot { it.isWhitespace() }, Base64.DEFAULT)
        } catch (_: IllegalArgumentException) {
            return null
        }
        return try {
            KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(bytes))
        } catch (_: Exception) {
            null
        }
    }

    fun sign(payload: LicensePayload, privateKey: PrivateKey): String {
        val bytes = LicenseCodec.payloadBytes(payload)
        val signature = Signature.getInstance(ALGORITHM).run {
            initSign(privateKey)
            update(bytes)
            sign()
        }
        return LicenseCodec.encode(bytes) + "." + LicenseCodec.encode(signature)
    }

    /**
     * Checks the key against [publicKeyBase64], the device's [androidId] and [today].
     * [checkActivateBy] is true when the key is being entered; a stored key only has to be valid and unexpired.
     */
    fun verify(
        key: String,
        publicKeyBase64: String,
        androidId: String,
        today: String = LicenseDates.today(),
        checkActivateBy: Boolean = true,
    ): VerifyResult {
        val publicKey = publicKey(publicKeyBase64)
            ?: return VerifyResult.Invalid(Reason.NOT_CONFIGURED, "Приложение не настроено: в конфигурации нет публичного ключа")
        val parts = key.trim().split('.')
        if (parts.size != 2) return VerifyResult.Invalid(Reason.FORMAT, "Неверный формат ключа")
        val payloadBytes = LicenseCodec.decode(parts[0]) ?: return VerifyResult.Invalid(Reason.FORMAT, "Неверный формат ключа")
        val signature = LicenseCodec.decode(parts[1]) ?: return VerifyResult.Invalid(Reason.FORMAT, "Неверный формат ключа")
        val payload = LicenseCodec.parsePayload(payloadBytes) ?: return VerifyResult.Invalid(Reason.FORMAT, "Неверный формат ключа")
        val signed = try {
            Signature.getInstance(ALGORITHM).run {
                initVerify(publicKey)
                update(payloadBytes)
                verify(signature)
            }
        } catch (_: Exception) {
            false
        }
        if (!signed) return VerifyResult.Invalid(Reason.SIGNATURE, "Подпись ключа недействительна")
        if (!payload.androidId.equals(androidId.trim(), ignoreCase = true)) {
            return VerifyResult.Invalid(Reason.DEVICE, "Ключ выдан для другого устройства")
        }
        if (checkActivateBy && today > payload.activateBy) {
            return VerifyResult.Invalid(Reason.ACTIVATE_BY, "Срок активации ключа истёк (до ${LicenseDates.display(payload.activateBy)})")
        }
        if (today > payload.expires) {
            return VerifyResult.Invalid(Reason.EXPIRED, "Срок действия ключа истёк (${LicenseDates.display(payload.expires)})")
        }
        return VerifyResult.Valid(payload, LicenseDates.daysBetween(today, payload.expires))
    }
}
