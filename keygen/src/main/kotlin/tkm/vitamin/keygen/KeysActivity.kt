package tkm.vitamin.keygen

import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts

/**
 * The key pair: what the app has to be built with, what signs every key, and the file the whole state of the tool
 * is kept in. It used to stand at the top of the issue screen; it has a screen of its own now.
 */
class KeysActivity : KeygenActivity() {

    private lateinit var statusView: TextView
    private lateinit var keysStateView: TextView
    private lateinit var publicKeyView: TextView
    private lateinit var privateKeyView: TextView
    private lateinit var exportButton: TextView
    private lateinit var deleteButton: TextView

    private val exportFile = registerForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri == null) return@registerForActivityResult
        val saved = runCatching {
            checkNotNull(contentResolver.openOutputStream(uri)).bufferedWriter().use { it.write(KeyState.exportText()) }
        }.isSuccess
        toast(if (saved) R.string.saved else R.string.save_failed)
    }

    private val importFile = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        val text = runCatching {
            contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }.orEmpty()
        }.getOrNull()
        if (text == null) {
            showMessage(statusView, getString(R.string.import_failed), error = true)
            return@registerForActivityResult
        }
        when (val result = KeyState.importText(text)) {
            is KeyState.Import.Done -> {
                render()
                showMessage(statusView, getString(R.string.imported, result.added), error = false)
            }
            KeyState.Import.Bad -> showMessage(statusView, getString(R.string.import_bad), error = true)
            KeyState.Import.Mismatch -> showMessage(statusView, getString(R.string.import_mismatch), error = true)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        KeyState.load(this)
        setContentView(buildContent())
        applyTheme()
        render()
    }

    private fun requestGenerate() {
        if (KeyState.privateKey == null) generate()
        else confirm(getString(R.string.confirm_generate_title), getString(R.string.confirm_generate)) { generate() }
    }

    private fun generate() {
        KeyState.generate()
        render()
        showMessage(
            statusView,
            getString(if (KeyState.storageWorks) R.string.keys_created else R.string.store_failed),
            error = !KeyState.storageWorks,
        )
    }

    private fun requestDelete() {
        confirm(getString(R.string.confirm_delete_title), getString(R.string.confirm_delete)) {
            KeyState.deleteKeys()
            render()
            showMessage(statusView, getString(R.string.keys_deleted), error = false)
        }
    }

    private fun requestImport() {
        if (KeyState.privateKey == null) importFile.launch(arrayOf("*/*"))
        else confirm(getString(R.string.confirm_import_title), getString(R.string.confirm_import)) { importFile.launch(arrayOf("*/*")) }
    }

    private fun render() {
        val hasKeys = KeyState.privateKey != null
        publicKeyView.text = KeyState.publicKeyBase64.ifEmpty { getString(R.string.no_keys) }
        privateKeyView.text = KeyState.privateKeyBase64().ifEmpty { getString(R.string.no_keys) }
        val stateColor = if (hasKeys) success else warning
        keysStateView.text = getString(if (hasKeys) R.string.keys_state_ready else R.string.keys_state_missing)
        keysStateView.setTextColor(stateColor)
        keysStateView.background = shape(androidx.core.graphics.ColorUtils.setAlphaComponent(stateColor, 34), 12)
        for (view in listOf(exportButton, deleteButton)) {
            view.isEnabled = hasKeys
            view.alpha = if (hasKeys) 1f else 0.45f
        }
    }

    private fun buildContent(): View {
        val column = column()
        column.addView(
            topBar(
                getString(R.string.keys_title),
                button(getString(R.string.back), ButtonStyle.SMALL) { finish() },
            )
        )

        statusView = messageView()
        column.addView(statusView, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(10) })

        val keys = card()
        val title = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        title.addView(
            label(getString(R.string.keys_title), 17f, textColor, bold = true),
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f),
        )
        keysStateView = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(dp(10), dp(4), dp(10), dp(4))
        }
        title.addView(keysStateView)
        keys.addView(title)
        keys.addView(
            label(getString(R.string.keys_hint), 13f, mutedColor).apply {
                setLineSpacing(dp(3).toFloat(), 1f)
                setPadding(0, dp(8), 0, 0)
            }
        )
        keys.addView(labelRow(getString(R.string.public_key_label), getString(R.string.copy)) { copy(KeyState.publicKeyBase64) })
        publicKeyView = mono("")
        keys.addView(publicKeyView, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        keys.addView(labelRow(getString(R.string.private_key_label), getString(R.string.copy)) { copy(KeyState.privateKeyBase64()) })
        keys.addView(
            label(getString(R.string.private_key_hint), 12f, mutedColor).apply {
                setLineSpacing(dp(2).toFloat(), 1f)
                setPadding(0, 0, 0, dp(6))
            }
        )
        privateKeyView = mono("")
        keys.addView(privateKeyView, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        val fileActions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        exportButton = button(getString(R.string.save_keys), ButtonStyle.SECONDARY) { exportFile.launch("vitamin-keys.txt") }
        fileActions.addView(exportButton, LinearLayout.LayoutParams(0, dp(46), 1f).apply { marginEnd = dp(8) })
        fileActions.addView(
            button(getString(R.string.load_keys), ButtonStyle.SECONDARY) { requestImport() },
            LinearLayout.LayoutParams(0, dp(46), 1f),
        )
        keys.addView(fileActions, LinearLayout.LayoutParams(MATCH_PARENT, dp(46)).apply { topMargin = dp(14) })
        keys.addView(
            button(getString(R.string.generate), ButtonStyle.SECONDARY) { requestGenerate() },
            LinearLayout.LayoutParams(MATCH_PARENT, dp(46)).apply { topMargin = dp(8) },
        )
        deleteButton = button(getString(R.string.delete_keys), ButtonStyle.DANGER) { requestDelete() }
        keys.addView(deleteButton, LinearLayout.LayoutParams(MATCH_PARENT, dp(46)).apply { topMargin = dp(8) })
        column.addView(keys, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        return screenView(column)
    }
}
