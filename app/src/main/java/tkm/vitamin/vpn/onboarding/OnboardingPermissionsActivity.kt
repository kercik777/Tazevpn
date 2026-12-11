/*
 * Copyright © 2026 Vitamin VPN
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package tkm.vitamin.vpn.onboarding

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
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
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.graphics.ColorUtils
import androidx.core.view.WindowCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import tkm.vitamin.vpn.R
import tkm.vitamin.vpn.SagerNet
import tkm.vitamin.vpn.activation.ActivationActivity
import tkm.vitamin.vpn.activation.ActivationManager
import tkm.vitamin.vpn.database.DataStore
import tkm.vitamin.vpn.ui.MainActivity
import tkm.vitamin.vpn.ui.MobilePalette
import tkm.vitamin.vpn.ui.ThemedActivity
import tkm.vitamin.vpn.utils.BatteryOptimizations

/**
 * The first thing a new install sees: everything the app needs from Android, in the order it is
 * asked, and only after that the key activation screen. Nothing here is mandatory — the screen can
 * be left at any moment — but each row says honestly what the app loses without it.
 */
class OnboardingPermissionsActivity : ThemedActivity() {

    private val accentA = 0xFF7C6BF2.toInt()
    private val accentB = 0xFF4FACFE.toInt()
    private val good = 0xFF34C759.toInt()
    private val warn = 0xFFFFB020.toInt()

    private lateinit var progressView: TextView
    private val steps = ArrayList<Step>()
    private val notificationPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { refresh() }

