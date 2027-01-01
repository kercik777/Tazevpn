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
enum class Reason { NOT_CONFIGURED, FORMAT, SIGNATURE, DEVICE, EXPIRED }

sealed class VerifyResult {
    data class Valid(val payload: LicensePayload, val time: LicenseTime) : VerifyResult()
    data class Invalid(val reason: Reason, val message: String) : VerifyResult()
}

/** ECDSA P-256 with SHA-256, the standard Java/Kotlin providers. */
object LicenseKeys {

    const val ALGORITHM = "SHA256withECDSA"
    const val CURVE = "secp256r1"

    private const val DAY_MS = 86_400_000L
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

    /** The moment the key was issued: its own for an hour key, the start of its issue day otherwise. */
    fun issuedMillis(payload: LicensePayload): Long =
        if (payload.expiresAt > 0) payload.createdAt * 1000 else LicenseDates.startOfDay(payload.created)

    /** The moment the key stops working: its own for an hour key, the end of its last day otherwise. */
    fun deadlineMillis(payload: LicensePayload): Long =
        if (payload.expiresAt > 0) payload.expiresAt * 1000 else LicenseDates.endOfDay(payload.expires)

    /** The whole lifetime of the key, in milliseconds. */
    fun totalMillis(payload: LicensePayload): Long =
        (deadlineMillis(payload) - issuedMillis(payload)).coerceAtLeast(1L)

    fun timeLeft(payload: LicensePayload, nowMillis: Long = System.currentTimeMillis()): LicenseTime {
        val left = (deadlineMillis(payload) - nowMillis).coerceAtLeast(0L)
        return if (payload.expiresAt > 0) {
            LicenseTime(true, left, (left / DAY_MS).toInt(), LicenseDates.durationText(left))
        } else {
            val days = LicenseDates.daysBetween(LicenseDates.dateOf(nowMillis), payload.expires).coerceAtLeast(0)
            LicenseTime(false, left, days, "$days ${LicenseDates.daysWord(days)}")
        }
    }

    /** The last moment of the key as text: `dd.MM.yyyy` or, for an hour key, `dd.MM.yyyy HH:mm`. */
    fun deadlineText(payload: LicensePayload): String =
        if (payload.expiresAt > 0) LicenseDates.displayDateTime(payload.expiresAt * 1000) else LicenseDates.display(payload.expires)

    /**
     * Checks the key against [publicKeyBase64], the codes that name this device and the current time.
     * A key works until its deadline whenever it is activated: it has no activation period of its own.
     *
     * [deviceCodes] holds every code this phone answers to: [LicenseDevice.hardwareCode] first, and the older
     * `ANDROID_ID` code after it, so that keys issued before the change keep working while the signing key stays the
     * same.
     */
    fun verify(
        key: String,
        publicKeyBase64: String,
        deviceCodes: Collection<String>,
        nowMillis: Long = System.currentTimeMillis(),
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
        val device = deviceCodes.firstOrNull { payload.androidId.equals(it.trim(), ignoreCase = true) }
        if (device == null) {
            return VerifyResult.Invalid(
                Reason.DEVICE,
                "Ключ выдан для другого устройства. Код устройства меняется, если приложение переустановлено из сборки с другой подписью, — для этого телефона нужен ключ на его нынешний код.",
            )
        }
        if (deadlineMillis(payload) - nowMillis <= 0L) {
            return VerifyResult.Invalid(Reason.EXPIRED, "Срок действия ключа истёк (${deadlineText(payload)})")
        }
        return VerifyResult.Valid(payload, timeLeft(payload, nowMillis))
    }
}
