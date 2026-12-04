package tkm.vitamin.license

import android.util.Base64
import org.json.JSONObject

/** The signed part of a key. */
data class LicensePayload(
    /** Key ID, unique per issued key. */
    val id: String,
    /** Android ID of the device the key was issued for, lower case. */
    val androidId: String,
    /** Last day the key works (`yyyy-MM-dd`); an hour key names the day of its [expiresAt]. */
    val expires: String,
    /** An hour key: the moment it stops working, epoch seconds. 0 for a key that works through the whole [expires] day. */
    val expiresAt: Long = 0L,
    /** Day the key was issued (`yyyy-MM-dd`). */
    val created: String,
    /** An hour key: the moment it was issued, epoch seconds. 0 for a key that works through a date. */
    val createdAt: Long = 0L,
)

/**
 * Key = `Base64URL(payload) "." Base64URL(signature)`, no padding.
 * The payload is UTF-8 JSON with a fixed field order; the signature covers exactly those bytes.
 */
object LicenseCodec {

    private const val VERSION = 2

    private const val FLAGS = Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP

    fun encode(bytes: ByteArray): String = Base64.encodeToString(bytes, FLAGS)

    /** Accepts the URL-safe and the standard alphabet, with or without padding. */
    fun decode(text: String): ByteArray? {
        val normalized = text.trim().replace('+', '-').replace('/', '_').trimEnd('=')
        if (normalized.isEmpty()) return null
        return try {
            Base64.decode(normalized, FLAGS)
        } catch (_: IllegalArgumentException) {
            null
        }
    }

    fun payloadBytes(payload: LicensePayload): ByteArray = JSONObject().apply {
        put("v", VERSION)
        put("id", payload.id)
        put("aid", payload.androidId)
        put("exp", payload.expires)
        put("at", payload.expiresAt)
        put("iat", payload.created)
        put("iatAt", payload.createdAt)
    }.toString().toByteArray(Charsets.UTF_8)

    fun parsePayload(bytes: ByteArray): LicensePayload? = try {
        val json = JSONObject(String(bytes, Charsets.UTF_8))
        val payload = LicensePayload(
            id = json.getString("id"),
            androidId = json.getString("aid"),
            expires = json.getString("exp"),
            expiresAt = json.getLong("at"),
            created = json.getString("iat"),
            createdAt = json.getLong("iatAt"),
        )
        val wellFormed = json.optInt("v", 0) == VERSION && payload.id.isNotEmpty() && payload.androidId.isNotEmpty() &&
            LicenseDates.isValid(payload.expires) && LicenseDates.isValid(payload.created) &&
            payload.expiresAt >= 0 && payload.createdAt >= 0 &&
            // An hour key names both of its moments, and it is issued before it runs out.
            (payload.expiresAt == 0L || payload.createdAt in 1..payload.expiresAt)
        if (wellFormed) payload else null
    } catch (_: Exception) {
        null
    }
}
