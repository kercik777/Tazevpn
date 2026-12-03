package tkm.vitamin.keygen

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.SharedPreferences
import android.os.Bundle
import android.text.InputType
import android.util.Base64
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import tkm.vitamin.license.LicenseDates
import tkm.vitamin.license.LicenseKeys
import tkm.vitamin.license.LicensePayload
import tkm.vitamin.license.VerifyResult
import java.security.KeyPair
import java.security.PrivateKey

/**
 * Generates the ECDSA key pair and issues activation keys for the app.
 *
 * The public key goes into AppConfig.PUBLIC_KEY_BASE64 of the app (button "Скопировать публичный ключ"); the private
 * key never leaves this device, except through the explicit export.
 */
class MainActivity : AppCompatActivity() {

    private var privateKey: PrivateKey? = null
    private var publicKeyBase64 = ""

    private lateinit var publicKeyView: TextView
    private lateinit var privateKeyView: TextView
    private lateinit var deviceInput: EditText
    private lateinit var daysInput: EditText
    private lateinit var activateDaysInput: EditText
    private lateinit var resultView: TextView
    private lateinit var statusView: TextView
    private lateinit var issueButton: Button
    private lateinit var deleteButton: Button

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
        privateKeyView = mono("")
        column.addView(privateKeyView)
        column.addView(button(getString(R.string.copy_private)) { copy(privateKeyBase64()) })
        column.addView(button(getString(R.string.save_keys)) { exportKey.launch("vitamin-keys.txt") })
        column.addView(button(getString(R.string.generate)) { generate() })
        deleteButton = button(getString(R.string.delete_keys)) { deleteKeys() }
        column.addView(deleteButton)

        column.addView(header(getString(R.string.issue_title)))
        column.addView(note(getString(R.string.today, LicenseDates.today())))
        column.addView(note(getString(R.string.device_label)))
        deviceInput = field(getString(R.string.device_hint), "", numeric = false)
        column.addView(deviceInput)
        column.addView(note(getString(R.string.days_label)))
        daysInput = field("", "30", numeric = true)
        column.addView(daysInput)
        column.addView(note(getString(R.string.activate_days_label)))
        activateDaysInput = field("", "7", numeric = true)
        column.addView(activateDaysInput)
        issueButton = button(getString(R.string.issue)) { issue() }
        column.addView(issueButton)
        resultView = mono("")
        column.addView(resultView)
        column.addView(button(getString(R.string.copy_key)) { copy(resultView.text.toString()) })
        statusView = note("")
        column.addView(statusView)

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
        render()
    }

    // ------------------------------------------------------------------------------------------------ keys

    private fun load() {
        val store = store ?: return
        val privateBase64 = store.getString(KEY_PRIVATE, "").orEmpty()
        val publicBase64 = store.getString(KEY_PUBLIC, "").orEmpty()
        if (privateBase64.isEmpty() || publicBase64.isEmpty()) return
        val key = runCatching { LicenseKeys.privateKey(Base64.decode(privateBase64, Base64.DEFAULT)) }.getOrNull() ?: return
        privateKey = key
        publicKeyBase64 = publicBase64
    }

    private fun save(pair: KeyPair) {
        store?.edit()
            ?.putString(KEY_PRIVATE, Base64.encodeToString(pair.private.encoded, Base64.NO_WRAP))
            ?.putString(KEY_PUBLIC, LicenseKeys.publicKeyBase64(pair.public))
            ?.apply()
    }

    private fun generate() {
        val pair = LicenseKeys.generateKeyPair()
        privateKey = pair.private
        publicKeyBase64 = LicenseKeys.publicKeyBase64(pair.public)
        save(pair)
        render()
        if (store == null) status(getString(R.string.store_failed), error = true)
        else status(getString(R.string.keys_created), error = false)
    }

    private fun deleteKeys() {
        privateKey = null
        publicKeyBase64 = ""
        store?.edit()?.clear()?.apply()
        resultView.text = ""
        render()
        status(getString(R.string.keys_deleted), error = false)
    }

    private fun privateKeyBase64(): String =
        privateKey?.let { Base64.encodeToString(it.encoded, Base64.NO_WRAP) }.orEmpty()

    private fun exportText(): String = buildString {
        appendLine("Vitamin Vpn — ключи активации")
        appendLine("Дата: ${LicenseDates.today()}")
        appendLine()
        appendLine("Публичный ключ (PUBLIC_KEY_BASE64 в AppConfig.kt):")
        appendLine(publicKeyBase64)
        appendLine()
        appendLine("Приватный ключ (секрет, никому не передавайте):")
        appendLine(privateKeyBase64())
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
        val days = daysInput.text?.toString()?.trim()?.toIntOrNull()
        val activateDays = activateDaysInput.text?.toString()?.trim()?.toIntOrNull()
        if (days == null || days !in 1..3650 || activateDays == null || activateDays !in 0..3650) {
            status(getString(R.string.bad_days), error = true)
            return
        }
        val today = LicenseDates.today()
        val payload = LicensePayload(
            id = LicenseKeys.newKeyId(),
            androidId = device,
            expires = LicenseDates.plusDays(today, days),
            activateBy = LicenseDates.plusDays(today, activateDays),
            created = today,
        )
        val license = LicenseKeys.sign(payload, key)
        resultView.text = license
        when (val check = LicenseKeys.verify(license, publicKeyBase64, device)) {
            is VerifyResult.Valid -> status(
                getString(
                    R.string.issued_ok, payload.id, LicenseDates.display(payload.expires),
                    check.daysLeft, LicenseDates.daysWord(check.daysLeft),
                ),
                error = false,
            )
            is VerifyResult.Invalid -> status(getString(R.string.issued_bad, check.message), error = true)
        }
    }

    // ------------------------------------------------------------------------------------------------ view

    private fun render() {
        val hasKeys = privateKey != null
        publicKeyView.text = publicKeyBase64.ifEmpty { getString(R.string.no_keys) }
        privateKeyView.text = privateKeyBase64().ifEmpty { getString(R.string.no_keys) }
        issueButton.isEnabled = hasKeys
        deleteButton.isEnabled = hasKeys
    }

    private fun status(text: String, error: Boolean) {
        statusView.text = text
        statusView.setTextColor(if (error) 0xFFD32F2F.toInt() else 0xFF2E7D32.toInt())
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
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        setPadding(0, dp(20), 0, dp(4))
    }

    private fun note(text: String) = TextView(this).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        setPadding(0, dp(6), 0, dp(2))
    }

    private fun mono(text: String) = TextView(this).apply {
        this.text = text
        typeface = android.graphics.Typeface.MONOSPACE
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
    }
}