    /** One card of the list: how it is checked, what it says, and what the action does. */
    private inner class Step(
        val done: () -> Boolean,
        val chip: () -> String,
        val actionText: () -> String,
        val action: () -> Unit,
    ) {
        lateinit var icon: ImageView
        lateinit var badge: TextView
        lateinit var actionView: TextView
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildContent())
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = MobilePalette.light
            isAppearanceLightNavigationBars = MobilePalette.light
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = continueToApp()
        })
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    // region screen

    private fun buildContent(): View {
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(4), dp(18), dp(18))
        }

        val header = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(26), 0, dp(10))
        }
        val logo = ImageView(this).apply {
            setImageResource(R.drawable.ic_activation_logo)
            setColorFilter(MobilePalette.text)
            background = halo(accentA)
            setPadding(dp(20), dp(20), dp(20), dp(20))
        }
        header.addView(logo, LinearLayout.LayoutParams(dp(84), dp(84)))
        header.addView(label(getString(R.string.onboarding_title), 24f, MobilePalette.text, true).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(16), 0, 0)
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        header.addView(label(getString(R.string.onboarding_subtitle), 13f, MobilePalette.muted).apply {
            gravity = Gravity.CENTER
            setLineSpacing(dp(4).toFloat(), 1f)
            setPadding(dp(6), dp(8), dp(6), 0)
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        column.addView(header, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        progressView = label("", 12f, MobilePalette.muted, true).apply {
            gravity = Gravity.CENTER
            letterSpacing = 0.06f
            setPadding(0, dp(4), 0, dp(14))
        }
        column.addView(progressView, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        column.addView(stepCard(
            R.drawable.ic_onboarding_bell,
            getString(R.string.onboarding_notifications_title),
            getString(R.string.onboarding_notifications_text),
            done = { notificationsGranted() },
            chip = {
                when {
                    !notificationsRequired() -> getString(R.string.onboarding_state_not_required)
                    notificationsGranted() -> getString(R.string.onboarding_state_granted)
                    else -> getString(R.string.onboarding_state_needed)
                }
            },
            actionText = { getString(R.string.onboarding_grant) },
            action = { askNotifications() },
        ))
        column.addView(stepCard(
            R.drawable.ic_onboarding_battery,
            getString(R.string.onboarding_battery_title),
            getString(R.string.onboarding_battery_text),
            done = { batteryGranted() },
            chip = {
                when (BatteryOptimizations.state(this)) {
                    BatteryOptimizations.State.UNRESTRICTED -> getString(R.string.onboarding_state_granted)
                    BatteryOptimizations.State.RESTRICTED -> getString(R.string.onboarding_state_restricted)
                    else -> getString(R.string.onboarding_state_needed)
                }
            },
            actionText = { getString(R.string.onboarding_grant) },
            action = { openBattery() },
        ))
        column.addView(stepCard(
            R.drawable.ic_onboarding_autostart,
            getString(R.string.onboarding_autostart_title),
            getString(R.string.onboarding_autostart_text),
            done = { Onboarding.autostartOpened(this) },
            chip = {
                if (Onboarding.autostartOpened(this)) getString(R.string.onboarding_state_opened)
                else getString(R.string.onboarding_state_manual)
            },
            actionText = { getString(R.string.onboarding_open_settings) },
            action = { openAutostart() },
        ))

        column.addView(label(getString(R.string.onboarding_note), 12f, MobilePalette.muted).apply {
            gravity = Gravity.CENTER
            setLineSpacing(dp(3).toFloat(), 1f)
            setPadding(dp(14), dp(14), dp(14), dp(2))
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        column.addView(
            primaryButton(getString(R.string.onboarding_continue)) { continueToApp() },
            LinearLayout.LayoutParams(MATCH_PARENT, dp(54)).apply { topMargin = dp(16) }
        )
        column.addView(label(getString(R.string.onboarding_skip), 13f, MobilePalette.muted, true).apply {
            gravity = Gravity.CENTER
            isClickable = true
            setPadding(dp(12), dp(14), dp(12), dp(12))
            setOnClickListener { continueToApp() }
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        val scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            background = Glow(
                MobilePalette.background,
                ColorUtils.setAlphaComponent(accentA, 52),
                dp(460).toFloat()
            )
            // ScrollView is a FrameLayout and declares no LayoutParams of its own.
            addView(column, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        ViewCompat.setOnApplyWindowInsetsListener(scroll) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        return scroll
    }

    private fun stepCard(
        iconRes: Int,
        title: String,
        description: String,
        done: () -> Boolean,
        chip: () -> String,
        actionText: () -> String,
        action: () -> Unit,
    ): View {
        val step = Step(done, chip, actionText, action)
        val card = card()

        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        step.icon = ImageView(this).apply {
            setImageResource(iconRes)
            setColorFilter(MobilePalette.text)
            setPadding(dp(10), dp(10), dp(10), dp(10))
        }
        top.addView(step.icon, LinearLayout.LayoutParams(dp(40), dp(40)))
        top.addView(label(title, 16f, MobilePalette.text, true).apply {
            setPadding(dp(12), 0, dp(8), 0)
        }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        step.badge = label("", 10f, MobilePalette.muted, true).apply {
            letterSpacing = 0.05f
            gravity = Gravity.CENTER
            setPadding(dp(9), dp(5), dp(9), dp(5))
        }
        top.addView(step.badge, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        card.addView(top, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        card.addView(label(description, 13f, MobilePalette.muted).apply {
            setLineSpacing(dp(4).toFloat(), 1f)
            setPadding(0, dp(10), 0, 0)
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        step.actionView = label("", 13f, MobilePalette.text, true).apply {
            gravity = Gravity.CENTER
            isClickable = true
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setOnClickListener { step.action() }
        }
        card.addView(step.actionView, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = dp(12)
        })

        steps.add(step)
        return card
    }

    private fun refresh() {
        if (!::progressView.isInitialized) return
        var ready = 0
        for (step in steps) {
            val done = step.done()
            if (done) ready++
            val tone = if (done) good else warn
            step.icon.setColorFilter(if (done) good else MobilePalette.text)
            step.icon.background = halo(if (done) good else accentA)
            step.badge.text = step.chip()
            step.badge.setTextColor(tone)
            step.badge.background = rounded(ColorUtils.setAlphaComponent(tone, 34), 12)
            step.actionView.text = step.actionText()
            step.actionView.visibility = if (done) View.GONE else View.VISIBLE
            step.actionView.background = rounded(MobilePalette.well, 14)
        }
        progressView.text = getString(R.string.onboarding_progress, ready, steps.size)
    }

    /** Leaves for the key screen, or straight into the app when the key is already there. */
    private fun continueToApp() {
        Onboarding.markDone(this)
        val next = if (ActivationManager.isActive(this)) {
            MainActivity::class.java
        } else {
            ActivationActivity::class.java
        }
        startActivity(
            Intent(this, next).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        finish()
    }

    // endregion

    // region permissions

    private fun notificationsRequired(): Boolean = Build.VERSION.SDK_INT >= 33 && !SagerNet.isTv

    private fun notificationsGranted(): Boolean =
        !notificationsRequired() || ContextCompat.checkSelfPermission(
            this, Manifest.permission.POST_NOTIFICATIONS
        ) == PackageManager.PERMISSION_GRANTED

    private fun askNotifications() {
        if (!notificationsRequired()) return
        try {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } catch (_: Exception) {
            // A form that cannot ask any more: the system settings page is the only way left.
            BatteryOptimizations.launch(this, BatteryOptimizations.detailsIntent(this))
        }
    }

    private fun batteryGranted(): Boolean =
        BatteryOptimizations.state(this) == BatteryOptimizations.State.UNRESTRICTED

    private fun openBattery() {
        BatteryOptimizations.launch(this, BatteryOptimizations.actionIntent(this))
        refresh()
    }

    /**
     * Auto start is a vendor switch with no public API behind it, so the row warns about it and
     * takes the user to the system page; it is marked as seen, never as granted.
     */
    private fun openAutostart() {
        if (BatteryOptimizations.launch(this, BatteryOptimizations.detailsIntent(this))) {
            Onboarding.markAutostartOpened(this)
        }
        refresh()
    }

    // endregion

    // region views

    private fun dp(value: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value.toFloat(), resources.displayMetrics).toInt()

    private fun label(text: String, size: Float, color: Int, bold: Boolean = false) = TextView(this).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
        setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun card(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(16), dp(16), dp(16), dp(16))
        background = rounded(MobilePalette.surface, MobilePalette.cardDp)
        layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            bottomMargin = dp(12)
        }
    }

    private fun primaryButton(text: String, onClick: () -> Unit) = TextView(this).apply {
        this.text = text
        gravity = Gravity.CENTER
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        setTextColor(if (ColorUtils.calculateLuminance(accentA) > 0.5) Color.BLACK else Color.WHITE)
        setTypeface(typeface, Typeface.BOLD)
        background = GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(accentA, accentB)
        ).apply { cornerRadius = dp(18).toFloat() }
        isClickable = true
        setOnClickListener { onClick() }
    }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        shape = GradientDrawable.RECTANGLE
        setColor(color)
        cornerRadius = dp(radius).toFloat()
    }

    private fun halo(color: Int) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(ColorUtils.setAlphaComponent(color, 40))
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

    // endregion
}

/**
 * The state of the first start: one screen, asked once, before anything else.
 */
object Onboarding {

    private const val PREFS = "first_start"
    private const val KEY_SHOWN = "prompts_shown"
    private const val KEY_AUTOSTART = "onboarding_autostart_opened"

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Whether this install has already been through the screen. */
    fun isDone(context: Context): Boolean = prefs(context).getBoolean(KEY_SHOWN, false)

    /**
     * The screen belongs to a first start only: an install that already has a working key, or one
     * that has seen this screen, goes straight where it used to go.
     */
    fun shouldRun(context: Context): Boolean = !isDone(context) && !ActivationManager.isActive(context)

    fun autostartOpened(context: Context): Boolean = prefs(context).getBoolean(KEY_AUTOSTART, false)

    fun markAutostartOpened(context: Context) {
        prefs(context).edit().putBoolean(KEY_AUTOSTART, true).apply()
    }

    /** Called when the screen is left, either way: it must not come back. */
    fun markDone(context: Context) {
        prefs(context).edit().putBoolean(KEY_SHOWN, true).apply()
        // The battery exemption was offered here, so the older prompt has nothing left to ask.
        DataStore.batteryPromptShown = true
    }
}
