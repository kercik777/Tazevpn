package tkm.vitamin.keygen

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import org.json.JSONArray
import org.json.JSONObject
import tkm.vitamin.license.LicenseDates
import tkm.vitamin.license.LicenseKeys
import tkm.vitamin.license.LicensePayload
import tkm.vitamin.license.VerifyResult
import java.security.PrivateKey

/**
 * Everything the tool keeps: the key pair and every key it issued. One copy of it for the three screens —
 * the issue screen, the keys and the history — so they never disagree about what is stored.
 *
 * The pair lives in [EncryptedSharedPreferences] on this device; the history goes with it. A device without a
 * working keystore still works, but only until the app is closed: [storageWorks] says so and the keys screen warns.
 */
object KeyState {

    /** One issued key, as the history and the export keep it. */
    data class Issued(
        val id: String,
        val note: String,
        val device: String,
        /** When the key was issued, epoch milliseconds. */
        val issuedAt: Long,
        /** The key's last day (`yyyy-MM-dd`). */
        val expires: String,
        /** An hour key's deadline, epoch seconds; 0 for a key that works through the whole [expires] day. */
        val expiresAt: Long,
        val key: String,
    ) {
        fun untilText(): String =
            if (expiresAt > 0) LicenseDates.displayDateTime(expiresAt * 1000) else LicenseDates.display(expires)

        fun toJson(): JSONObject = JSONObject()
            .put("id", id)
            .put("note", note)
            .put("device", device)
            .put("issuedAt", issuedAt)
            .put("expires", expires)
            .put("expiresAt", expiresAt)
            .put("key", key)

        companion object {
            fun fromJson(json: JSONObject): Issued? = try {
                val item = Issued(
                    id = json.getString("id"),
                    note = json.optString("note"),
                    device = json.getString("device"),
                    issuedAt = json.getLong("issuedAt"),
                    expires = json.getString("expires"),
                    expiresAt = json.optLong("expiresAt", 0L),
                    key = json.getString("key"),
                )
                if (item.id.isNotEmpty() && item.key.isNotEmpty()) item else null
            } catch (_: Exception) {
                null
            }
        }
    }

    /** What reading an export file ended with. */
    sealed class Import {
        data class Done(val added: Int) : Import()
        object Bad : Import()
        object Mismatch : Import()
    }

    private const val STORE = "keygen"
    private const val KEY_PRIVATE = "private_key"
    private const val KEY_PUBLIC = "public_key"
    private const val KEY_HISTORY = "history"

    var privateKey: PrivateKey? = null
        private set
    var publicKeyBase64 = ""
        private set

    /** Newest first. */
    val history = mutableListOf<Issued>()

    private var loaded = false
    private var store: SharedPreferences? = null

    /** False when the device has no working keystore: the keys then live only until the app is closed. */
    val storageWorks: Boolean get() = store != null

    fun load(context: Context) {
        if (loaded) return
        loaded = true
        store = openStore(context.applicationContext)
        val saved = store ?: return
        val privateBase64 = saved.getString(KEY_PRIVATE, "").orEmpty()
        val publicBase64 = saved.getString(KEY_PUBLIC, "").orEmpty()
        if (privateBase64.isNotEmpty() && publicBase64.isNotEmpty()) {
            runCatching { LicenseKeys.privateKey(Base64.decode(privateBase64, Base64.DEFAULT)) }.getOrNull()?.let {
                privateKey = it
                publicKeyBase64 = publicBase64
            }
        }
        val items = runCatching { JSONArray(saved.getString(KEY_HISTORY, "[]").orEmpty()) }.getOrNull() ?: return
        for (index in 0 until items.length()) {
            runCatching { Issued.fromJson(items.getJSONObject(index)) }.getOrNull()?.let { history += it }
        }
        history.sortByDescending { it.issuedAt }
    }

    private fun openStore(context: Context): SharedPreferences? = try {
        val masterKey = MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
        EncryptedSharedPreferences.create(
            context,
            STORE,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    } catch (_: Exception) {
        null
    }

    private fun saveKeys(privateBase64: String, publicBase64: String) {
        store?.edit()?.putString(KEY_PRIVATE, privateBase64)?.putString(KEY_PUBLIC, publicBase64)?.apply()
    }

    fun saveHistory() {
        val array = JSONArray()
        history.forEach { array.put(it.toJson()) }
        store?.edit()?.putString(KEY_HISTORY, array.toString())?.apply()
    }

    /** A new pair; every key issued with the old one stops working, so the app has to be rebuilt with the new public key. */
    fun generate() {
        val pair = LicenseKeys.generateKeyPair()
        privateKey = pair.private
        publicKeyBase64 = LicenseKeys.publicKeyBase64(pair.public)
        saveKeys(Base64.encodeToString(pair.private.encoded, Base64.NO_WRAP), publicKeyBase64)
    }

    fun deleteKeys() {
        privateKey = null
        publicKeyBase64 = ""
        store?.edit()?.remove(KEY_PRIVATE)?.remove(KEY_PUBLIC)?.apply()
    }

    fun privateKeyBase64(): String =
        privateKey?.let { Base64.encodeToString(it.encoded, Base64.NO_WRAP) }.orEmpty()

    /** The whole state of the tool: the key pair and every key ever issued here. */
    fun exportText(): String = buildString {
        appendLine("[vitamin-keys]")
        appendLine("exported=${LicenseDates.displayDateTime(System.currentTimeMillis())}")
        appendLine("[public]")
        appendLine(publicKeyBase64)
        appendLine("[private]")
        appendLine(privateKeyBase64())
        appendLine("[history]")
        for (item in history) appendLine(item.toJson())
    }

    /** The history of the file is added to the one already here; a key ID is kept once. */
    fun importText(text: String): Import {
        var section = ""
        var public = ""
        var private = ""
        val items = mutableListOf<Issued>()
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("[") && line.endsWith("]")) {
                section = line.lowercase()
                continue
            }
            if (section == "[public]" && public.isEmpty()) public = line
            else if (section == "[private]" && private.isEmpty()) private = line
            else if (section == "[history]" && line.startsWith("{")) {
                runCatching { Issued.fromJson(JSONObject(line)) }.getOrNull()?.let { items += it }
            }
        }
        val key = if (public.isNotEmpty() && private.isNotEmpty()) {
            runCatching { LicenseKeys.privateKey(Base64.decode(private, Base64.DEFAULT)) }.getOrNull()
        } else null
        if (key == null) return Import.Bad
        // The two keys must belong together: a sample signed with one has to verify with the other.
        val today = LicenseDates.today()
        val sample = LicensePayload("VCHECK000", "check", LicenseDates.plusMonths(today, 1), created = today)
        val matches = LicenseKeys.verify(LicenseKeys.sign(sample, key), public, "check") is VerifyResult.Valid
        if (!matches) return Import.Mismatch
        privateKey = key
        publicKeyBase64 = public
        saveKeys(private, public)
        val known = history.mapTo(mutableSetOf()) { it.id }
        val added = items.filter { it.id !in known }
        history.addAll(added)
        history.sortByDescending { it.issuedAt }
        saveHistory()
        return Import.Done(added.size)
    }
}
