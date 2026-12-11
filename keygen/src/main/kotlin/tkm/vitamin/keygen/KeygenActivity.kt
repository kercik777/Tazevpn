package tkm.vitamin.keygen

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat

/**
 * The look the tool's screens share: black or white, glass cards, one lilac-to-blue accent, and the small
 * builders each screen composes its content from. The screens themselves are the issue screen, the keys and
 * the history.
 */
open class KeygenActivity : AppCompatActivity() {

    protected enum class ButtonStyle { PRIMARY, SECONDARY, DANGER, SMALL }

    protected val night get() = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
    protected val backgroundColor get() = if (night) 0xFF000000.toInt() else 0xFFFFFFFF.toInt()
    protected val cardColor get() = if (night) 0xFF151518.toInt() else 0xFFF3F3F6.toInt()
    protected val wellColor get() = if (night) 0x16FFFFFF else 0x12000000
    protected val textColor get() = if (night) 0xFFF5F5F7.toInt() else 0xFF0A0A0B.toInt()
    protected val mutedColor get() = if (night) 0xFF8E8E96.toInt() else 0xFF696970.toInt()
    protected val outlineColor get() = ColorUtils.setAlphaComponent(mutedColor, 48)
    protected val accentStart = 0xFF7C6BF2.toInt()
    protected val accentEnd = 0xFF4FACFE.toInt()
    protected val danger = 0xFFFF5A5F.toInt()
    protected val warning = 0xFFFFB020.toInt()
    protected val success = 0xFF34C759.toInt()

    /** The window colours and the status bar icons, after the content is set. */
    protected fun applyTheme() {
        window.statusBarColor = backgroundColor
        window.navigationBarColor = backgroundColor
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !night
            isAppearanceLightNavigationBars = !night
        }
    }

    /** The screen itself: one column of cards, scrolled, with the system bars kept clear of it. */
    protected fun screenView(column: LinearLayout): View = ScrollView(this).apply {
        isFillViewport = true
        isVerticalScrollBarEnabled = false
        setBackgroundColor(backgroundColor)
        addView(column, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        ViewCompat.setOnApplyWindowInsetsListener(this) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            val keyboard = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            view.setPadding(bars.left, bars.top, bars.right, maxOf(bars.bottom, keyboard))
            insets
        }
    }

    protected fun column() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(8), dp(16), dp(24))
    }

    /** The row a screen starts with: its name, and on the right the buttons that lead elsewhere. */
    protected fun topBar(title: String, vararg actions: View): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, dp(12))
        }
        row.addView(label(title, 20f, textColor, bold = true), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        for (action in actions) {
            row.addView(action, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(8) })
        }
        return row
    }

    protected fun messageView() = TextView(this).apply {
        visibility = View.GONE
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        setLineSpacing(dp(2).toFloat(), 1f)
        setPadding(dp(14), dp(12), dp(14), dp(12))
    }

    protected fun showMessage(view: TextView, text: String, error: Boolean) {
        val color = if (error) danger else success
        view.text = text
        view.setTextColor(color)
        view.background = shape(ColorUtils.setAlphaComponent(color, 30), 16)
        view.visibility = View.VISIBLE
    }

    protected fun confirm(title: String, message: String, action: () -> Unit) {
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(24), dp(24), dp(20))
        }
        body.addView(label(title, 19f, textColor, bold = true))
        body.addView(
            label(message, 14f, mutedColor).apply {
                setLineSpacing(dp(3).toFloat(), 1f)
                setPadding(0, dp(10), 0, dp(20))
            }
        )
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val dialog = AlertDialog.Builder(this).setView(body).create()
        buttons.addView(
            button(getString(R.string.cancel), ButtonStyle.SECONDARY) { dialog.dismiss() },
            LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(8) },
        )
        buttons.addView(
            button(getString(R.string.yes), ButtonStyle.PRIMARY) { dialog.dismiss(); action() },
            LinearLayout.LayoutParams(0, dp(48), 1f),
        )
        body.addView(buttons, LinearLayout.LayoutParams(MATCH_PARENT, dp(48)))
        dialog.show()
        dialog.window?.setBackgroundDrawable(shape(cardColor, 28))
        dialog.window?.setLayout((resources.displayMetrics.widthPixels * 0.88).toInt(), WRAP_CONTENT)
    }

    protected fun copy(text: String) {
        if (text.isEmpty()) {
            toast(R.string.nothing_to_copy)
            return
        }
        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        clipboard.setPrimaryClip(ClipData.newPlainText(null, text))
        toast(R.string.copied)
    }

    protected fun toast(@StringRes res: Int) = Toast.makeText(this, res, Toast.LENGTH_SHORT).show()

    protected fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    protected fun shape(color: Int, radiusDp: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(radiusDp).toFloat()
    }

    protected fun gradient(radiusDp: Int) = GradientDrawable().apply {
        colors = intArrayOf(accentStart, accentEnd)
        cornerRadius = dp(radiusDp).toFloat()
    }

    protected fun label(text: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    /** The small heading of a block inside a card. */
    protected fun heading(text: String) = label(text, 11f, mutedColor, bold = true).apply {
        letterSpacing = 0.12f
        isAllCaps = true
    }

    protected fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        background = GradientDrawable().apply {
            setColor(cardColor)
            cornerRadius = dp(26).toFloat()
            setStroke(dp(1).coerceAtLeast(1), outlineColor)
        }
        setPadding(dp(18), dp(14), dp(18), dp(16))
    }

    protected fun button(text: String, style: ButtonStyle, onClick: () -> Unit) = TextView(this).apply {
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

    protected fun field(hint: String, numeric: Boolean) = EditText(this).apply {
        this.hint = hint
        setHintTextColor(mutedColor)
        setTextColor(textColor)
        inputType = if (numeric) android.text.InputType.TYPE_CLASS_NUMBER
        else android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
        backgroundTintList = null
        background = shape(wellColor, 14)
        setPadding(dp(14), dp(12), dp(14), dp(12))
        minimumHeight = dp(50)
    }

    /** A long value (a key) in a well of its own, ready to be selected or copied. */
    protected fun mono(text: String) = TextView(this).apply {
        this.text = text
        typeface = Typeface.MONOSPACE
        setTextIsSelectable(true)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        setTextColor(textColor)
        setLineSpacing(dp(2).toFloat(), 1f)
        background = shape(wellColor, 12)
        setPadding(dp(12), dp(10), dp(12), dp(10))
    }

    /** A label with a small action on its right, e.g. the name of a key and the button that copies it. */
    protected fun labelRow(title: String, action: String, onClick: () -> Unit) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, dp(12), 0, dp(6))
        addView(heading(title), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        addView(button(action, ButtonStyle.SMALL, onClick))
    }

    /** A pill that switches something on: the chosen one wears the gradient, the rest sit in the well colour. */
    protected fun chip(text: String, selected: Boolean, onClick: () -> Unit) = TextView(this).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        setPadding(dp(14), dp(8), dp(14), dp(8))
        isClickable = true
        setOnClickListener { onClick() }
        if (selected) {
            setTextColor(Color.WHITE)
            background = gradient(16)
        } else {
            setTextColor(textColor)
            background = RippleDrawable(
                ColorStateList.valueOf(ColorUtils.setAlphaComponent(textColor, 30)),
                shape(wellColor, 16),
                null,
            )
        }
    }

    /** A row of chips that scrolls sideways when the screen is narrow. */
    protected fun chipRow(items: List<View>): View {
        val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        for (item in items) {
            row.addView(item, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(8) })
        }
        return HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            addView(row, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }
    }
}
