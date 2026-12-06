package tkm.vitamin.vpn.ui

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import tkm.vitamin.vpn.R

/**
 * The warning shown before a new key is entered while the current one still has time left:
 * a new key replaces the old one, its time is not added to what is left.
 */
object LicenseKeyDialog {

    private const val ACCENT_START = 0xFF7C6BF2.toInt()
    private const val ACCENT_END = 0xFF4FACFE.toInt()

    fun show(activity: Activity, remaining: String, until: String, onConfirm: () -> Unit) {
        val density = activity.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        val text = MobilePalette.text
        val muted = MobilePalette.muted

        fun label(value: String, size: Float, color: Int, bold: Boolean = false, spacing: Float = 0f) = TextView(activity).apply {
            this.text = value
            setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
            setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
            if (spacing != 0f) letterSpacing = spacing
            gravity = Gravity.CENTER_HORIZONTAL
        }

        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(20), dp(24), dp(20))
        }

        // A key on a gradient disc: the icon of what the dialog is about.
        val icon = ImageView(activity).apply {
            setImageResource(R.drawable.ic_activation_key)
            setColorFilter(Color.WHITE)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                colors = intArrayOf(ACCENT_START, ACCENT_END)
            }
            setPadding(dp(14), dp(14), dp(14), dp(14))
        }
        column.addView(icon, LinearLayout.LayoutParams(dp(60), dp(60)))

        column.addView(label(activity.getString(R.string.license_new_key_title), 20f, text, bold = true).apply {
            setPadding(0, dp(16), 0, 0)
        })

        // What the user is about to give up, as a figure of its own.
        val left = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            background = GradientDrawable().apply {
                setColor(MobilePalette.well)
                cornerRadius = dp(18).toFloat()
            }
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }
        left.addView(label(activity.getString(R.string.license_new_key_left), 11f, muted, bold = true, spacing = 0.12f))
        left.addView(label(remaining, 24f, text, bold = true).apply { setPadding(0, dp(4), 0, 0) })
        left.addView(label(activity.getString(R.string.license_new_key_until, until), 13f, muted).apply { setPadding(0, dp(2), 0, 0) })
        column.addView(left, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(16) })

        fun paragraph(value: String) = label(value, 14f, muted).apply {
            gravity = Gravity.START
            setLineSpacing(dp(3).toFloat(), 1f)
            setPadding(0, dp(12), 0, 0)
        }
        column.addView(paragraph(activity.getString(R.string.license_new_key_message)))
        column.addView(paragraph(activity.getString(R.string.license_new_key_advice)))
        column.addView(paragraph(activity.getString(R.string.license_new_key_keep)))

        val dialog = MobileAlertDialogBuilder(activity).setView(column).create()

        fun button(value: String, primary: Boolean, action: () -> Unit) = TextView(activity).apply {
            this.text = value
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            val shape = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                if (primary) {
                    colors = intArrayOf(ACCENT_START, ACCENT_END)
                    setTextColor(Color.WHITE)
                } else {
                    setColor(MobilePalette.well)
                    setTextColor(text)
                }
            }
            background = RippleDrawable(
                ColorStateList.valueOf(if (primary) Color.argb(70, 255, 255, 255) else ColorUtils.setAlphaComponent(text, 36)),
                shape,
                null,
            )
            isClickable = true
            setOnClickListener { action() }
        }
        column.addView(
            button(activity.getString(R.string.license_new_key_enter), primary = true) { dialog.dismiss(); onConfirm() },
            LinearLayout.LayoutParams(MATCH_PARENT, dp(50)).apply { topMargin = dp(20) },
        )
        column.addView(
            button(activity.getString(R.string.license_new_key_wait), primary = false) { dialog.dismiss() },
            LinearLayout.LayoutParams(MATCH_PARENT, dp(50)).apply { topMargin = dp(8) },
        )

        dialog.show()
    }
}
