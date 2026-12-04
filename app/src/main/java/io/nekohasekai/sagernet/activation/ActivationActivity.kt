package tkm.vitamin.vpn.activation

import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.RadialGradient
import android.graphics.Rect
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.net.Uri
import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import tkm.vitamin.vpn.R
import tkm.vitamin.vpn.SagerNet
import tkm.vitamin.vpn.config.AppConfig
import tkm.vitamin.vpn.ui.MainActivity
import tkm.vitamin.vpn.ui.MobilePalette
import tkm.vitamin.vpn.ui.ThemedActivity

/**
 * The screen of an app without a valid key, and the screen for a new key while the current one is still running:
 * the device code, the key field, where a key comes from and the developer's contacts.
 */
class ActivationActivity : ThemedActivity() {

    private lateinit var deviceIdView: TextView
    private lateinit var keyInput: EditText
    private lateinit var messageView: TextView

    private val accentStart = 0xFF7C6BF2.toInt()
    private val accentEnd = 0xFF4FACFE.toInt()
    private val danger = 0xFFFF5A5F.toInt()
    private val warning = 0xFFFFB020.toInt()
    private val success = 0xFF34C759.toInt()

    /** One way to reach the developer: a name, its link (empty until the developer sets it) and an icon. */
    private class Contact(val name: String, val link: String, val icon: Int, val color: Int)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val renew = intent.getBooleanExtra(EXTRA_RENEW, false)
        val status = ActivationManager.status(this)
        // A key is active: there is nothing to activate, unless a new key was asked for.
        if (!renew && status.isActive) {
            openMain()
            return
        }
        setContentView(buildContent(renew, status))
        // The status bar sits on this screen's own background, whatever the theme's toolbar colour is.
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = MobilePalette.light
            isAppearanceLightNavigationBars = MobilePalette.light
        }
        // The key that was here has run out.
        if (status.state == ActivationManager.State.EXPIRED) {
            showMessage(status.message.ifEmpty { getString(R.string.activation_expired) }, danger)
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
        val input = keyInput.text?.toString().orEmpty()
        if (input.isBlank()) {
            showMessage(getString(R.string.activation_key_hint), danger)
            return
        }
        when (val result = ActivationManager.activate(this, input)) {
            is ActivationManager.ActivationResult.Failure -> showMessage(result.message, danger)
            is ActivationManager.ActivationResult.AlreadyActive ->
                showMessage(getString(R.string.activation_not_longer, result.time.text), warning)
            is ActivationManager.ActivationResult.Activated -> {
                Toast.makeText(this, getString(R.string.activation_activated, result.time.text), Toast.LENGTH_LONG).show()
                openMain()
            }
        }
    }

    private fun showMessage(text: String, color: Int) {
        messageView.text = text
        messageView.setTextColor(color)
        messageView.background = shape(ColorUtils.setAlphaComponent(color, 30), 14)
        messageView.visibility = View.VISIBLE
    }

    private fun copyDeviceCode() {
        val copied = SagerNet.trySetPrimaryClip(deviceIdView.text.toString())
        Toast.makeText(this, if (copied) R.string.activation_copied else R.string.action_export_err, Toast.LENGTH_SHORT).show()
    }

    private fun pasteKey() {
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        if (!clipboard.hasPrimaryClip() || clipboard.primaryClipDescription?.hasMimeType(ClipDescription.MIMETYPE_TEXT_PLAIN) != true) {
            Toast.makeText(this, R.string.activation_paste_empty, Toast.LENGTH_SHORT).show()
            return
        }
        val text = clipboard.primaryClip?.getItemAt(0)?.coerceToText(this)?.toString().orEmpty()
        if (text.isBlank()) {
            Toast.makeText(this, R.string.activation_paste_empty, Toast.LENGTH_SHORT).show()
            return
        }
        keyInput.setText(text.trim())
        keyInput.setSelection(keyInput.text?.length ?: 0)
        messageView.visibility = View.GONE
    }

    private fun openContact(value: String) {
        val uri = if (value.contains('@') && !value.contains("://")) Uri.parse("mailto:$value") else Uri.parse(value)
        runCatching { startActivity(Intent(Intent.ACTION_VIEW, uri)) }
            .onFailure { Toast.makeText(this, R.string.action_export_err, Toast.LENGTH_SHORT).show() }
    }

    // ------------------------------------------------------------------------------------------------ view

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun shape(color: Int, radiusDp: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp).toFloat()
    }

    private fun label(text: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    /** The small heading of a block inside a card. */
    private fun heading(text: String) = label(text, 11f, MobilePalette.muted, bold = true).apply {
        letterSpacing = 0.12f
        isAllCaps = true
    }

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = MobilePalette.cardShape(this@ActivationActivity)
        setPadding(dp(20), dp(18), dp(20), dp(18))
    }

    private fun button(text: String, onClick: () -> Unit) = TextView(this).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        setTypeface(typeface, Typeface.BOLD)
        setTextColor(Color.WHITE)
        gravity = Gravity.CENTER
        background = RippleDrawable(
            ColorStateList.valueOf(Color.argb(70, 255, 255, 255)),
            GradientDrawable().apply {
                colors = intArrayOf(accentStart, accentEnd)
                cornerRadius = dp(16).toFloat()
            },
            null,
        )
        isClickable = true
        setOnClickListener { onClick() }
    }

    private fun contacts() = listOf(
        Contact(getString(R.string.activation_telegram), AppConfig.TELEGRAM_URL, R.drawable.ic_activation_telegram, 0xFF2AABEE.toInt()),
        Contact(getString(R.string.activation_imo), AppConfig.IMO_URL, R.drawable.ic_activation_imo, 0xFF3D7BFF.toInt()),
        Contact(getString(R.string.activation_whatsapp), AppConfig.WHATSAPP_URL, R.drawable.ic_activation_whatsapp, 0xFF25D366.toInt()),
        Contact(getString(R.string.activation_email), AppConfig.EMAIL, R.drawable.ic_activation_email, 0xFFEA4335.toInt()),
    )

    private fun contactRow(contact: Contact): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = shape(MobilePalette.well, 18)
            setPadding(dp(12), dp(8), dp(12), dp(8))
            isClickable = true
            setOnClickListener {
                if (contact.link.isBlank()) Toast.makeText(this@ActivationActivity, R.string.activation_contact_soon, Toast.LENGTH_SHORT).show()
                else openContact(contact.link)
            }
        }
        val icon = ImageView(this).apply {
            setImageResource(contact.icon)
            setColorFilter(Color.WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(contact.color)
            }
            setPadding(dp(9), dp(9), dp(9), dp(9))
        }
        row.addView(icon, LinearLayout.LayoutParams(dp(40), dp(40)))
        val names = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, 0, 0)
        }
        names.addView(label(contact.name, 15f, MobilePalette.text, bold = true))
        names.addView(
            label(
                getString(if (contact.link.isBlank()) R.string.activation_contact_soon else R.string.activation_contact_open),
                12f,
                MobilePalette.muted,
            )
        )
        row.addView(names, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        if (contact.link.isNotBlank()) {
            row.addView(
                ImageView(this).apply {
                    setImageResource(R.drawable.ic_activation_arrow)
                    setColorFilter(MobilePalette.muted)
                },
                LinearLayout.LayoutParams(dp(22), dp(22)),
            )
        }
        return row
    }

    private fun buildContent(renew: Boolean, status: ActivationManager.Status): View {
        val textColor = MobilePalette.text
        val mutedColor = MobilePalette.muted
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(12), dp(20), dp(28))
        }

        // The monogram of the app, its name and what this screen is for.
        val logo = ImageView(this).apply {
            setImageResource(R.drawable.ic_activation_logo)
            background = GradientDrawable().apply {
                setColor(0xFF0B0B0E.toInt())
                cornerRadius = dp(24).toFloat()
                setStroke(dp(1).coerceAtLeast(1), MobilePalette.outline)
            }
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        column.addView(logo, LinearLayout.LayoutParams(dp(84), dp(84)).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            topMargin = dp(20)
        })
        column.addView(label(getString(R.string.activation_app_name), 28f, textColor, bold = true).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(14), 0, 0)
        })
        column.addView(
            label(getString(if (renew) R.string.activation_subtitle_renew else R.string.activation_subtitle), 14f, mutedColor).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(0, dp(4), 0, dp(24))
            }
        )

        // A new key while the current one still runs: what is left of it, and what a new key does to it.
        val time = status.time
        if (renew && status.isActive && time != null) {
            val notice = card()
            notice.addView(heading(getString(R.string.activation_remaining_label)))
            notice.addView(label(time.text, 24f, textColor, bold = true).apply { setPadding(0, dp(6), 0, 0) })
            notice.addView(
                label(getString(R.string.activation_renew_note), 13f, mutedColor).apply {
                    setLineSpacing(dp(3).toFloat(), 1f)
                    setPadding(0, dp(6), 0, 0)
                }
            )
            column.addView(notice, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(14) })
        }

        // The code the developer issues a key for.
        val deviceCard = card()
        deviceCard.addView(heading(getString(R.string.activation_device_id)))
        val deviceRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, 0)
        }
        deviceIdView = TextView(this).apply {
            this.text = ActivationManager.deviceCode(this@ActivationActivity)
            typeface = Typeface.MONOSPACE
            setTypeface(typeface, Typeface.BOLD)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setTextColor(textColor)
            letterSpacing = 0.06f
            setTextIsSelectable(true)
        }
        deviceRow.addView(deviceIdView, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        val copy = ImageView(this).apply {
            setImageResource(R.drawable.ic_activation_copy)
            setColorFilter(textColor)
            background = shape(MobilePalette.well, 22)
            setPadding(dp(11), dp(11), dp(11), dp(11))
            isClickable = true
            setOnClickListener { copyDeviceCode() }
        }
        deviceRow.addView(copy, LinearLayout.LayoutParams(dp(44), dp(44)))
        deviceCard.addView(deviceRow)
        deviceCard.addView(
            label(getString(R.string.activation_device_hint), 13f, mutedColor).apply {
                setLineSpacing(dp(3).toFloat(), 1f)
                setPadding(0, dp(10), 0, 0)
            }
        )
        column.addView(deviceCard, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(14) })

        // The key itself.
        val keyCard = card()
        val keyHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        keyHeader.addView(heading(getString(R.string.activation_key)), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        keyHeader.addView(
            label(getString(R.string.activation_paste), 12f, mutedColor, bold = true).apply {
                setPadding(dp(12), dp(6), dp(12), dp(6))
                background = shape(MobilePalette.well, 14)
                isClickable = true
                setOnClickListener { pasteKey() }
            }
        )
        keyCard.addView(keyHeader)
        keyInput = EditText(this).apply {
            hint = getString(R.string.activation_key_hint)
            setHintTextColor(mutedColor)
            setTextColor(textColor)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            minLines = 4
            maxLines = 8
            gravity = Gravity.TOP or Gravity.START
            typeface = Typeface.MONOSPACE
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            backgroundTintList = null
            background = shape(MobilePalette.well, 16)
            setPadding(dp(14), dp(12), dp(14), dp(12))
            MobilePalette.tintCursor(this)
        }
        keyCard.addView(keyInput, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) })
        messageView = TextView(this).apply {
            visibility = View.GONE
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setLineSpacing(dp(2).toFloat(), 1f)
            setPadding(dp(12), dp(10), dp(12), dp(10))
        }
        keyCard.addView(messageView, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) })
        keyCard.addView(
            button(getString(R.string.activation_activate)) { activate() },
            LinearLayout.LayoutParams(MATCH_PARENT, dp(54)).apply { topMargin = dp(14) },
        )
        column.addView(keyCard, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(14) })

        // Where a key comes from, and the ways to reach the developer.
        val whereCard = card()
        whereCard.addView(label(getString(R.string.activation_where_title), 17f, textColor, bold = true))
        whereCard.addView(
            label(getString(R.string.activation_where_text), 14f, mutedColor).apply {
                setLineSpacing(dp(3).toFloat(), 1f)
                setPadding(0, dp(6), 0, dp(6))
            }
        )
        for (contact in contacts()) {
            whereCard.addView(contactRow(contact), LinearLayout.LayoutParams(MATCH_PARENT, dp(60)).apply { topMargin = dp(8) })
        }
        column.addView(whereCard)

        column.addView(
            label(getString(R.string.activation_offline_note), 12f, mutedColor).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(8), dp(18), dp(8), 0)
            }
        )

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            isVerticalScrollBarEnabled = false
            background = Glow(MobilePalette.background, ColorUtils.setAlphaComponent(accentStart, 52), dp(460).toFloat())
            addView(column, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val keyboard = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, keyboard))
            insets
        }
        return scroll
    }

    /** A flat screen colour with one soft glow at the top, behind the cards. */
    private class Glow(private val base: Int, private val glow: Int, private val radius: Float) : Drawable() {
        private val flat = Paint().apply { color = base }
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun onBoundsChange(bounds: Rect) {
            paint.shader = RadialGradient(
                bounds.exactCenterX(),
                bounds.top.toFloat(),
                radius,
                glow,
                Color.TRANSPARENT,
                Shader.TileMode.CLAMP,
            )
        }

        override fun draw(canvas: Canvas) {
            if (bounds.isEmpty) return
            canvas.drawRect(bounds, flat)
            canvas.drawRect(bounds, paint)
        }

        override fun setAlpha(alpha: Int) {}
        override fun setColorFilter(colorFilter: ColorFilter?) {}
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = PixelFormat.OPAQUE
    }

    companion object {
        private const val EXTRA_RENEW = "renew"

        /** Opens the screen for a new key while the current one is still active. */
        fun renewIntent(context: Context) = Intent(context, ActivationActivity::class.java).putExtra(EXTRA_RENEW, true)
    }
}
