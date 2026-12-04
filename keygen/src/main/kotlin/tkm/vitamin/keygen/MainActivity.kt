package tkm.vitamin.keygen

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.SharedPreferences
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.Base64
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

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

    private enum class ButtonStyle { PRIMARY, SECONDARY, DANGER, SMALL }

    private var privateKey: PrivateKey? = null
    private var publicKeyBase64 = ""
    private val history = mutableListOf<Issued>()
    private var preset: Preset? = Preset.MONTH_1
    private val presetButtons = mutableMapOf<Preset, TextView>()

    private lateinit var clockView: TextView
    private lateinit var statusView: TextView
    private lateinit var keysStateView: TextView
    private lateinit var publicKeyView: TextView
    private lateinit var privateKeyView: TextView
    private lateinit var deviceInput: EditText
    private lateinit var noteInput: EditText
    private lateinit var daysInput: EditText
    private lateinit var untilView: TextView
    private lateinit var resultCard: LinearLayout
    private lateinit var resultView: TextView
    private lateinit var issueButton: TextView
    private lateinit var exportButton: TextView
    private lateinit var deleteButton: TextView
    private lateinit var clearHistoryButton: TextView
    private lateinit var historyHeader: TextView
    private lateinit var historyEmpty: TextView
    private lateinit var historyColumn: LinearLayout

    // The colours of the app: black or white, glass cards, one lilac-to-blue accent.
    private val night get() = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    private val backgroundColor get() = if (night) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
    private val cardColor get() = if (night) 0xFF151518.toInt() else 0xFFF3F3F6.toInt()
    private val wellColor get() = if (night) 0x16FFFFFF else 0x12000000
    private val textColor get() = if (night) 0xFFF5F5F7.toInt() else 0xFF0A0A0B.toInt()
    private val mutedColor get() = if (night) 0xFF8E8E96.toInt() else 0xFF696970.toInt()
    private val outlineColor get() = ColorUtils.setAlphaComponent(mutedColor, 48)
    private val accentStart = 0xFF7C6BF2.toInt()
    private val accentEnd = 0xFF4FACFE.toInt()
    private val danger = 0xFFFF5A5F.toInt()
    private val warning = 0xFFFFB020.toInt()
    private val success = 0xFF34C759.toInt()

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

    /** The clock in the header ticks every second while the app is on screen. */
    private val handler = Handler(Looper.getMainLooper())
    private val clock = object : Runnable {
        override fun run() {
            tick()
            handler.postDelayed(this, 1000L - System.currentTimeMillis() % 1000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        load()
        setContentView(buildContent())
        window.statusBarColor = backgroundColor
        window.navigationBarColor = backgroundColor
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !night
            isAppearanceLightNavigationBars = !night
        }
        selectPreset(preset)
        render()
        tick()
    }

    override fun onStart() {
        super.onStart()
        handler.post(clock)
    }

    override fun onStop() {
        super.onStop()
        handler.removeCallbacks(clock)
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
        if (privateKey == null) generate() else confirm(getString(R.string.confirm_generate_title), getString(R.string.confirm_generate)) { generate() }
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
        confirm(getString(R.string.confirm_delete_title), getString(R.string.confirm_delete)) { deleteKeys() }
    }

    private fun deleteKeys() {
        privateKey = null
        publicKeyBase64 = ""
        store?.edit()?.remove(KEY_PRIVATE)?.remove(KEY_PUBLIC)?.apply()
        resultView.text = ""
        resultCard.visibility = View.GONE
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
        else confirm(getString(R.string.confirm_import_title), getString(R.string.confirm_import)) { importKey.launch(arrayOf("*/*")) }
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
            deviceInput.requestFocus()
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
        resultCard.visibility = View.VISIBLE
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
        val known = when (chosen) {
            null -> {
                val days = daysInput.text?.toString()?.trim()?.toIntOrNull()
                if (days == null || days !in 1..3650) null else LicenseDates.display(LicenseDates.plusDays(today, days))
            }
            else -> if (chosen.hours > 0) LicenseDates.displayDateTime(LicenseDates.hoursFromNow(chosen.hours, now))
            else LicenseDates.display(LicenseDates.plusMonths(today, chosen.months))
        }
        untilView.text = known ?: getString(R.string.until_unknown)
        untilView.setTextColor(if (known == null) mutedColor else textColor)
    }

    private fun selectPreset(chosen: Preset?) {
        preset = chosen
        if (chosen != null && !daysInput.text.isNullOrEmpty()) daysInput.setText("")
        for ((item, chip) in presetButtons) {
            chip.setTextColor(if (item == chosen) Color.WHITE else textColor)
            chip.background = if (item == chosen) {
                RippleDrawable(ColorStateList.valueOf(Color.argb(70, 255, 255, 255)), gradient(dp(20)), null)
            } else {
                RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(textColor, 30)), shape(wellColor, 20), null)
            }
        }
        updateUntil()
    }

    // ------------------------------------------------------------------------------------------------ history

    private fun requestClearHistory() {
        if (history.isEmpty()) return
        confirm(getString(R.string.confirm_clear_history_title), getString(R.string.confirm_clear_history)) {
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
        historyEmpty.visibility = if (history.isEmpty()) View.VISIBLE else View.GONE
        clearHistoryButton.visibility = if (history.isEmpty()) View.GONE else View.VISIBLE
        for (item in history) {
            historyColumn.addView(
                historyCard(item),
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) },
            )
        }
    }

    private fun detailRow(title: String, value: String) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(0, dp(6), 0, 0)
        addView(label(title, 12f, mutedColor), LinearLayout.LayoutParams(dp(108), WRAP_CONTENT))
        addView(label(value, 13f, textColor).apply { typeface = Typeface.MONOSPACE }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
    }

    private fun historyCard(item: Issued): View {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = shape(wellColor, 18)
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        val title = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        title.addView(
            label(item.note.ifEmpty { getString(R.string.history_no_note) }, 16f, textColor, bold = true),
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f),
        )
        title.addView(
            label(item.id, 11f, mutedColor, bold = true).apply {
                typeface = Typeface.MONOSPACE
                setPadding(dp(8), dp(4), dp(8), dp(4))
                background = shape(cardColor, 10)
            }
        )
        card.addView(title)
        card.addView(detailRow(getString(R.string.history_device_label), item.device))
        card.addView(detailRow(getString(R.string.history_issued_label), LicenseDates.displayDateTime(item.issuedAt)))
        card.addView(detailRow(getString(R.string.history_until_label), item.untilText()))
        card.addView(
            mono(item.key).apply {
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            },
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) },
        )
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        actions.addView(
            button(getString(R.string.history_copy), ButtonStyle.SECONDARY) { copy(item.key) },
            LinearLayout.LayoutParams(0, dp(42), 1f).apply { marginEnd = dp(8) },
        )
        actions.addView(
            button(getString(R.string.history_delete), ButtonStyle.DANGER) { deleteHistory(item) },
            LinearLayout.LayoutParams(0, dp(42), 1f),
        )
        card.addView(actions, LinearLayout.LayoutParams(MATCH_PARENT, dp(42)).apply { topMargin = dp(12) })
        return card
    }

    // ------------------------------------------------------------------------------------------------ view

    private fun render() {
        val hasKeys = privateKey != null
        publicKeyView.text = publicKeyBase64.ifEmpty { getString(R.string.no_keys) }
        privateKeyView.text = privateKeyBase64().ifEmpty { getString(R.string.no_keys) }
        val stateColor = if (hasKeys) success else warning
        keysStateView.text = getString(if (hasKeys) R.string.keys_state_ready else R.string.keys_state_missing)
        keysStateView.setTextColor(stateColor)
        keysStateView.background = shape(ColorUtils.setAlphaComponent(stateColor, 34), 12)
        for (view in listOf(issueButton, exportButton, deleteButton)) {
            view.isEnabled = hasKeys
            view.alpha = if (hasKeys) 1f else 0.45f
        }
        renderHistory()
    }

    private fun status(text: String, error: Boolean) {
        val color = if (error) danger else success
        statusView.text = text
        statusView.setTextColor(color)
        statusView.background = shape(ColorUtils.setAlphaComponent(color, 30), 16)
        statusView.visibility = View.VISIBLE
    }

    private fun tick() {
        clockView.text = SimpleDateFormat("dd.MM.yyyy  HH:mm:ss", Locale.US).format(Date())
        updateUntil()
    }

    private fun confirm(title: String, message: String, action: () -> Unit) {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(24), dp(24), dp(20))
        }
        column.addView(label(title, 19f, textColor, bold = true))
        column.addView(
            label(message, 14f, mutedColor).apply {
                setLineSpacing(dp(3).toFloat(), 1f)
                setPadding(0, dp(10), 0, dp(20))
            }
        )
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val dialog = AlertDialog.Builder(this).setView(column).create()
        actions.addView(
            button(getString(R.string.cancel), ButtonStyle.SECONDARY) { dialog.dismiss() },
            LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(8) },
        )
        actions.addView(
            button(getString(R.string.yes), ButtonStyle.PRIMARY) { dialog.dismiss(); action() },
            LinearLayout.LayoutParams(0, dp(48), 1f),
        )
        column.addView(actions, LinearLayout.LayoutParams(MATCH_PARENT, dp(48)))
        dialog.window?.setBackgroundDrawable(shape(cardColor, 28))
        dialog.show()
        dialog.window?.setLayout((resources.displayMetrics.widthPixels * 0.88).toInt(), WRAP_CONTENT)
        dialog.window?.setBackgroundDrawable(shape(cardColor, 28))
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

    private fun shape(color: Int, radiusDp: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp).toFloat()
    }

    private fun gradient(radiusDp: Int) = GradientDrawable().apply {
        colors = intArrayOf(accentStart, accentEnd)
        cornerRadius = dp(radiusDp).toFloat()
    }

    private fun label(text: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    /** The small heading of a block inside a card. */
    private fun heading(text: String) = label(text, 11f, mutedColor, bold = true).apply {
        letterSpacing = 0.12f
        isAllCaps = true
    }

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply {
            setColor(cardColor)
            cornerRadius = dp(26).toFloat()
            setStroke(dp(1).coerceAtLeast(1), outlineColor)
        }
        setPadding(dp(20), dp(18), dp(20), dp(20))
    }

    private fun button(text: String, style: ButtonStyle, onClick: () -> Unit) = TextView(this).apply {
        this.text = text
        gravity = Gravity.CENTER
        isClickable = true
        setOnClickListener { onClick() }
        when (style) {
            ButtonStyle.PRIMARY -> {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(Color.WHITE)
                background = RippleDrawable(ColorStateList.valueOf(Color.argb(70, 255, 255, 255)), gradient(16), null)
            }
            ButtonStyle.SECONDARY -> {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(textColor)
                background = RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(textColor, 30)), shape(wellColor, 14), null)
            }
            ButtonStyle.DANGER -> {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(danger)
                background = RippleDrawable(
                    ColorStateList.valueOf(ColorUtils.setAlphaComponent(danger, 36)),
                    shape(ColorUtils.setAlphaComponent(danger, 28), 14),
                    null,
                )
            }
            ButtonStyle.SMALL -> {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(textColor)
                setPadding(dp(12), dp(6), dp(12), dp(6))
                background = RippleDrawable(ColorStateList.valueOf(ColorUtils.setAlphaComponent(textColor, 30)), shape(wellColor, 14), null)
            }
        }
    }

    private fun field(hint: String, numeric: Boolean) = EditText(this).apply {
        this.hint = hint
        setHintTextColor(mutedColor)
        setTextColor(textColor)
        inputType = if (numeric) InputType.TYPE_CLASS_NUMBER
        else InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        backgroundTintList = null
        background = shape(wellColor, 14)
        setPadding(dp(14), dp(12), dp(14), dp(12))
        minimumHeight = dp(50)
    }

    /** A long value (a key) in a well of its own, ready to be selected or copied. */
    private fun mono(text: String) = TextView(this).apply {
        this.text = text
        typeface = Typeface.MONOSPACE
        setTextIsSelectable(true)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        setTextColor(textColor)
        setLineSpacing(dp(2).toFloat(), 1f)
        background = shape(wellColor, 12)
        setPadding(dp(12), dp(10), dp(12), dp(10))
    }

    private fun presetRow(items: List<Preset>): View {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (item in items) {
            val chip = TextView(this).apply {
                text = getString(item.label)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(dp(16), dp(9), dp(16), dp(9))
                isClickable = true
                setOnClickListener { selectPreset(item) }
            }
            presetButtons[item] = chip
            row.addView(chip, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(8) })
        }
        return HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(row, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }
    }

    /** A label with a small action on its right, e.g. the name of a key and the button that copies it. */
    private fun labelRow(title: String, action: String, onClick: () -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(12), 0, dp(6))
        addView(heading(title), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        addView(button(action, ButtonStyle.SMALL, onClick))
    }

    private fun buildContent(): View {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(28))
        }

        // The monogram of the app, its name and the clock the keys are dated by.
        val header = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(4), dp(12), dp(4), dp(14))
        }
        val logo = ImageView(this).apply {
            setImageResource(R.drawable.ic_vitamin_v)
            background = GradientDrawable().apply {
                setColor(0xFF0B0B0E.toInt())
                cornerRadius = dp(14).toFloat()
                setStroke(dp(1).coerceAtLeast(1), outlineColor)
            }
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        header.addView(logo, LinearLayout.LayoutParams(dp(48), dp(48)))
        val names = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, 0, 0)
        }
        names.addView(label(getString(R.string.app_name), 22f, textColor, bold = true))
        names.addView(label(getString(R.string.app_subtitle), 12f, mutedColor))
        header.addView(names, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        column.addView(header)

        val clockCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = shape(cardColor, 18)
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        clockCard.addView(label("●", 12f, success))
        clockCard.addView(
            label(getString(R.string.clock_label), 12f, mutedColor, bold = true).apply {
                setPadding(dp(8), 0, dp(12), 0)
            }
        )
        clockView = TextView(this).apply {
            typeface = Typeface.MONOSPACE
            setTypeface(typeface, Typeface.BOLD)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(textColor)
            gravity = Gravity.END
        }
        clockCard.addView(clockView, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        column.addView(clockCard, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(12) })

        statusView = TextView(this).apply {
            visibility = View.GONE
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setLineSpacing(dp(2).toFloat(), 1f)
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        column.addView(statusView, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(12) })

        // The key pair.
        val keys = card()
        val keysTitle = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        keysTitle.addView(label(getString(R.string.keys_title), 18f, textColor, bold = true), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        keysStateView = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTypeface(typeface, Typeface.BOLD)
            setPadding(dp(10), dp(4), dp(10), dp(4))
        }
        keysTitle.addView(keysStateView)
        keys.addView(keysTitle)
        keys.addView(
            label(getString(R.string.keys_hint), 13f, mutedColor).apply {
                setLineSpacing(dp(3).toFloat(), 1f)
                setPadding(0, dp(8), 0, 0)
            }
        )
        keys.addView(labelRow(getString(R.string.public_key_label), getString(R.string.copy)) { copy(publicKeyBase64) })
        publicKeyView = mono("")
        keys.addView(publicKeyView, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        keys.addView(labelRow(getString(R.string.private_key_label), getString(R.string.copy)) { copy(privateKeyBase64()) })
        keys.addView(
            label(getString(R.string.private_key_hint), 12f, mutedColor).apply {
                setLineSpacing(dp(2).toFloat(), 1f)
                setPadding(0, 0, 0, dp(6))
            }
        )
        privateKeyView = mono("")
        keys.addView(privateKeyView, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        val fileActions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        exportButton = button(getString(R.string.save_keys), ButtonStyle.SECONDARY) { exportKey.launch("vitamin-keys.txt") }
        fileActions.addView(exportButton, LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(8) })
        fileActions.addView(
            button(getString(R.string.load_keys), ButtonStyle.SECONDARY) { requestImport() },
            LinearLayout.LayoutParams(0, dp(48), 1f),
        )
        keys.addView(fileActions, LinearLayout.LayoutParams(MATCH_PARENT, dp(48)).apply { topMargin = dp(16) })
        keys.addView(
            button(getString(R.string.generate), ButtonStyle.SECONDARY) { requestGenerate() },
            LinearLayout.LayoutParams(MATCH_PARENT, dp(48)).apply { topMargin = dp(8) },
        )
        deleteButton = button(getString(R.string.delete_keys), ButtonStyle.DANGER) { requestDelete() }
        keys.addView(deleteButton, LinearLayout.LayoutParams(MATCH_PARENT, dp(48)).apply { topMargin = dp(8) })
        column.addView(keys, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(12) })

        // A new key for a device.
        val issue = card()
        issue.addView(label(getString(R.string.issue_title), 18f, textColor, bold = true))
        issue.addView(heading(getString(R.string.device_label)).apply { setPadding(0, dp(14), 0, dp(6)) })
        deviceInput = field(getString(R.string.device_hint), numeric = false).apply { typeface = Typeface.MONOSPACE }
        issue.addView(deviceInput, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        issue.addView(heading(getString(R.string.note_label)).apply { setPadding(0, dp(12), 0, dp(6)) })
        noteInput = field(getString(R.string.note_hint), numeric = false)
        issue.addView(noteInput, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        issue.addView(heading(getString(R.string.hours_label)).apply { setPadding(0, dp(14), 0, dp(8)) })
        issue.addView(presetRow(listOf(Preset.HOUR_1, Preset.HOUR_3, Preset.HOUR_6, Preset.HOUR_9)))
        issue.addView(heading(getString(R.string.months_label)).apply { setPadding(0, dp(12), 0, dp(8)) })
        issue.addView(presetRow(listOf(Preset.MONTH_1, Preset.MONTH_2, Preset.MONTH_3, Preset.MONTH_6, Preset.YEAR_1)))
        issue.addView(heading(getString(R.string.days_label)).apply { setPadding(0, dp(12), 0, dp(6)) })
        daysInput = field(getString(R.string.days_hint), numeric = true)
        issue.addView(daysInput, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        val untilCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = shape(wellColor, 16)
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        untilCard.addView(heading(getString(R.string.until_label)))
        untilView = label("", 20f, textColor, bold = true).apply { setPadding(0, dp(4), 0, 0) }
        untilCard.addView(untilView)
        issue.addView(untilCard, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(14) })

        issueButton = button(getString(R.string.issue), ButtonStyle.PRIMARY) { issue() }
        issue.addView(issueButton, LinearLayout.LayoutParams(MATCH_PARENT, dp(54)).apply { topMargin = dp(14) })

        resultCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        resultCard.addView(labelRow(getString(R.string.result_label), getString(R.string.copy_key)) { copy(resultView.text.toString()) })
        resultView = mono("")
        resultCard.addView(resultView, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        issue.addView(resultCard)
        column.addView(issue, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(12) })

        // Every key issued here.
        val historyCard = card()
        val historyTitle = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        historyHeader = label(getString(R.string.history_title, 0), 18f, textColor, bold = true)
        historyTitle.addView(historyHeader, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        clearHistoryButton = button(getString(R.string.clear_history), ButtonStyle.SMALL) { requestClearHistory() }
        historyTitle.addView(clearHistoryButton)
        historyCard.addView(historyTitle)
        historyEmpty = label(getString(R.string.history_empty), 13f, mutedColor).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(18), 0, dp(6))
        }
        historyCard.addView(historyEmpty)
        historyColumn = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        historyCard.addView(historyColumn)
        column.addView(historyCard)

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
            isVerticalScrollBarEnabled = false
            setBackgroundColor(backgroundColor)
            addView(column, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val keyboard = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, keyboard))
            insets
        }
        return root
    }

    private companion object {
        const val STORE = "keygen"
        const val KEY_PRIVATE = "private_key"
        const val KEY_PUBLIC = "public_key"
        const val KEY_HISTORY = "history"
    }
}
