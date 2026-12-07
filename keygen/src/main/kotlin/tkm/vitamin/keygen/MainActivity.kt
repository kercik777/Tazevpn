package tkm.vitamin.keygen

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.StringRes
import androidx.core.graphics.ColorUtils
import tkm.vitamin.license.LicenseDates
import tkm.vitamin.license.LicenseKeys
import tkm.vitamin.license.LicensePayload
import tkm.vitamin.license.VerifyResult
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The issue screen: the clock the keys are dated by, the device code, the term and the key that comes out.
 * The key pair and the history live on their own screens, behind the two buttons at the top.
 */
class MainActivity : KeygenActivity() {

    /** A ready-made term: hours count from the current time, months from today's date. */
    private enum class Preset(@StringRes val label: Int, val hours: Int = 0, val months: Int = 0) {
        HOUR_1(R.string.preset_1h, hours = 1),
        HOUR_3(R.string.preset_3h, hours = 3),
        HOUR_6(R.string.preset_6h, hours = 6),
        HOUR_9(R.string.preset_9h, hours = 9),
        MONTH_1(R.string.preset_1m, months = 1),
        MONTH_2(R.string.preset_2m, months = 2),
        MONTH_3(R.string.preset_3m, months = 3),
        MONTH_6(R.string.preset_6m, months = 6),
        YEAR_1(R.string.preset_1y, months = 12),
    }

    private var preset: Preset? = Preset.MONTH_1
    private val presetButtons = mutableMapOf<Preset, TextView>()

    private lateinit var clockView: TextView
    private lateinit var statusView: TextView
    private lateinit var keysStateView: TextView
    private lateinit var deviceInput: EditText
    private lateinit var noteInput: EditText
    private lateinit var daysInput: EditText
    private lateinit var untilView: TextView
    private lateinit var resultCard: LinearLayout
    private lateinit var resultView: TextView
    private lateinit var issueButton: TextView

