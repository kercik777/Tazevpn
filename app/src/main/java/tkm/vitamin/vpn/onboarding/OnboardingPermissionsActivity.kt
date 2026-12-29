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
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.TextUtils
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
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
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
 * The first thing a new install sees: everything the app needs from Android, one card per permission, and only after
 * that the key activation screen. The three cards sit above a single button, which walks the list: it asks for the
 * first thing that is still missing, and turns into "Continue" once nothing is left. Nothing is mandatory — the
 * screen can be left at any moment — but each card says what the app loses without it.
 */
class OnboardingPermissionsActivity : ThemedActivity() {

    private val accentA = 0xFF7C6BF2.toInt()
    private val accentB = 0xFF4FACFE.toInt()
    private val good = 0xFF34C759.toInt()
    private val warn = 0xFFFFB020.toInt()

    private lateinit var progressView: TextView
    private lateinit var primaryView: TextView
    private val steps = ArrayList<Step>()

    private val notificationPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        // A form that will not ask again leaves the card unresolved: the system page is the only way left.
        if (!granted && notificationsRequired() &&
            !shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)
        ) {
            openNotificationSettings()
        }
        refresh()
    }

    /** One card: how its state is read, how the chip is worded, and what tapping it does. */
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
            setPadding(dp(18), dp(12), dp(18), dp(16))
        }

        val hero = FrameLayout(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                intArrayOf(accentA, 0xFF5B63D8.toInt(), accentB),
            ).apply { cornerRadius = dp(30).toFloat() }
            setPadding(dp(22), dp(20), dp(22), dp(20))
            minimumHeight = dp(248)
        }
        // Soft orbit shapes give the welcome panel depth without a bitmap or sacrificing legibility.
        hero.addView(View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(28, 255, 255, 255))
            }
        }, FrameLayout.LayoutParams(dp(150), dp(150), Gravity.TOP or Gravity.END).apply {
            rightMargin = dp(-62)
            topMargin = dp(-68)
        })
        hero.addView(View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.argb(20, 255, 255, 255))
            }
        }, FrameLayout.LayoutParams(dp(92), dp(92), Gravity.BOTTOM or Gravity.END).apply {
            rightMargin = dp(4)
            bottomMargin = dp(-54)
        })

        val heroContent = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val top = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val brand = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        brand.addView(ImageView(this).apply {
            setImageResource(R.mipmap.ic_launcher)
            background = rounded(Color.WHITE, 16)
            setPadding(dp(5), dp(5), dp(5), dp(5))
            contentDescription = getString(R.string.app_name)
        }, LinearLayout.LayoutParams(dp(42), dp(42)))
        brand.addView(label(getString(R.string.onboarding_kicker), 11f, Color.WHITE, true).apply {
            letterSpacing = 0.12f
            setPadding(dp(11), 0, 0, 0)
        })
        top.addView(brand, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        top.addView(label(getString(R.string.onboarding_skip), 13f, Color.WHITE, true).apply {
            setPadding(dp(12), dp(9), dp(12), dp(9))
            background = rounded(ColorUtils.setAlphaComponent(Color.WHITE, 42), 18)
            isClickable = true
            setOnClickListener { continueToApp() }
        })
        heroContent.addView(top, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        heroContent.addView(label(getString(R.string.onboarding_title), 29f, Color.WHITE, true).apply {
            setLineSpacing(dp(2).toFloat(), 1f)
            setPadding(0, dp(23), dp(12), 0)
        })
        heroContent.addView(label(getString(R.string.onboarding_subtitle), 14f, ColorUtils.setAlphaComponent(Color.WHITE, 224)).apply {
            setLineSpacing(dp(4).toFloat(), 1f)
            setPadding(0, dp(8), dp(4), 0)
        })
        progressView = label("", 12f, Color.WHITE, true).apply {
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = rounded(ColorUtils.setAlphaComponent(Color.WHITE, 34), 16)
            letterSpacing = 0.02f
        }
        heroContent.addView(progressView, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(18) })
        hero.addView(heroContent, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        column.addView(hero, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(20) })

        column.addView(label(getString(R.string.onboarding_steps_title), 17f, MobilePalette.text, true).apply {
            setPadding(dp(2), 0, 0, dp(4))
        })
        column.addView(label(getString(R.string.onboarding_steps_summary), 13f, MobilePalette.muted).apply {
            setPadding(dp(2), 0, 0, dp(14))
        })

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

        val scroll = ScrollView(this).apply {
            isFillViewport = false
            isVerticalScrollBarEnabled = false
            addView(column, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }

        primaryView = primaryButton("") { primaryAction() }
        val bottom = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(10), dp(18), dp(14))
            addView(label(getString(R.string.onboarding_note), 11f, MobilePalette.muted).apply {
                gravity = Gravity.CENTER
                maxLines = 2
                setPadding(dp(8), 0, dp(8), dp(10))
            }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(primaryView, LinearLayout.LayoutParams(MATCH_PARENT, dp(58)))
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = Glow(
                MobilePalette.background,
                ColorUtils.setAlphaComponent(accentA, 52),
                dp(460).toFloat()
            )
            addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
            addView(bottom, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        return root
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
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(17), dp(16), dp(17), dp(15))
            background = RippleDrawable(
                ColorStateList.valueOf(ColorUtils.setAlphaComponent(accentA, 28)),
                rounded(MobilePalette.surface, 24),
                null,
            )
            isClickable = true
            isFocusable = true
            setOnClickListener { step.action() }
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                bottomMargin = dp(12)
            }
        }

        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        step.icon = ImageView(this).apply {
            setImageResource(iconRes)
            setColorFilter(accentA)
            setPadding(dp(10), dp(10), dp(10), dp(10))
            background = halo(accentA)
        }
        topRow.addView(step.icon, LinearLayout.LayoutParams(dp(48), dp(48)))

        val titleView = label(title, 17f, MobilePalette.text, true).apply {
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        topRow.addView(titleView, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f).apply {
            marginStart = dp(13)
            marginEnd = dp(8)
        })
        step.badge = label("", 10f, MobilePalette.muted, true).apply {
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(6), dp(10), dp(6))
        }
        topRow.addView(step.badge, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        card.addView(topRow)

        card.addView(label(description, 13f, MobilePalette.muted).apply {
            setLineSpacing(dp(3).toFloat(), 1f)
            setPadding(dp(2), dp(12), dp(2), dp(13))
        }, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        val actionPill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(9), dp(12), dp(9))
            background = rounded(ColorUtils.setAlphaComponent(accentA, if (MobilePalette.light) 22 else 42), 14)
            step.actionView = label(actionText() + "  ›", 13f, accentA, true)
            addView(step.actionView, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))
        }
        card.addView(actionPill, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT))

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
            step.actionView.text = if (done) step.chip() + "  ✓" else step.actionText() + "  ›"
            step.actionView.setTextColor(if (done) good else accentA)
        }
        progressView.text = getString(R.string.onboarding_progress, ready, steps.size)
        if (::primaryView.isInitialized) {
            // One button walks the list: the first thing still missing, and then the way on.
            val pending = steps.firstOrNull { !it.done() }
            primaryView.text = pending?.actionText() ?: getString(R.string.onboarding_continue)
        }
    }

    /** The button below the cards: the first missing permission, or the way to the key. */
    private fun primaryAction() {
        val pending = steps.firstOrNull { !it.done() }
        if (pending == null) continueToApp() else pending.action()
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
            openNotificationSettings()
        }
    }

    /** Where the switch lives once the system stops asking. */
    private fun openNotificationSettings() {
        val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                .setData(Uri.fromParts("package", packageName, null))
        }
        try {
            startActivity(intent)
        } catch (_: Exception) {
            BatteryOptimizations.launch(this, BatteryOptimizations.detailsIntent(this))
        }
    }

    private fun batteryGranted(): Boolean =
        BatteryOptimizations.state(this) == BatteryOptimizations.State.UNRESTRICTED

    private fun openBattery() {
        BatteryOptimizations.launch(this, BatteryOptimizations.actionIntent(this))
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

    private fun primaryButton(text: String, onClick: () -> Unit) = TextView(this).apply {
        this.text = text
        gravity = Gravity.CENTER
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
        setTextColor(Color.WHITE)
        setTypeface(typeface, Typeface.BOLD)
        background = RippleDrawable(
            ColorStateList.valueOf(Color.argb(70, 255, 255, 255)),
            GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(accentA, accentB)
            ).apply { cornerRadius = dp(18).toFloat() },
            null,
        )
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

    private fun prefs(context: Context) =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** Whether this install has already been through the screen. */
    fun isDone(context: Context): Boolean = prefs(context).getBoolean(KEY_SHOWN, false)

    /**
     * The screen belongs to a first start only: an install that already has a working key, or one that has seen this
     * screen, goes straight where it used to go.
     */
    fun shouldRun(context: Context): Boolean = !isDone(context) && !ActivationManager.isActive(context)

    /** Called when the screen is left, either way: it must not come back. */
    fun markDone(context: Context) {
        prefs(context).edit().putBoolean(KEY_SHOWN, true).apply()
        // The battery exemption was offered here, so the older prompt has nothing left to ask.
        DataStore.batteryPromptShown = true
    }
}
