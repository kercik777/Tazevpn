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
        /** The folder this key is filed into; empty for one that is not filed yet. */
        val category: String = "",
        /** A pinned key sits at the top of the list, marked with a star. */
        val pinned: Boolean = false,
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
            .put("category", category)
            .put("pinned", pinned)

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
                    category = json.optString("category", ""),
                    pinned = json.optBoolean("pinned", false),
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
    private const val KEY_FOLDERS = "folders"
    private const val KEY_FOLDER_PINS = "folder_pins"
    private const val KEY_ORDER = "order"

    var privateKey: PrivateKey? = null
        private set
    var publicKeyBase64 = ""
        private set

    /** Newest first. */
    val history = mutableListOf<Issued>()

    /** The folders the keys are filed into, in the order they are shown; never an empty name. */
    val folders = mutableListOf<String>()

    /** The folders pinned to the top of the list, by name. */
    val pinnedFolders = mutableListOf<String>()

    /** The keys in the order they are shown, by id; a key that is not here yet follows by its date. */
    val order = mutableListOf<String>()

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
        val items = runCatching { JSONArray(saved.getString(KEY_HISTORY, "[]").orEmpty()) }.getOrNull() ?: JSONArray()
        for (index in 0 until items.length()) {
            runCatching { Issued.fromJson(items.getJSONObject(index)) }.getOrNull()?.let { history += it }
        }
        history.sortByDescending { it.issuedAt }
        val savedFolders = runCatching { JSONArray(saved.getString(KEY_FOLDERS, "[]").orEmpty()) }.getOrNull()
        if (savedFolders != null) {
            for (index in 0 until savedFolders.length()) {
                addFolder(folders, savedFolders.optString(index, ""))
            }
        }
        // A key can name a folder this list has not kept - a file from another device, or one renamed by hand. The
        // folder is taken as the key spells it, so no key ever loses its place.
        for (item in history) addFolder(folders, item.category)
        for (name in strings(saved, KEY_FOLDER_PINS)) {
            val kept = folders.firstOrNull { it == name } ?: continue
            if (kept !in pinnedFolders) pinnedFolders += kept
        }
        val savedOrder = strings(saved, KEY_ORDER)
        for (id in savedOrder) if (id !in order && history.any { it.id == id }) order += id
        // Keys from the build that knew no order follow by date; the ones pinned back then go on top, as they were.
        val rest = history.filter { it.id !in order }.sortedWith(
            compareByDescending<Issued> { it.pinned }.thenByDescending { it.issuedAt },
        )
        order += rest.map { it.id }
    }

    /** The strings kept under [key], as a JSON array; empty when the list has never been written. */
    private fun strings(prefs: SharedPreferences, key: String): List<String> {
        val array = runCatching { JSONArray(prefs.getString(key, "[]").orEmpty()) }.getOrNull() ?: return emptyList()
        return (0 until array.length()).mapNotNull { array.optString(it, "").takeIf { name -> name.isNotEmpty() } }
    }

    /** Adds a folder once, trimmed and without differing only in case; false when it was already there. */
    private fun addFolder(list: MutableList<String>, raw: String): Boolean {
        val name = raw.trim()
        if (name.isEmpty()) return false
        if (list.any { it.equals(name, ignoreCase = true) }) return false
        list += name
        return true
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
        val names = JSONArray()
        folders.forEach { names.put(it) }
        val pins = JSONArray()
        pinnedFolders.forEach { pins.put(it) }
        val ids = JSONArray()
        order.forEach { ids.put(it) }
        store?.edit()
            ?.putString(KEY_HISTORY, array.toString())
            ?.putString(KEY_FOLDERS, names.toString())
            ?.putString(KEY_FOLDER_PINS, pins.toString())
            ?.putString(KEY_ORDER, ids.toString())
            ?.apply()
    }

    // ------------------------------------------------------------------------------------------------ folders

    /** A new folder; false when the name is empty or already taken (in any case). */
    fun addFolder(raw: String): Boolean = addFolder(folders, raw).also { if (it) saveHistory() }

    /** Renames a folder and every key inside it; false when the name is empty, taken, or the folder is gone. */
    fun renameFolder(from: String, to: String): Boolean {
        val clean = to.trim()
        if (clean.isEmpty() || from !in folders) return false
        if (clean != from && folders.any { it.equals(clean, ignoreCase = true) }) return false
        val index = folders.indexOf(from)
        folders[index] = clean
        val pin = pinnedFolders.indexOf(from)
        if (pin >= 0) pinnedFolders[pin] = clean
        for (position in history.indices) {
            if (history[position].category == from) history[position] = history[position].copy(category = clean)
        }
        saveHistory()
        return true
    }

    /** Removes the folder and every key filed into it; returns how many keys went with it. */
    fun deleteFolder(name: String): Int {
        if (name !in folders) return 0
        folders.remove(name)
        pinnedFolders.removeAll { it == name }
        val doomed = history.filter { it.category == name }
        history.removeAll(doomed)
        for (item in doomed) order.remove(item.id)
        saveHistory()
        return doomed.size
    }

    fun countInFolder(name: String): Int = history.count { it.category == name }

    /** How many keys are not filed into any folder. */
    fun unfoldedCount(): Int = history.count { it.category.isBlank() }

    /** Rewrites one key (its note, folder or pin) in place and keeps the list as it was. */
    fun update(item: Issued): Boolean {
        val index = history.indexOfFirst { it.id == item.id }
        if (index < 0) return false
        history[index] = item
        saveHistory()
        return true
    }

    // ------------------------------------------------------------------------------------------------ order

    /** The keys as they are shown: first the order they were dragged into, then anything not in it yet, by date. */
    fun ordered(): List<Issued> {
        val byId = history.associateBy { it.id }
        val shown = mutableListOf<Issued>()
        for (id in order) byId[id]?.let { shown += it }
        val placed = order.toSet()
        shown += history.filter { it.id !in placed }.sortedByDescending { it.issuedAt }
        return shown
    }

    /** Files a freshly issued key at the top of the list. */
    fun addIssued(item: Issued) {
        history.add(0, item)
        order.remove(item.id)
        order.add(0, item.id)
        saveHistory()
    }

    fun remove(id: String) {
        history.removeAll { it.id == id }
        order.remove(id)
        saveHistory()
    }

    fun clearHistory() {
        history.clear()
        order.clear()
        saveHistory()
    }

    /** Pins a key or lets it go: a pinned one moves to the top and is marked with a star. */
    fun pinKey(id: String, pinned: Boolean): Boolean {
        val index = history.indexOfFirst { it.id == id }
        if (index < 0) return false
        history[index] = history[index].copy(pinned = pinned)
        if (pinned) {
            order.remove(id)
            order.add(0, id)
        }
        saveHistory()
        return true
    }

    /**
     * Remembers the order the keys were dragged into. Only the keys on show are passed in: the ones hidden behind a
     * search or a folder keep the places they had, so moving a key never reshuffles the rest.
     */
    fun reorderKeys(shown: List<String>) {
        if (shown.isEmpty()) return
        val known = order.toSet()
        for (item in history) if (item.id !in known) order += item.id
        val onShow = shown.toSet()
        val slots = order.indices.filter { order[it] in onShow }
        if (slots.size != shown.size) return
        slots.forEachIndexed { index, slot -> order[slot] = shown[index] }
        saveHistory()
    }

    /** Remember the order the folders were dragged into. */
    fun reorderFolders(shown: List<String>) {
        if (shown.size != folders.size || shown.toSet() != folders.toSet()) return
        folders.clear()
        folders.addAll(shown)
        saveHistory()
    }

    /** Pins a folder or lets it go: a pinned one moves to the front of the list and is marked with a star. */
    fun setFolderPinned(name: String, pinned: Boolean): Boolean {
        if (name !in folders) return false
        pinnedFolders.removeAll { it == name }
        if (pinned) {
            pinnedFolders.add(0, name)
            folders.remove(name)
            folders.add(0, name)
        }
        saveHistory()
        return true
    }

    fun isFolderPinned(name: String): Boolean = pinnedFolders.any { it == name }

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
        appendLine("[folders]")
        for (name in folders) appendLine(name)
        appendLine("[history]")
        for (item in history) appendLine(item.toJson())
    }

    /** The history of the file is added to the one already here; a key ID is kept once. */
    fun importText(text: String): Import {
        var section = ""
        var public = ""
        var private = ""
        val items = mutableListOf<Issued>()
        val importedFolders = mutableListOf<String>()
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("[") && line.endsWith("]")) {
                section = line.lowercase()
                continue
            }
            if (section == "[public]" && public.isEmpty()) public = line
            else if (section == "[private]" && private.isEmpty()) private = line
            else if (section == "[folders]") addFolder(importedFolders, line)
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
        val matches = LicenseKeys.verify(LicenseKeys.sign(sample, key), public, listOf("check")) is VerifyResult.Valid
        if (!matches) return Import.Mismatch
        privateKey = key
        publicKeyBase64 = public
        saveKeys(private, public)
        for (name in importedFolders) addFolder(folders, name)
        for (item in items) addFolder(folders, item.category)
        val known = history.mapTo(mutableSetOf()) { it.id }
        val added = items.filter { it.id !in known }
        history.addAll(added)
        history.sortByDescending { it.issuedAt }
        for (item in added) if (item.id !in order) order += item.id
        saveHistory()
        return Import.Done(added.size)
    }
}