    private val handler = Handler(Looper.getMainLooper())
    private val clock = object : Runnable {
        override fun run() {
            tick()
            handler.postDelayed(this, 1000L - System.currentTimeMillis() % 1000L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        KeyState.load(this)
        setContentView(buildContent())
        applyTheme()
        selectPreset(preset)
        tick()
    }

    override fun onStart() {
        super.onStart()
        handler.post(clock)
    }

    override fun onStop() {
        super.onStop()
        handler.removeCallbacks(clock)
    }

    override fun onResume() {
        super.onResume()
        // The keys may have been generated or deleted on the keys screen.
        render()
    }

    // ------------------------------------------------------------------------------------------------ issue

    private fun issue() {
        val key = KeyState.privateKey
        if (key == null) {
            showMessage(statusView, getString(R.string.need_keys), error = true)
            return
        }
        val device = deviceInput.text?.toString()?.trim()?.lowercase().orEmpty()
        if (device.isEmpty()) {
            showMessage(statusView, getString(R.string.need_device), error = true)
            deviceInput.requestFocus()
            return
        }
        val note = noteInput.text?.toString()?.trim().orEmpty()
        val now = System.currentTimeMillis()
        val today = LicenseDates.today()
        val chosen = preset
        val payload = when (chosen) {
            null -> {
                val days = daysInput.text?.toString()?.trim()?.toIntOrNull()
                if (days == null || days !in 1..3650) {
                    showMessage(statusView, getString(R.string.bad_days), error = true)
                    return
                }
                LicensePayload(
                    id = LicenseKeys.newKeyId(),
                    androidId = device,
                    expires = LicenseDates.plusDays(today, days),
                    created = today,
                )
            }
            else -> if (chosen.hours > 0) {
                // An hour key ends at a moment: now + the hours, to the minute.
                val deadline = LicenseDates.hoursFromNow(chosen.hours, now)
                LicensePayload(
                    id = LicenseKeys.newKeyId(),
                    androidId = device,
                    expires = LicenseDates.dateOf(deadline),
                    expiresAt = deadline / 1000,
                    created = today,
                    createdAt = now / 1000,
                )
            } else {
                // A month key ends with its last day: 04.12 + 1 month = through 04.01.
                LicensePayload(
                    id = LicenseKeys.newKeyId(),
                    androidId = device,
                    expires = LicenseDates.plusMonths(today, chosen.months),
                    created = today,
                )
            }
        }
        val license = LicenseKeys.sign(payload, key)
        resultView.text = license
        resultCard.visibility = View.VISIBLE
        when (val check = LicenseKeys.verify(license, KeyState.publicKeyBase64, device)) {
            is VerifyResult.Valid -> {
                KeyState.history.add(0, KeyState.Issued(payload.id, note, device, now, payload.expires, payload.expiresAt, license))
                KeyState.saveHistory()
                showMessage(
                    statusView,
                    getString(R.string.issued_ok, payload.id, LicenseKeys.deadlineText(payload)),
                    error = false,
                )
            }
            is VerifyResult.Invalid -> showMessage(statusView, getString(R.string.issued_bad, check.message), error = true)
        }
    }

    /** What the key would be good for with the chosen term. */
    private fun updateUntil() {
        val now = System.currentTimeMillis()
        val today = LicenseDates.today()
        val chosen = preset
        val known = when (chosen) {
            null -> {
                val days = daysInput.text?.toString()?.trim()?.toIntOrNull()
                if (days == null || days !in 1..3650) null else LicenseDates.display(LicenseDates.plusDays(today, days))
            }
            else -> if (chosen.hours > 0) LicenseDates.displayDateTime(LicenseDates.hoursFromNow(chosen.hours, now))
            else LicenseDates.display(LicenseDates.plusMonths(today, chosen.months))
        }
        untilView.text = known ?: getString(R.string.until_unknown)
        untilView.setTextColor(if (known == null) mutedColor else textColor)
    }

    private fun selectPreset(chosen: Preset?) {
        preset = chosen
        if (chosen != null && !daysInput.text.isNullOrEmpty()) daysInput.setText("")
        for ((item, chip) in presetButtons) {
            chip.setTextColor(if (item == chosen) android.graphics.Color.WHITE else textColor)
            chip.background = if (item == chosen) {
                // The chosen term has to be readable at a glance: the accent fill plus a white outline, not a tint
                // that a dark theme swallows.
                android.graphics.drawable.RippleDrawable(
                    android.content.res.ColorStateList.valueOf(android.graphics.Color.argb(70, 255, 255, 255)),
                    gradient(dp(20)).apply { setStroke(dp(2), android.graphics.Color.WHITE) },
                    null,
                )
            } else {
                android.graphics.drawable.RippleDrawable(
                    android.content.res.ColorStateList.valueOf(ColorUtils.setAlphaComponent(textColor, 30)),
                    shape(wellColor, 20),
                    null,
                )
            }
        }
        updateUntil()
    }

    private fun presetChip(item: Preset) = TextView(this).apply {
        text = getString(item.label)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        gravity = Gravity.CENTER
        setPadding(dp(16), dp(9), dp(16), dp(9))
        isClickable = true
        setOnClickListener { selectPreset(item) }
        // Registered here: without it selectPreset had nothing to go through, so no chip ever showed as chosen.
        presetButtons[item] = this
    }

    // ------------------------------------------------------------------------------------------------ view

    private fun render() {
        val hasKeys = KeyState.privateKey != null
        val stateColor = if (hasKeys) success else warning
        keysStateView.text = getString(if (hasKeys) R.string.keys_state_ready else R.string.keys_state_missing)
        keysStateView.setTextColor(stateColor)
        keysStateView.background = shape(ColorUtils.setAlphaComponent(stateColor, 34), 12)
        issueButton.isEnabled = hasKeys
        issueButton.alpha = if (hasKeys) 1f else 0.45f
    }

    private fun tick() {
        clockView.text = SimpleDateFormat("dd.MM.yyyy  HH:mm:ss", Locale.US).format(Date())
        updateUntil()
    }

    private fun startScreen(screen: Class<out KeygenActivity>) = startActivity(Intent(this, screen))

    private fun buildContent(): View {
        val column = column()

        column.addView(
            topBar(
                getString(R.string.app_name),
                button(getString(R.string.keys_title), ButtonStyle.SMALL) { startScreen(KeysActivity::class.java) },
                button(getString(R.string.history_screen), ButtonStyle.SMALL) { startScreen(HistoryActivity::class.java) },
            )
        )

        // The clock the keys are dated by, ticking.
        val clockCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = shape(cardColor, 18)
            setPadding(dp(14), dp(10), dp(14), dp(10))
        }
        clockCard.addView(label("●", 12f, success))
        clockCard.addView(
            label(getString(R.string.clock_label), 11f, mutedColor, bold = true).apply { setPadding(dp(8), 0, dp(12), 0) }
        )
        clockView = TextView(this).apply {
            typeface = android.graphics.Typeface.MONOSPACE
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(textColor)
            gravity = Gravity.END
        }
        clockCard.addView(clockView, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        column.addView(clockCard, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(10) })

        statusView = messageView()
        column.addView(statusView, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(10) })

        val issue = card()
        val title = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        title.addView(
            label(getString(R.string.issue_title), 18f, textColor, bold = true),
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f),
        )
        keysStateView = TextView(this).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(dp(10), dp(4), dp(10), dp(4))
        }
        title.addView(keysStateView)
        issue.addView(title)

        issue.addView(heading(getString(R.string.device_label)).apply { setPadding(0, dp(12), 0, dp(6)) })
        deviceInput = field(getString(R.string.device_hint), numeric = false).apply {
            typeface = android.graphics.Typeface.MONOSPACE
        }
        issue.addView(deviceInput, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        issue.addView(heading(getString(R.string.note_label)).apply { setPadding(0, dp(10), 0, dp(6)) })
        noteInput = field(getString(R.string.note_hint), numeric = false)
        issue.addView(noteInput, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        issue.addView(heading(getString(R.string.hours_label)).apply { setPadding(0, dp(12), 0, dp(8)) })
        issue.addView(chipRow(listOf(Preset.HOUR_1, Preset.HOUR_3, Preset.HOUR_6, Preset.HOUR_9).map { presetChip(it) }))
        issue.addView(heading(getString(R.string.months_label)).apply { setPadding(0, dp(10), 0, dp(8)) })
        issue.addView(
            chipRow(
                listOf(Preset.MONTH_1, Preset.MONTH_2, Preset.MONTH_3, Preset.MONTH_6, Preset.YEAR_1).map { presetChip(it) },
            )
        )
        issue.addView(heading(getString(R.string.days_label)).apply { setPadding(0, dp(10), 0, dp(6)) })
        daysInput = field(getString(R.string.days_hint), numeric = true)
        issue.addView(daysInput, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        val untilCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = shape(wellColor, 16)
            setPadding(dp(14), dp(10), dp(14), dp(10))
        }
        untilCard.addView(heading(getString(R.string.until_label)))
        untilView = label("", 19f, textColor, bold = true).apply { setPadding(0, dp(4), 0, 0) }
        untilCard.addView(untilView)
        issue.addView(untilCard, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12) })

        issueButton = button(getString(R.string.issue), ButtonStyle.PRIMARY) { issue() }
        issue.addView(issueButton, LinearLayout.LayoutParams(MATCH_PARENT, dp(52)).apply { topMargin = dp(12) })

        resultCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        resultCard.addView(labelRow(getString(R.string.result_label), getString(R.string.copy_key)) { copy(resultView.text.toString()) })
        resultView = mono("")
        resultCard.addView(resultView, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        issue.addView(resultCard, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(4) })
        column.addView(issue, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        // A term typed in the field replaces the chosen preset.
        daysInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                if (!s.isNullOrBlank() && preset != null) selectPreset(null) else updateUntil()
            }
        })
        return screenView(column)
    }
}
