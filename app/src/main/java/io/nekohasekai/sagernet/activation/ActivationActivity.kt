package tkm.vitamin.vpn.activation

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import tkm.vitamin.vpn.R
import tkm.vitamin.vpn.SagerNet
import tkm.vitamin.vpn.config.AppConfig
import tkm.vitamin.vpn.ui.MainActivity
import tkm.vitamin.vpn.ui.ThemedActivity

/** The only screen of an app without a valid key: device code, key input and the developer's contacts. */
class ActivationActivity : ThemedActivity() {

    private lateinit var deviceIdView: TextView
    private lateinit var keyInput: EditText
    private lateinit var messageView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val status = ActivationManager.status(this)
        if (status.isActive) {
            openMain()
            return
        }
        setContentView(buildContent())
        // The key that was here has run out.
        if (status.state == ActivationManager.State.EXPIRED) {
            showMessage(status.message.ifEmpty { getString(R.string.activation_expired) }, error = true)
        }
    }

    override fun onResume() {
        super.onResume()
        if (!ActivationManager.status(this).isActive) TimeGuard.showDialogIfNeeded(this)
    }

    private fun openMain() {
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK))
        finish()
    }

    private fun activate() {
        when (val result = ActivationManager.activate(this, keyInput.text?.toString().orEmpty())) {
            is ActivationManager.ActivationResult.Failure -> showMessage(result.message, error = true)
            is ActivationManager.ActivationResult.AlreadyActive -> {
                Toast.makeText(this, getString(R.string.activation_already, result.time.text), Toast.LENGTH_LONG).show()
                openMain()
            }
            is ActivationManager.ActivationResult.Activated -> {
                Toast.makeText(this, getString(R.string.activation_activated, result.time.text), Toast.LENGTH_LONG).show()
                openMain()
            }
        }
    }

    private fun showMessage(text: String, error: Boolean) {
        messageView.text = text
        messageView.setTextColor(if (error) 0xFFD32F2F.toInt() else 0xFF2E7D32.toInt())
        messageView.visibility = View.VISIBLE
    }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun label(text: String, size: Float = 14f) = TextView(this).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
    }

    private fun button(text: String, onClick: () -> Unit) = Button(this).apply {
        this.text = text
        setOnClickListener { onClick() }
    }

    private fun buildContent(): View {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val padding = dp(24)
            setPadding(padding, padding, padding, padding)
        }
        column.addView(label(getString(R.string.activation_title), 24f).apply { gravity = Gravity.CENTER_HORIZONTAL })
        column.addView(label(getString(R.string.activation_device_id)).apply { setPadding(0, dp(24), 0, dp(4)) })
        val idRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        deviceIdView = label(ActivationManager.deviceCode(this), 16f).apply {
            typeface = android.graphics.Typeface.MONOSPACE
            setTextIsSelectable(true)
        }
        idRow.addView(deviceIdView, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        idRow.addView(button(getString(R.string.activation_copy)) {
            val copied = SagerNet.trySetPrimaryClip(deviceIdView.text.toString())
            Toast.makeText(this, if (copied) R.string.activation_copied else R.string.action_export_err, Toast.LENGTH_SHORT).show()
        })
        column.addView(idRow)
        column.addView(label(getString(R.string.activation_hint)).apply { setPadding(0, dp(8), 0, dp(24)) })
        column.addView(label(getString(R.string.activation_key)).apply { setPadding(0, 0, 0, dp(4)) })
        keyInput = EditText(this).apply {
            hint = getString(R.string.activation_key_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            minLines = 3
            maxLines = 6
            gravity = Gravity.TOP or Gravity.START
        }
        column.addView(keyInput, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        messageView = label("", 14f).apply {
            visibility = View.GONE
            setPadding(0, dp(8), 0, 0)
        }
        column.addView(messageView)
        column.addView(button(getString(R.string.activation_activate)) { activate() }.apply {
            setPadding(0, dp(8), 0, 0)
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(16) })

        val contacts = listOf(
            getString(R.string.activation_telegram) to AppConfig.TELEGRAM_URL,
            getString(R.string.activation_imo) to AppConfig.IMO_URL,
            getString(R.string.activation_whatsapp) to AppConfig.WHATSAPP_URL,
            getString(R.string.activation_email) to AppConfig.EMAIL,
        ).filter { it.second.isNotBlank() }
        if (contacts.isNotEmpty()) {
            column.addView(label(getString(R.string.activation_contacts), 18f).apply { setPadding(0, dp(32), 0, dp(8)) })
            for ((title, value) in contacts) {
                column.addView(button(title) { openContact(value) }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(4) })
            }
        }

        val root = ScrollView(this).apply {
            isFillViewport = true
            addView(column, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        return root
    }

    private fun openContact(value: String) {
        val uri = if (value.contains('@') && !value.contains("://")) Uri.parse("mailto:$value") else Uri.parse(value)
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, uri)) }
            .onFailure { Toast.makeText(this, R.string.action_export_err, Toast.LENGTH_SHORT).show() }
    }
}
