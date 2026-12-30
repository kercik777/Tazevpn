package tkm.vitamin.vpn.ui

import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.net.Uri
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.pm.PackageInfoCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tkm.vitamin.vpn.R
import tkm.vitamin.vpn.config.AppConfig
import tkm.vitamin.vpn.ktx.Logs
import tkm.vitamin.vpn.update.AppUpdates

/**
 * The «Обновления» screen, and the prompt that opens with the app.
 *
 * The screen is the same wherever it is opened from — the home screen's menu and the settings row both land here: the
 * installed version, what the provider's document says on demand, and the places the new build can be taken from, one
 * row per place under the label the document gave it.
 *
 * The prompt is shown once per launch from the saved update document, so it can appear offline. Network refreshes are
 * throttled to once per three hours; the explicit check button on the updates screen can request one immediately.
 * «Пропустить» closes the prompt for this launch only, so a cached offer appears again on the next launch.
 */
object UpdatesSheet {

    /** Once per launch: the document is asked at the first screen, not again while the app lives. */
    private var offered = false

    /**
     * The launch is over, so the next one asks again. Called when the main screen is finished — the Back button, or
     * the task closed — and never when the app merely goes to the background: coming back from there is the same
     * launch, and the prompt that was dismissed has no business returning by itself.
     *
     * «Пропустить» writes no dismissal state: it closes the window for this launch only. A cached newer release is
     * offered again on the next launch; a network request is made only when the three-hour interval has elapsed.
     */
    fun endLaunch() {
        offered = false
    }

    /** How long the prompt waits for the window to come to the front, and how often it looks. */
    private const val FRONT_WAIT_MS = 12_000L
    private const val FRONT_STEP_MS = 150L

    /** The «Обновления» screen, built on [fragment]'s context; its view lifecycle owns the check that runs there. */
    fun show(fragment: Fragment) {
        val context = fragment.context ?: return
        val owner = fragment.viewLifecycleOwner
        val density = context.resources.displayMetrics.density
        fun dp(value: Int) = (value * density).toInt()
        val accent = MobilePalette.accent(context)
        val muted = MobilePalette.muted

        // No colour means the screen's own text colour, read here so that a theme change needs no new build.
        fun text(value: String, size: Float = 16f, color: Int? = null) = TextView(context).apply {
            text = value
            textSize = size
            setTextColor(color ?: MobilePalette.text)
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        fun rowInto(parent: LinearLayout, label: String, icon: Int, shape: Drawable, action: () -> Unit) {
            val row = LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(56)
                background = shape
                isFocusable = true
                contentDescription = label
                setOnClickListener { action() }
                MobileFeedback.apply(this)
            }
            row.addView(ImageView(context).apply {
                setImageResource(icon)
                imageTintList = ColorStateList.valueOf(accent)
            }, LinearLayout.LayoutParams(dp(26), dp(26)).apply { marginStart = dp(14) })
            row.addView(
                text(label, 17f).apply { gravity = Gravity.CENTER_VERTICAL; setTypeface(typeface, Typeface.BOLD) },
                LinearLayout.LayoutParams(-1, -2),
            )
            parent.addView(row, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(8) })
        }

