package tkm.vitamin.vpn.ui

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.os.SystemClock
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import androidx.core.content.ContextCompat
import tkm.vitamin.license.LicenseKeys
import tkm.vitamin.vpn.R
import tkm.vitamin.vpn.activation.ActivationActivity
import tkm.vitamin.vpn.activation.ActivationManager
import tkm.vitamin.vpn.databinding.LayoutLicenseBarBinding

/**
 * The time left of the key: its words, the day it ends on, the bar and the way to a new key. The card around it is
 * the home screen's, the one that holds the connect button, so it is drawn on that card rather than in its own.
 */
class LicenseCardView(context: Context) : LinearLayout(context) {

    private val ui = LayoutLicenseBarBinding.inflate(LayoutInflater.from(context), this)
    private var checkedAt = 0L

    init {
        // The words, the warning and the bar stand one under another; a frame would stack them on top of each other.
        orientation = LinearLayout.VERTICAL
        val density = resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        ui.licenseTitle.setTextColor(MobilePalette.text)
        ui.licenseUntil.setTextColor(MobilePalette.muted)
        ui.licenseActivate.setTextColor(MobilePalette.text)
        ui.licenseActivate.background = MobilePalette.subscriptionActionShape(context, verticalInsetDp = 2)
        ContextCompat.getDrawable(context, R.drawable.ic_baseline_vpn_key_24)?.mutate()?.apply {
            setTint(MobilePalette.text)
            setBounds(0, 0, dp(16), dp(16))
        }?.let { ui.licenseActivate.setCompoundDrawablesRelative(it, null, null, null) }
        ui.licenseActivate.setOnClickListener { askNewKey() }
        update(force = true)
    }

    /**
     * Reads the key, at most every few seconds: checking the signature on every tick of the clock would cost more
     * than the words it changes. The bar and the words change by hours and days, not by seconds.
     */
    fun update(force: Boolean = false) {
        val now = SystemClock.elapsedRealtime()
        if (!force && now - checkedAt < 15_000L) return
        checkedAt = now
        val status = ActivationManager.status(context)
        val payload = status.payload
        val time = status.time
        if (payload == null || time == null) {
            ui.licenseTitle.text = context.getString(R.string.license_no_key)
            ui.licenseTitle.setTextColor(MobilePalette.text)
            ui.licenseUntil.text = ""
            ui.licenseWarning.visibility = View.GONE
            ui.licenseProgress.setProgress(0f)
            ui.licenseProgress.setColors(0xFF7C6BF2.toInt(), 0xFF4FACFE.toInt())
            ui.licenseDot.background = dotColor(0xFF8E8E96.toInt())
            return
        }
        val total = LicenseKeys.totalMillis(payload)
        ui.licenseProgress.setProgress(time.millisLeft.coerceIn(0, total).toFloat() / total.toFloat())
        // A key that works through a date counts whole days; an hour key counts hours and minutes.
        ui.licenseTitle.text = if (!time.exact && time.days <= 0) context.getString(R.string.license_last_day) else time.text
        ui.licenseUntil.text = context.getString(R.string.license_until, LicenseKeys.deadlineText(payload))
        val lastDay = time.millisLeft <= 86_400_000L
        val soon = time.millisLeft <= 3 * 86_400_000L
        val stateColor = when {
            lastDay -> 0xFFFF5A5F.toInt()
            soon -> 0xFFFFB020.toInt()
            else -> 0xFF34C759.toInt()
        }
        // The state is the dot and, when the key is about to end, the colour of the time left.
        ui.licenseDot.background = dotColor(stateColor)
        ui.licenseTitle.setTextColor(if (soon) stateColor else MobilePalette.text)
        ui.licenseWarning.setTextColor(stateColor)
        ui.licenseWarning.text = context.getString(if (lastDay) R.string.license_warning_today else R.string.license_warning)
        ui.licenseWarning.visibility = if (soon) View.VISIBLE else View.GONE
        if (soon) ui.licenseProgress.setColors(stateColor, 0xFFFF7A59.toInt())
        else ui.licenseProgress.setColors(0xFF7C6BF2.toInt(), 0xFF4FACFE.toInt())
    }

    private fun dotColor(color: Int) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
    }

    /** A new key replaces the current one instead of adding to it, so the user is told before the key is entered. */
    private fun askNewKey() {
        val status = ActivationManager.status(context)
        val time = status.time
        val until = status.payload?.let { LicenseKeys.deadlineText(it) }.orEmpty()
        val activity = context.findActivity() ?: return
        if (time == null) {
            activity.startActivity(android.content.Intent(activity, ActivationActivity::class.java))
            return
        }
        LicenseKeyDialog.show(activity, time.text, until) {
            activity.startActivity(ActivationActivity.renewIntent(activity))
        }
    }
}

/** The activity a view is drawn in, for the dialogs and screens a press opens. */
internal fun Context.findActivity(): android.app.Activity? {
    var current: Context? = this
    while (current is android.content.ContextWrapper) {
        if (current is android.app.Activity) return current
        current = current.baseContext
    }
    return current as? android.app.Activity
}
