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
import android.widget.DatePicker
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.TimePicker
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.core.graphics.ColorUtils
import tkm.vitamin.license.LicenseDates
import tkm.vitamin.license.LicenseDevice
import tkm.vitamin.license.LicenseKeys
import tkm.vitamin.license.LicensePayload
import tkm.vitamin.license.VerifyResult
import java.text.SimpleDateFormat
import java.util.Calendar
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
    private lateinit var folderHost: LinearLayout

    private lateinit var daysInput: EditText
    private lateinit var untilView: TextView
    private lateinit var preciseCard: LinearLayout
    private lateinit var preciseValue: TextView

    /** The moment picked in the calendar, epoch ms; 0 when a preset or the days field decides the term. */
    private var preciseUntil = 0L

    /** The folder the next key is filed into; empty for one that stays unfiled. */
    private var issueFolder = ""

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
        val precise = preciseUntil
        val payload: LicensePayload = if (precise > 0L) {
            if (precise <= now + 30_000L || precise - now > 3650L * 86_400_000L) {
                showMessage(statusView, getString(R.string.bad_until), error = true)
                return
            }
            // A moment picked in the calendar ends the key there, to the minute, like an hour preset does.
            LicensePayload(
                id = LicenseKeys.newKeyId(),
                androidId = device,
                expires = LicenseDates.dateOf(precise),
                expiresAt = precise / 1000,
                created = today,
                createdAt = now / 1000,
            )
        } else when (chosen) {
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
        when (val check = LicenseKeys.verify(license, KeyState.publicKeyBase64, listOf(device))) {
            is VerifyResult.Valid -> {
                KeyState.addIssued(
                    KeyState.Issued(
                        payload.id, note, device, now, payload.expires, payload.expiresAt, license,
                        category = issueFolder,
                    ),
                )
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
        val known: String? = when {
            preciseUntil > 0L -> LicenseDates.displayDateTime(preciseUntil)
            chosen == null -> {
                val days = daysInput.text?.toString()?.trim()?.toIntOrNull()
                if (days == null || days !in 1..3650) null else LicenseDates.display(LicenseDates.plusDays(today, days))
            }
            chosen.hours > 0 -> LicenseDates.displayDateTime(LicenseDates.hoursFromNow(chosen.hours, now))
            else -> LicenseDates.display(LicenseDates.plusMonths(today, chosen.months))
        }
        untilView.text = known ?: getString(R.string.until_unknown)
        untilView.setTextColor(if (known == null) mutedColor else textColor)
        refreshPreciseRow()
    }

    private fun selectPreset(chosen: Preset?) {
        preset = chosen
        if (chosen != null) {
            preciseUntil = 0L
            if (!daysInput.text.isNullOrEmpty()) daysInput.setText("")
        }
        stylePresets(chosen)
        updateUntil()
    }

    /** The look of every chip: the chosen one carries the accent and a white outline, the rest a quiet well. */
    private fun stylePresets(chosen: Preset?) {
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

    /** Takes the moment picked in the calendar as the term; false when it is not a usable deadline. */
    private fun applyPrecise(millis: Long): Boolean {
        val now = System.currentTimeMillis()
        if (millis <= now + 30_000L || millis - now > 3650L * 86_400_000L) return false
        preciseUntil = millis
        if (!daysInput.text.isNullOrEmpty()) daysInput.setText("")
        preset = null
        stylePresets(null)
        updateUntil()
        return true
    }

    /** The row under the days field: the picked moment and how long that is, or the hint to pick one. */
    private fun refreshPreciseRow() {
        if (!::preciseValue.isInitialized) return
        val picked = preciseUntil > 0L
        preciseValue.text = if (picked) {
            LicenseDates.displayDateTime(preciseUntil) + "  ·  " + LicenseDates.durationText(preciseUntil - System.currentTimeMillis())
        } else {
            getString(R.string.until_exact_hint)
        }
        preciseValue.setTextColor(if (picked) textColor else mutedColor)
        preciseCard.background = if (picked) {
            android.graphics.drawable.GradientDrawable().apply {
                setColor(ColorUtils.setAlphaComponent(accentStart, 26))
                cornerRadius = dp(16).toFloat()
                setStroke(dp(2), accentStart)
            }
        } else {
            shape(wellColor, 16)
        }
    }

    /** A small chip of the calendar dialog: "завтра", "через неделю". */
    private fun quickChip(text: String, onClick: () -> Unit) = TextView(this).apply {
        this.text = text
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        setTextColor(textColor)
        gravity = Gravity.CENTER
        setPadding(dp(14), dp(8), dp(14), dp(8))
        isClickable = true
        isFocusable = true
        background = android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(ColorUtils.setAlphaComponent(textColor, 30)),
            shape(wellColor, 16),
            null,
        )
        setOnClickListener { onClick() }
    }

    /**
     * The calendar: a day of the month on the system calendar, the time beside it in 24 hours, four chips that jump
     * to the usual terms and a live line that says what the key would be good for. The chosen moment ends the key
     * exactly, like the hour presets do.
     */
    private fun pickPreciseUntil() {
        val now = System.currentTimeMillis()
        val seed = Calendar.getInstance().apply {
            timeInMillis = if (preciseUntil > 0L) preciseUntil else LicenseDates.hoursFromNow(24 * 30, now)
        }

        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(16))
        }
        body.addView(label(getString(R.string.until_pick_title), 19f, textColor, bold = true))
        body.addView(label(getString(R.string.until_pick_subtitle), 13f, mutedColor).apply { setPadding(0, dp(4), 0, dp(12)) })

        val datePicker = DatePicker(this)
        val timePicker = TimePicker(this).apply { setIs24HourView(true) }
        val preview = label("", 17f, textColor, bold = true)
        val duration = label("", 12f, mutedColor).apply { setPadding(0, dp(2), 0, 0) }

        fun chosenMillis(): Long = Calendar.getInstance().apply {
            set(Calendar.YEAR, datePicker.year)
            set(Calendar.MONTH, datePicker.month)
            set(Calendar.DAY_OF_MONTH, datePicker.dayOfMonth)
            set(Calendar.HOUR_OF_DAY, timePicker.hour)
            set(Calendar.MINUTE, timePicker.minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        fun refresh() {
            val millis = chosenMillis()
            preview.text = LicenseDates.displayDateTime(millis)
            duration.text = getString(R.string.until_pick_duration, LicenseDates.durationText(millis - System.currentTimeMillis()))
        }

        fun moveTo(millis: Long) {
            val target = Calendar.getInstance().apply { timeInMillis = millis }
            datePicker.updateDate(
                target.get(Calendar.YEAR),
                target.get(Calendar.MONTH),
                target.get(Calendar.DAY_OF_MONTH),
            )
            timePicker.hour = target.get(Calendar.HOUR_OF_DAY)
            timePicker.minute = target.get(Calendar.MINUTE)
            refresh()
        }

        datePicker.init(seed.get(Calendar.YEAR), seed.get(Calendar.MONTH), seed.get(Calendar.DAY_OF_MONTH)) { _, _, _, _ ->
            refresh()
        }
        timePicker.hour = seed.get(Calendar.HOUR_OF_DAY)
        timePicker.minute = seed.get(Calendar.MINUTE)
        timePicker.setOnTimeChangedListener { _, _, _ -> refresh() }

        val chips = chipRow(
            listOf(
                quickChip(getString(R.string.quick_hour)) { moveTo(now + 3_600_000L) },
                quickChip(getString(R.string.quick_tomorrow)) { moveTo(LicenseDates.hoursFromNow(24, now)) },
                quickChip(getString(R.string.quick_week)) { moveTo(LicenseDates.hoursFromNow(24 * 7, now)) },
                quickChip(getString(R.string.quick_month)) { moveTo(LicenseDates.hoursFromNow(24 * 30, now)) },
            )
        )

        val columnOfPickers = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(chips, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(datePicker, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) })
            addView(timePicker, LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { topMargin = dp(6) })
            addView(
                LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    background = shape(wellColor, 16)
                    setPadding(dp(14), dp(10), dp(14), dp(12))
                    addView(preview)
                    addView(duration)
                },
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) },
            )
        }
        // The pickers are tall on a small phone: the dialog scrolls instead of pushing its buttons off the screen.
        val scroller = android.widget.ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            addView(columnOfPickers, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        val height = minOf(dp(430), (resources.displayMetrics.heightPixels * 0.62).toInt())
        body.addView(scroller, LinearLayout.LayoutParams(MATCH_PARENT, height))

        val dialog = AlertDialog.Builder(this).setView(body).create()
        val buttons = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        buttons.addView(
            button(getString(R.string.cancel), ButtonStyle.SECONDARY) { dialog.dismiss() },
            LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(8) },
        )
        buttons.addView(
            button(getString(R.string.until_pick_ok), ButtonStyle.PRIMARY) {
                val millis = chosenMillis()
                dialog.dismiss()
                if (!applyPrecise(millis)) showMessage(statusView, getString(R.string.bad_until), error = true)
            },
            LinearLayout.LayoutParams(0, dp(48), 1f),
        )
        body.addView(buttons, LinearLayout.LayoutParams(MATCH_PARENT, dp(48)).apply { topMargin = dp(14) })

        refresh()
        dialog.show()
        dialog.window?.setBackgroundDrawable(shape(cardColor, 28))
        dialog.window?.setLayout((resources.displayMetrics.widthPixels * 0.92).toInt(), WRAP_CONTENT)
    }

    // ------------------------------------------------------------------------------------------------ view

    /** The folders a key can be filed into, and the one that makes a new one in place. */
    private fun renderFolders() {
        if (!::folderHost.isInitialized) return
        // The folder may have been emptied on the history screen since it was picked here.
        if (issueFolder.isNotEmpty() && issueFolder !in KeyState.folders) issueFolder = ""
        folderHost.removeAllViews()
        val chips = mutableListOf<View>()
        chips += chip(getString(R.string.folders_none), issueFolder.isEmpty()) {
            issueFolder = ""
            renderFolders()
        }
        for (name in KeyState.folders) {
            chips += chip(name, issueFolder == name) {
                issueFolder = name
                renderFolders()
            }
        }
        chips += chip("＋ " + getString(R.string.folders_new), false) { newFolder() }
        folderHost.addView(chipRow(chips), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    /** A folder made on the spot: it is chosen at once, so the key that follows is filed into it. */
    private fun newFolder() {
        val input = field(getString(R.string.folders_hint), numeric = false)
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(16))
            addView(label(getString(R.string.folders_new), 18f, textColor, bold = true))
            addView(input, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12) })
        }
        val dialog = AlertDialog.Builder(this).setView(body).create()
        body.addView(
            button(getString(R.string.folders_create), ButtonStyle.PRIMARY) {
                val name = input.text?.toString()?.trim().orEmpty()
                when {
                    name.isEmpty() -> toast(R.string.folders_empty)
                    !KeyState.addFolder(name) -> toast(R.string.folders_exists)
                    else -> {
                        // The name may already be in the list in another case: that folder is chosen instead.
                        issueFolder = KeyState.folders.firstOrNull { it.equals(name, ignoreCase = true) } ?: name
                        dialog.dismiss()
                        renderFolders()
                    }
                }
            },
            LinearLayout.LayoutParams(MATCH_PARENT, dp(46)).apply { topMargin = dp(12) },
        )
        dialog.show()
        dialog.window?.setBackgroundDrawable(shape(cardColor, 28))
        dialog.window?.setLayout((resources.displayMetrics.widthPixels * 0.88).toInt(), WRAP_CONTENT)
    }

    private fun render() {
        renderFolders()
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
            // This phone's code, ready to issue for: the app computes it from the same hardware fields, so activating
            // on the phone that made the key needs no typing. Another device's code is pasted over it.
            setText(LicenseDevice.hardwareCode())
        }
        issue.addView(deviceInput, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        issue.addView(heading(getString(R.string.note_label)).apply { setPadding(0, dp(10), 0, dp(6)) })
        noteInput = field(getString(R.string.note_hint), numeric = false)
        issue.addView(noteInput, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        // Where the key is filed: one tap, and the same folder stays chosen for the keys that follow.
        issue.addView(heading(getString(R.string.folder_label)).apply { setPadding(0, dp(10), 0, dp(8)) })
        folderHost = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        issue.addView(folderHost, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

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

        // The same term picked to the minute: the icon opens the calendar, the row says what was picked.
        preciseCard = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            background = shape(wellColor, 16)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            setOnClickListener { pickPreciseUntil() }
        }
        preciseCard.addView(CalendarBadge(this@MainActivity, accentStart, accentEnd), LinearLayout.LayoutParams(dp(38), dp(38)))
        val preciseText = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        preciseText.addView(
            label(getString(R.string.until_exact_label), 14f, textColor, bold = true).apply { setPadding(dp(12), 0, 0, 0) }
        )
        preciseValue = label("", 12f, mutedColor).apply { setPadding(dp(12), dp(2), 0, 0) }
        preciseText.addView(preciseValue)
        preciseCard.addView(preciseText, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        preciseCard.addView(label("›", 20f, mutedColor))
        issue.addView(preciseCard, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) })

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
                if (!s.isNullOrBlank()) {
                    if (preciseUntil != 0L) preciseUntil = 0L
                    if (preset != null) selectPreset(null) else updateUntil()
                } else updateUntil()
            }
        })

        // The addresses the app carries are kept as secrets; this card leads to the screen that writes such a block.
        val secrets = card()
        secrets.addView(label(getString(R.string.secrets_title), 15f, textColor, bold = true))
        secrets.addView(
            label(getString(R.string.secrets_card_hint), 12f, mutedColor).apply {
                setPadding(0, dp(6), 0, dp(10))
                setLineSpacing(dp(2).toFloat(), 1f)
            }
        )
        secrets.addView(
            button(getString(R.string.secrets_screen), ButtonStyle.SECONDARY) { startScreen(SecretsActivity::class.java) },
            LinearLayout.LayoutParams(MATCH_PARENT, dp(48)),
        )
        column.addView(secrets, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12) })

        return screenView(column)
    }
}