        val dialog = MobileSheetDialog(context)
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(12), dp(16), dp(24))
            setBackgroundColor(MobilePalette.background)
        }
        body.addView(FrameLayout(context).apply {
            contentDescription = context.getString(android.R.string.cancel)
            isFocusable = true
            setOnClickListener { dialog.dismiss() }
            addView(View(context).apply {
                background = android.graphics.drawable.GradientDrawable().apply {
                    setColor(muted)
                    cornerRadius = dp(2).toFloat()
                }
            }, FrameLayout.LayoutParams(dp(40), dp(4), Gravity.CENTER))
        }, LinearLayout.LayoutParams(-1, dp(48)))
        body.addView(text(context.getString(R.string.qmobile_updates), 18f).apply { setTypeface(typeface, Typeface.BOLD) })
        // The version is the one the installed APK carries: read from the package itself, never from outside.
        val installed = installedVersion(context)
        body.addView(
            text(context.getString(R.string.qmobile_updates_installed, installed.first, installed.second), 13f, muted)
                .apply { setPadding(dp(14), dp(4), dp(14), 0) },
        )
        val status = text("", 14f, muted).apply { setPadding(dp(14), dp(10), dp(14), 0); visibility = View.GONE }
        // The action and the places it names go under the button that asked for them, and are replaced by the next answer.
        val answers = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        body.addView(status)
        body.addView(answers)

        var checking = false
        fun ask(force: Boolean) {
            if (checking) return
            checking = true
            answers.removeAllViews()
            status.visibility = View.VISIBLE
            status.setTextColor(muted)
            status.text = context.getString(R.string.qmobile_updates_checking)
            owner.lifecycleScope.launch {
                val answer = withContext(Dispatchers.IO) {
                    AppUpdates.check(AppConfig.UPDATE_JSON_URL, installed.first, force)
                }
                checking = false
                val release = answer.release
                when {
                    release != null && AppUpdates.isNewer(release.version, installed.first) -> {
                        status.setTextColor(accent)
                        status.text = context.getString(R.string.qmobile_updates_available, release.version)
                        if (release.sources.isEmpty()) {
                            // The version is named but no address is: nothing to press, and the screen says so.
                            status.text = status.text.toString() + "\n" + context.getString(R.string.qmobile_updates_no_sources)
                            return@launch
                        }
                        // The one action of the screen, and the same list the prompt leads to: the places the document names.
                        rowInto(
                            answers,
                            context.getString(R.string.qmobile_updates_update),
                            R.drawable.ic_mobile_update,
                            MobilePalette.selectedShape(context, accent),
                        ) { choose(context, release) }
                        answers.addView(
                            text(context.getString(R.string.qmobile_updates_sources), 13f, muted)
                                .apply { setPadding(dp(14), dp(6), dp(14), 0) },
                        )
                        for (source in release.sources) {
                            // The label is the document's own key ("Через Яндекс"), and the browser does the rest:
                            // the build lives where the provider put it, not inside this app.
                            rowInto(answers, source.label, R.drawable.ic_mobile_update, MobilePalette.rowShape(context)) {
                                openInBrowser(context, source.url)
                            }
                        }
                    }
                    release != null -> status.text = context.getString(R.string.qmobile_updates_latest)
                    else -> status.text = context.getString(R.string.qmobile_updates_failed)
                }
            }
        }

        rowInto(body, context.getString(R.string.qmobile_updates_check), R.drawable.ic_mobile_refresh, MobilePalette.rowShape(context)) { ask(force = true) }
        // Opening the screen respects the three-hour automatic interval; the explicit button above forces a fresh check.
        if (AppConfig.UPDATE_JSON_URL.isNotBlank()) ask(force = false)

        dialog.setContentView(androidx.core.widget.NestedScrollView(MobilePalette.scrollContext(context)).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            addView(body, FrameLayout.LayoutParams(-1, -2))
        })
        val bars = fragment.view?.let { ViewCompat.getRootWindowInsets(it)?.getInsets(WindowInsetsCompat.Type.systemBars()) }
        val height = fragment.view?.height?.takeIf { it > 0 } ?: context.resources.displayMetrics.heightPixels
        dialog.behavior.maxHeight = (height - (bars?.top ?: 0) - (bars?.bottom ?: 0) - dp(16)).coerceAtLeast(1)
        dialog.behavior.state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
        dialog.show()
    }

    /**
     * Once per launch, at the first screen: reads the cached document and refreshes it only when the three-hour
     * interval is due. A cached newer build is still offered offline. Silent when there is nothing new or no answer.
     */
    fun offerOnLaunch(activity: FragmentActivity) {
        if (offered) return
        offered = true
        val installed = installedVersion(activity).first
        if (installed.isEmpty() || AppConfig.UPDATE_JSON_URL.isBlank()) return
        activity.lifecycleScope.launch {
            val answer = withContext(Dispatchers.IO) {
                AppUpdates.check(AppConfig.UPDATE_JSON_URL, installed, force = false)
            }
            val release = answer.release ?: return@launch
            if (!AppUpdates.isNewer(release.version, installed)) return@launch
            if (!awaitFront(activity)) return@launch
            showPrompt(activity, release)
        }
    }

    /**
     * The prompt itself: a newer build and the way to it. «Обновить» lists the places the document names; while it
     * names none, there is nothing to press, and the prompt says so with a single «Понятно» instead of a button that
     * would do nothing.
     */
    private fun showPrompt(activity: FragmentActivity, release: AppUpdates.Release) {
        val message = StringBuilder(activity.getString(R.string.qmobile_updates_available, release.version))
        val places = release.sources.isNotEmpty()
        if (!places) message.append("\n\n").append(activity.getString(R.string.qmobile_updates_no_sources))
        val dialog = MobileAlertDialogBuilder(activity)
            .setTitle(R.string.qmobile_updates)
            .setMessage(message)
        if (places) {
            dialog.setPositiveButton(R.string.qmobile_updates_update) { _, _ -> choose(activity, release) }
                // Nothing is written down: the window closes and that is all. The next launch asks again.
                .setNegativeButton(R.string.qmobile_updates_skip, null)
        } else {
            dialog.setPositiveButton(R.string.qmobile_updates_ok, null)
        }
        dialog.show()
    }

    /**
     * Waits until [activity] is the window in front: the first frame, or a system question such as the notification
     * permission, can still be over it, and the prompt must not be lost behind one. False when the app went away
     * meanwhile, or when the wait is over — the next launch asks again anyway.
     */
    private suspend fun awaitFront(activity: FragmentActivity): Boolean {
        var waited = 0L
        while (true) {
            if (activity.isFinishing || activity.isDestroyed) return false
            if (!activity.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return false
            if (activity.hasWindowFocus()) return true
            if (waited >= FRONT_WAIT_MS) return false
            delay(FRONT_STEP_MS)
            waited += FRONT_STEP_MS
        }
    }

    /** The places the document names, in its own order: a tap opens the browser at that one. */
    private fun choose(context: Context, release: AppUpdates.Release) {
        if (release.sources.isEmpty()) return
        val labels = release.sources.map { it.label as CharSequence }.toTypedArray()
        MobileAlertDialogBuilder(context)
            .setTitle(R.string.qmobile_updates_sources_title)
            .setItems(labels) { _, which ->
                release.sources.getOrNull(which)?.let { openInBrowser(context, it.url) }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** Opens [url] in the browser: the download is the browser's job, and the file is stored where the provider put it. */
    private fun openInBrowser(context: Context, url: String) {
        if (url.isBlank()) return
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) }
            .onFailure { Logs.w(it) }
    }

    /** The version the installed APK carries, read from the package itself. */
    private fun installedVersion(context: Context): Pair<String, Long> = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        info.versionName.orEmpty() to PackageInfoCompat.getLongVersionCode(info)
    }.getOrDefault("" to 0L)
}
