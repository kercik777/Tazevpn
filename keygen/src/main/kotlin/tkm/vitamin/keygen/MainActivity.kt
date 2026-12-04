package tkm.vitamin.keygen

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.SharedPreferences
import android.graphics.Typeface
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.Base64
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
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
 * Generates the ECDSA key pair and issues activation keys for the app.
 *
 * The public key goes into AppConfig.PUBLIC_KEY_BASE64 of the app (button "Скопировать публичный ключ"); the private
 * key is what signs every key issued here, so it never leaves this device except through the explicit export.
 * Everything, the key pair and the history of issued keys, can be saved to a file and loaded back.
 */
class MainActivity : AppCompatActivity() {

    /** A ready-made term: hours count from the current time, months from today's date. */
    private enum class Preset(@StringRes val label: Int, val hours: Int = 0, val months: Int = 0) {
        HOUR_1(R.string.preset_1h, hours = 1),
        HOUR_3(R.string.preset_3h, hours = 3),
        HOUR_6(R.string.preset_6h, hours = 6),
        HOUR_9(R.string.preset_9h, hours = 9),
        MONTH_1(R.string.preset_1m, months = 1),
        MONTH_2(R.string.preset_2m, months = 2),
        MONTH_3(R.string.preset_3m, months = 3),
        MONTH_6(R.string.preset_6m, months = 6),
        YEAR_1(R.string.preset_1y, months = 12),
    }

