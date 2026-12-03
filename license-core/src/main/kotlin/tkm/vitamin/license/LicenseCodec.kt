package tkm.vitamin.license

import android.util.Base64
import org.json.JSONObject

/** The signed part of a key. */
data class LicensePayload(
    /** Key ID, unique per issued key. */
    val id: String,
    /** Android ID of the device the key was issued for, lower case. */
    val androidId: String,
    /** Last day the key works (`yyyy-MM-dd`). */
    val expires: String,
    /** Last day the key can be activated for the first time (`yyyy-MM-dd`). */
    val activateBy: String,
    /** Day the key was issued (`yyyy-MM-dd`). */
    val created: String,
)

/**
 * Key = `Base64URL(payload) "." Base64URL(signature)`, no padding.
 * The payload is UTF-8 JSON with a fixed field order; the signature covers exactly those bytes.
 */
object LicenseCodec {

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
        put("v", 1)
        put("id", payload.id)
        put("aid", payload.androidId)
        put("exp", payload.expires)
        put("act", payload.activateBy)
        put("iat", payload.created)
    }.toString().toByteArray(Charsets.UTF_8)

    fun parsePayload(bytes: ByteArray): LicensePayload? = try {
        val json = JSONObject(String(bytes, Charsets.UTF_8))
        val payload = LicensePayload(
            id = json.getString("id"),
            androidId = json.getString("aid"),
            expires = json.getString("exp"),
            activateBy = json.getString("act"),
            created = json.getString("iat"),
        )
        val wellFormed = json.optInt("v", 1) == 1 && payload.id.isNotEmpty() && payload.androidId.isNotEmpty() &&
            LicenseDates.isValid(payload.expires) && LicenseDates.isValid(payload.activateBy) &&
            LicenseDates.isValid(payload.created)
        if (wellFormed) payload else null
    } catch (_: Exception) {
        null
    }
}