    /** One issued key, as the history and the export keep it. */
    private data class Issued(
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

    private var privateKey: PrivateKey? = null
    private var publicKeyBase64 = ""
    private val history = mutableListOf<Issued>()
    private var preset: Preset? = Preset.MONTH_1
    private val presetButtons = mutableMapOf<Preset, Button>()

    private lateinit var publicKeyView: TextView
    private lateinit var privateKeyView: TextView
    private lateinit var deviceInput: EditText
    private lateinit var noteInput: EditText
    private lateinit var daysInput: EditText
    private lateinit var untilView: TextView
    private lateinit var resultView: TextView
    private lateinit var statusView: TextView
    private lateinit var issueButton: Button
    private lateinit var exportButton: Button
    private lateinit var deleteButton: Button
    private lateinit var historyHeader: TextView
    private lateinit var historyColumn: LinearLayout

    /** Null when the device has no working keystore: the keys then live only until the app is closed. */
    private val store: SharedPreferences? by lazy {
        try {
            val masterKey = MasterKey.Builder(this).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build()
            EncryptedSharedPreferences.create(
                this,
                STORE,
                masterKey,
                EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
            )
        } catch (e: Exception) {
            null
        }
    }

    private val exportKey = registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri == null) return@registerForActivityResult
        val saved = runCatching {
            checkNotNull(contentResolver.openOutputStream(uri)).bufferedWriter().use { it.write(exportText()) }
        }.isSuccess
        toast(if (saved) R.string.saved else R.string.save_failed)
    }

    private val importKey = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        val text = runCatching {
            contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }.orEmpty()
        }.getOrNull()
        if (text == null) status(getString(R.string.import_failed), error = true) else importText(text)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        load()

        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val padding = dp(20)
            setPadding(padding, padding, padding, padding)
        }
        column.addView(header(getString(R.string.keys_title)))
        column.addView(note(getString(R.string.keys_hint)))
        column.addView(note(getString(R.string.public_key_label)))
        publicKeyView = mono("")
        column.addView(publicKeyView)
        column.addView(button(getString(R.string.copy_public)) { copy(publicKeyBase64) })
        column.addView(note(getString(R.string.private_key_label)))
        column.addView(note(getString(R.string.private_key_hint)))
        privateKeyView = mono("")
        column.addView(privateKeyView)
        column.addView(button(getString(R.string.copy_private)) { copy(privateKeyBase64()) })
        exportButton = button(getString(R.string.save_keys)) { exportKey.launch("vitamin-keys.txt") }
        column.addView(exportButton)
        column.addView(button(getString(R.string.load_keys)) { requestImport() })
        column.addView(button(getString(R.string.generate)) { requestGenerate() })
        deleteButton = button(getString(R.string.delete_keys)) { requestDelete() }
        column.addView(deleteButton)

        column.addView(header(getString(R.string.issue_title)))
        column.addView(note(getString(R.string.now, LicenseDates.displayDateTime(System.currentTimeMillis()))))
        column.addView(note(getString(R.string.device_label)))
        deviceInput = field(getString(R.string.device_hint), "", numeric = false)
        column.addView(deviceInput)
        column.addView(note(getString(R.string.note_label)))
        noteInput = field(getString(R.string.note_hint), "", numeric = false)
        column.addView(noteInput)
        column.addView(note(getString(R.string.hours_label)))
        column.addView(presetRow(listOf(Preset.HOUR_1, Preset.HOUR_3, Preset.HOUR_6, Preset.HOUR_9)))
        column.addView(note(getString(R.string.months_label)))
        column.addView(presetRow(listOf(Preset.MONTH_1, Preset.MONTH_2, Preset.MONTH_3, Preset.MONTH_6, Preset.YEAR_1)))
        column.addView(note(getString(R.string.days_label)))
        daysInput = field(getString(R.string.days_hint), "", numeric = true)
        column.addView(daysInput)
        untilView = note("")
        column.addView(untilView)
        issueButton = button(getString(R.string.issue)) { issue() }
        column.addView(issueButton)
        resultView = mono("")
        column.addView(resultView)
        column.addView(button(getString(R.string.copy_key)) { copy(resultView.text.toString()) })
        statusView = note("")
        column.addView(statusView)

        historyHeader = header(getString(R.string.history_title, 0))
        column.addView(historyHeader)
        column.addView(button(getString(R.string.clear_history)) { requestClearHistory() })
        historyColumn = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(historyColumn)

        // A term typed in the field replaces the chosen preset.
        daysInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (!s.isNullOrBlank() && preset != null) selectPreset(null) else updateUntil()
            }
        })

        val root = ScrollView(this).apply {
            isFillViewport = true
            addView(column, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        setContentView(root)
        selectPreset(preset)
        render()
    }

    // ------------------------------------------------------------------------------------------------ keys

    private fun load() {
        val store = store ?: return
        val privateBase64 = store.getString(KEY_PRIVATE, "").orEmpty()
        val publicBase64 = store.getString(KEY_PUBLIC, "").orEmpty()
        if (privateBase64.isNotEmpty() && publicBase64.isNotEmpty()) {
            runCatching { LicenseKeys.privateKey(Base64.decode(privateBase64, Base64.DEFAULT)) }.getOrNull()?.let {
                privateKey = it
                publicKeyBase64 = publicBase64
            }
        }
        val saved = runCatching { JSONArray(store.getString(KEY_HISTORY, "[]").orEmpty()) }.getOrNull()
        if (saved != null) {
            for (index in 0 until saved.length()) {
                runCatching { Issued.fromJson(saved.getJSONObject(index)) }.getOrNull()?.let { history += it }
            }
            history.sortByDescending { it.issuedAt }
        }
    }

    private fun saveKeys(privateBase64: String, publicBase64: String) {
        store?.edit()
            ?.putString(KEY_PRIVATE, privateBase64)
            ?.putString(KEY_PUBLIC, publicBase64)
            ?.apply()
    }

    private fun saveHistory() {
        val array = JSONArray()
        history.forEach { array.put(it.toJson()) }
        store?.edit()?.putString(KEY_HISTORY, array.toString())?.apply()
    }

    private fun requestGenerate() {
        if (privateKey == null) generate() else confirm(getString(R.string.confirm_generate)) { generate() }
    }

    private fun generate() {
        val pair = LicenseKeys.generateKeyPair()
        privateKey = pair.private
        publicKeyBase64 = LicenseKeys.publicKeyBase64(pair.public)
        saveKeys(Base64.encodeToString(pair.private.encoded, Base64.NO_WRAP), publicKeyBase64)
        render()
        if (store == null) status(getString(R.string.store_failed), error = true)
        else status(getString(R.string.keys_created), error = false)
    }

    private fun requestDelete() {
        confirm(getString(R.string.confirm_delete)) { deleteKeys() }
    }

    private fun deleteKeys() {
        privateKey = null
        publicKeyBase64 = ""
        store?.edit()?.remove(KEY_PRIVATE)?.remove(KEY_PUBLIC)?.apply()
        resultView.text = ""
        render()
        status(getString(R.string.keys_deleted), error = false)
    }

    private fun privateKeyBase64(): String =
        privateKey?.let { Base64.encodeToString(it.encoded, Base64.NO_WRAP) }.orEmpty()

    /** The whole state of the app: the key pair and every key ever issued here. */
    private fun exportText(): String = buildString {
        appendLine("[vitamin-keys]")
        appendLine("exported=${LicenseDates.displayDateTime(System.currentTimeMillis())}")
        appendLine("[public]")
        appendLine(publicKeyBase64)
        appendLine("[private]")
        appendLine(privateKeyBase64())
        appendLine("[history]")
        for (item in history) appendLine(item.toJson())
    }

    private fun requestImport() {
        if (privateKey == null) importKey.launch(arrayOf("*/*"))
        else confirm(getString(R.string.confirm_import)) { importKey.launch(arrayOf("*/*")) }
    }

    private fun importText(text: String) {
        var section = ""
        var public = ""
        var private = ""
        val items = mutableListOf<Issued>()
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            when {
                line.isEmpty() -> Unit
                line.startsWith("[") && line.endsWith("]") -> section = line.lowercase()
                section == "[public]" && public.isEmpty() -> public = line
                section == "[private]" && private.isEmpty() -> private = line
                section == "[history]" && line.startsWith("{") ->
                    runCatching { Issued.fromJson(JSONObject(line)) }.getOrNull()?.let { items += it }
            }
        }
        val key = if (public.isNotEmpty() && private.isNotEmpty()) {
            runCatching { LicenseKeys.privateKey(Base64.decode(private, Base64.DEFAULT)) }.getOrNull()
        } else null
        if (key == null) {
            status(getString(R.string.import_bad), error = true)
            return
        }
        // The two keys must belong together: a sample signed with one has to verify with the other.
        val today = LicenseDates.today()
        val sample = LicensePayload("VCHECK000", "check", LicenseDates.plusMonths(today, 1), created = today)
        val matches = LicenseKeys.verify(LicenseKeys.sign(sample, key), public, "check") is VerifyResult.Valid
        if (!matches) {
            status(getString(R.string.import_mismatch), error = true)
            return
        }
        privateKey = key
        publicKeyBase64 = public
        saveKeys(private, public)
        // The history of the file is added to the one already here; a key ID is kept once.
        val known = history.mapTo(mutableSetOf()) { it.id }
        val added = items.filter { it.id !in known }
        history.addAll(added)
        history.sortByDescending { it.issuedAt }
        saveHistory()
        render()
        status(getString(R.string.imported, added.size), error = false)
    }

    // ------------------------------------------------------------------------------------------------ issue

    private fun issue() {
        val key = privateKey
        if (key == null) {
            status(getString(R.string.need_keys), error = true)
            return
        }
        val device = deviceInput.text?.toString()?.trim()?.lowercase().orEmpty()
        if (device.isEmpty()) {
            status(getString(R.string.need_device), error = true)
            return
        }
        val note = noteInput.text?.toString()?.trim().orEmpty()
        val now = System.currentTimeMillis()
        val today = LicenseDates.today()
        val chosen = preset
        val payload = when (chosen) {
            null -> {
                val days = daysInput.text?.toString()?.trim()?.toIntOrNull()
                if (days == null || days !in 1..3650) {
                    status(getString(R.string.bad_days), error = true)
                    return
                }
                LicensePayload(
                    id = LicenseKeys.newKeyId(),
                    androidId = device,
                    expires = LicenseDates.plusDays(today, days),
                    created = today,
                )
            }
            else -> if (chosen.hours > 0) {
                // An hour key ends at a moment: now + the hours, to the minute.
                val deadline = LicenseDates.hoursFromNow(chosen.hours, now)
                LicensePayload(
                    id = LicenseKeys.newKeyId(),
                    androidId = device,
                    expires = LicenseDates.dateOf(deadline),
                    expiresAt = deadline / 1000,
                    created = today,
                    createdAt = now / 1000,
                )
            } else {
                // A month key ends with its last day: 04.12 + 1 month = through 04.01.
                LicensePayload(
                    id = LicenseKeys.newKeyId(),
                    androidId = device,
                    expires = LicenseDates.plusMonths(today, chosen.months),
                    created = today,
                )
            }
        }
        val license = LicenseKeys.sign(payload, key)
        resultView.text = license
        when (val check = LicenseKeys.verify(license, publicKeyBase64, device)) {
            is VerifyResult.Valid -> {
                history.add(0, Issued(payload.id, note, device, now, payload.expires, payload.expiresAt, license))
                saveHistory()
                renderHistory()
                status(getString(R.string.issued_ok, payload.id, LicenseKeys.deadlineText(payload)), error = false)
            }
            is VerifyResult.Invalid -> status(getString(R.string.issued_bad, check.message), error = true)
        }
    }

    /** What the key would be good for with the chosen term. */
    private fun updateUntil() {
        val now = System.currentTimeMillis()
        val today = LicenseDates.today()
        val chosen = preset
        val text = when (chosen) {
            null -> {
                val days = daysInput.text?.toString()?.trim()?.toIntOrNull()
                if (days == null || days !in 1..3650) getString(R.string.until_unknown)
                else LicenseDates.display(LicenseDates.plusDays(today, days))
            }
            else -> if (chosen.hours > 0) LicenseDates.displayDateTime(LicenseDates.hoursFromNow(chosen.hours, now))
            else LicenseDates.display(LicenseDates.plusMonths(today, chosen.months))
        }
        untilView.text = getString(R.string.until_label, text)
    }

    private fun selectPreset(chosen: Preset?) {
        preset = chosen
        if (chosen != null && !daysInput.text.isNullOrEmpty()) daysInput.setText("")
        for ((item, chip) in presetButtons) {
            val selected = item == chosen
            chip.setBackgroundColor(if (selected) 0xFF1976D2.toInt() else 0xFFE0E0E0.toInt())
            chip.setTextColor(if (selected) 0xFFFFFFFF.toInt() else 0xFF212121.toInt())
        }
        updateUntil()
    }

    private fun presetRow(items: List<Preset>): View {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (item in items) {
            val chip = Button(this).apply {
                text = getString(item.label)
                isAllCaps = false
                minWidth = 0
                minHeight = 0
                setPadding(dp(12), dp(6), dp(12), dp(6))
                setOnClickListener { selectPreset(item) }
            }
            presetButtons[item] = chip
            row.addView(chip, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(6) })
        }
        return HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(row, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }
    }

    // ------------------------------------------------------------------------------------------------ history

    private fun requestClearHistory() {
        if (history.isEmpty()) return
        confirm(getString(R.string.confirm_clear_history)) {
            history.clear()
            saveHistory()
            renderHistory()
        }
    }

    private fun deleteHistory(item: Issued) {
        history.remove(item)
        saveHistory()
        renderHistory()
    }

    private fun renderHistory() {
        historyColumn.removeAllViews()
        historyHeader.text = getString(R.string.history_title, history.size)
        if (history.isEmpty()) {
            historyColumn.addView(note(getString(R.string.history_empty)))
            return
        }
        for (item in history) {
            historyColumn.addView(
                historyCard(item),
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) },
            )
        }
    }

    private fun historyCard(item: Issued): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setBackgroundColor(0xFFF5F5F5.toInt())
        }
        card.addView(TextView(this).apply {
            text = item.note.ifEmpty { getString(R.string.history_no_note) }
            setTypeface(typeface, Typeface.BOLD)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        })
        card.addView(note(getString(R.string.history_device, item.device)))
        card.addView(note(getString(R.string.history_issued, LicenseDates.displayDateTime(item.issuedAt))))
        card.addView(note(getString(R.string.history_until, item.untilText())))
        card.addView(note(getString(R.string.history_id, item.id)))
        card.addView(mono(item.key))
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        actions.addView(button(getString(R.string.history_copy)) { copy(item.key) })
        actions.addView(button(getString(R.string.history_delete)) { deleteHistory(item) })
        card.addView(actions)
        return card
    }

    // ------------------------------------------------------------------------------------------------ view

    private fun render() {
        val hasKeys = privateKey != null
        publicKeyView.text = publicKeyBase64.ifEmpty { getString(R.string.no_keys) }
        privateKeyView.text = privateKeyBase64().ifEmpty { getString(R.string.no_keys) }
        issueButton.isEnabled = hasKeys
        exportButton.isEnabled = hasKeys
        deleteButton.isEnabled = hasKeys
        renderHistory()
    }

    private fun status(text: String, error: Boolean) {
        statusView.text = text
        statusView.setTextColor(if (error) 0xFFD32F2F.toInt() else 0xFF2E7D32.toInt())
    }

    private fun confirm(message: String, action: () -> Unit) {
        AlertDialog.Builder(this)
            .setMessage(message)
            .setPositiveButton(R.string.yes) { _, _ -> action() }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun copy(text: String) {
        if (text.isEmpty()) {
            toast(R.string.nothing_to_copy)
            return
        }
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(null, text))
        toast(R.string.copied)
    }

    private fun toast(@StringRes res: Int) = Toast.makeText(this, res, Toast.LENGTH_SHORT).show()

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun header(text: String) = TextView(this).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
        setTypeface(typeface, Typeface.BOLD)
        setPadding(0, dp(20), 0, dp(4))
    }

    private fun note(text: String) = TextView(this).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        setPadding(0, dp(6), 0, dp(2))
    }

    private fun mono(text: String) = TextView(this).apply {
        this.text = text
        typeface = Typeface.MONOSPACE
        setTextIsSelectable(true)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        setPadding(0, dp(2), 0, dp(2))
    }

    private fun button(text: String, onClick: () -> Unit) = Button(this).apply {
        this.text = text
        setOnClickListener { onClick() }
    }

    private fun field(hint: String, value: String, numeric: Boolean) = EditText(this).apply {
        this.hint = hint
        setText(value)
        inputType = if (numeric) InputType.TYPE_CLASS_NUMBER
        else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
    }

    private companion object {
        const val STORE = "keygen"
        const val KEY_PRIVATE = "private_key"
        const val KEY_PUBLIC = "public_key"
        const val KEY_HISTORY = "history"
    }
}
