package tkm.vitamin.keygen

import android.graphics.Typeface
import android.os.Bundle
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout.HORIZONTAL
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import tkm.vitamin.license.LicenseDates
import java.util.Locale

/** Every key issued here, newest first, with the way to copy one again or delete it from the list. */
class HistoryActivity : KeygenActivity() {

    private lateinit var header: TextView
    private lateinit var emptyView: TextView
    private lateinit var clearButton: TextView
    private lateinit var list: LinearLayout
    private lateinit var searchInput: EditText

    /** What the search field holds: the key, the note, the device, an id or a date. */
    private var query = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        KeyState.load(this)
        setContentView(buildContent())
        applyTheme()
        render()
    }

    private fun render() {
        val all = KeyState.history
        val needle = query.trim()
        val shown = if (needle.isEmpty()) all.toList() else all.filter { matches(it, needle) }
        list.removeAllViews()
        header.text = if (needle.isEmpty()) getString(R.string.history_title, all.size)
        else getString(R.string.history_found, shown.size, all.size)
        if (::searchInput.isInitialized) searchInput.visibility = if (all.isEmpty()) View.GONE else View.VISIBLE
        emptyView.text = getString(if (all.isEmpty()) R.string.history_empty else R.string.history_no_matches)
        emptyView.visibility = if (shown.isEmpty()) View.VISIBLE else View.GONE
        clearButton.visibility = if (all.isEmpty()) View.GONE else View.VISIBLE
        for (item in shown) {
            list.addView(itemCard(item), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) })
        }
    }

    /**
     * Whether [item] matches what was typed: the key itself, the note, the device code, the id, or a piece of a date
     * (issued, expires). A word like "истёк" finds the keys whose term is over, "актив" the ones still working.
     */
    private fun matches(item: KeyState.Issued, needle: String): Boolean {
        val text = needle.lowercase(Locale.ROOT)
        val fields = arrayOf(
            item.id, item.note, item.device, item.key, item.expires,
            LicenseDates.displayDateTime(item.issuedAt), item.untilText(), LicenseDates.display(item.expires),
        )
        if (fields.any { it.lowercase(Locale.ROOT).contains(text) }) return true
        val left = deadlineOf(item) - System.currentTimeMillis()
        return if (left <= 0L) matchesWord(text, "истёк", "истек", "просроч", "expired")
        else matchesWord(text, "актив", "active", "действ")
    }

    /** A word of the state, matched from its beginning: "ист" finds «истёк», "act" finds «active». */
    private fun matchesWord(typed: String, vararg words: String): Boolean =
        typed.length >= 2 && typed.length < 10 && words.any { it.contains(typed) }

    private fun requestClear() {
        if (KeyState.history.isEmpty()) return
        confirm(getString(R.string.confirm_clear_history_title), getString(R.string.confirm_clear_history)) {
            KeyState.history.clear()
            KeyState.saveHistory()
            render()
        }
    }

    private fun delete(item: KeyState.Issued) {
        confirm(getString(R.string.confirm_delete_key_title), getString(R.string.confirm_delete_key)) {
            KeyState.history.remove(item)
            KeyState.saveHistory()
            render()
        }
    }

    private fun detailRow(title: String, value: String) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        setPadding(0, dp(6), 0, 0)
        addView(label(title, 12f, mutedColor), LinearLayout.LayoutParams(dp(108), WRAP_CONTENT))
        addView(label(value, 13f, textColor).apply { typeface = Typeface.MONOSPACE }, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
    }

    private fun itemCard(item: KeyState.Issued): View {
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = shape(wellColor, 18)
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        val title = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        title.addView(
            label(item.note.ifEmpty { getString(R.string.history_no_note) }, 16f, textColor, bold = true),
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f),
        )
        title.addView(
            label(item.id, 11f, mutedColor, bold = true).apply {
                typeface = Typeface.MONOSPACE
                setPadding(dp(8), dp(4), dp(8), dp(4))
                background = shape(cardColor, 10)
            }
        )
        box.addView(title)
        box.addView(detailRow(getString(R.string.history_device_label), item.device))
        box.addView(detailRow(getString(R.string.history_issued_label), LicenseDates.displayDateTime(item.issuedAt)))
        box.addView(detailRow(getString(R.string.history_until_label), item.untilText()))
        // How much of the key is left, with the bar the app shows on its own card.
        box.addView(timeLeft(item), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) })
        box.addView(
            mono(item.key).apply {
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
            },
            LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(8) },
        )
        val actions = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        actions.addView(
            button(getString(R.string.history_copy), ButtonStyle.SECONDARY) { copy(item.key) },
            LinearLayout.LayoutParams(0, dp(40), 1f).apply { marginEnd = dp(8) },
        )
        actions.addView(
            button(getString(R.string.history_delete), ButtonStyle.DANGER) { delete(item) },
            LinearLayout.LayoutParams(0, dp(40), 1f),
        )
        box.addView(actions, LinearLayout.LayoutParams(MATCH_PARENT, dp(40)).apply { topMargin = dp(10) })
        return box
    }

    /** The last moment the key works: an hour key's deadline, or the end of the day a date names. */
    private fun deadlineOf(item: KeyState.Issued): Long =
        if (item.expiresAt > 0) item.expiresAt * 1000
        else runCatching { LicenseDates.endOfDay(item.expires) }.getOrDefault(0L)

    /** The time left of a key: a dot with its state, the words, and the bar under them. */
    private fun timeLeft(item: KeyState.Issued): View {
        val deadline = deadlineOf(item)
        val left = (deadline - System.currentTimeMillis()).coerceAtLeast(0L)
        // A key issued before the deadline fills from its issue; an imported one without an issue date from a month back.
        val start = if (item.issuedAt in 1 until deadline) item.issuedAt else deadline - THIRTY_DAYS
        val total = (deadline - start).coerceAtLeast(1L)
        val fraction = left.toFloat() / total.toFloat()
        val lastDay = left <= DAY_MS
        val soon = left <= 3 * DAY_MS
        val state = when {
            lastDay -> 0xFFFF5A5F.toInt()
            soon -> 0xFFFFB020.toInt()
            else -> 0xFF34C759.toInt()
        }
        val dot = View(this).apply {
            background = android.graphics.drawable.GradientDrawable().apply {
                shape = android.graphics.drawable.GradientDrawable.OVAL
                setColor(state)
            }
        }
        val row = LinearLayout(this).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(dot, LinearLayout.LayoutParams(dp(8), dp(8)).apply { marginEnd = dp(8) })
        val words = if (left <= 0L) getString(R.string.history_expired) else getString(R.string.history_left, LicenseDates.durationText(left))
        // The words take the colour of the state only when the key is about to end, the way the card does it.
        row.addView(label(words, 12f, if (soon) state else mutedColor, bold = soon), LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        val bar = TimeLeftBar(this).apply {
            trackColor = outlineColor
            if (lastDay) {
                setColors(state, state)
            } else {
                setColors(0xFF7C6BF2.toInt(), 0xFF4FACFE.toInt())
            }
            setProgress(fraction)
        }
        val block = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            addView(bar, LinearLayout.LayoutParams(MATCH_PARENT, dp(4)).apply { topMargin = dp(6) })
        }
        return block
    }

    private fun buildContent(): View {
        val column = column()
        column.addView(
            topBar(
                getString(R.string.history_screen),
                button(getString(R.string.back), ButtonStyle.SMALL) { finish() },
            )
        )

        val titleRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, dp(4))
        }
        header = label(getString(R.string.history_title, 0), 17f, textColor, bold = true)
        titleRow.addView(header, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
        clearButton = button(getString(R.string.clear_history), ButtonStyle.SMALL) { requestClear() }
        titleRow.addView(clearButton)
        column.addView(titleRow)

        searchInput = field(getString(R.string.search_hint), numeric = false).apply {
            setPadding(dp(14), dp(10), dp(14), dp(10))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    query = s?.toString().orEmpty()
                    render()
                }
            })
        }
        column.addView(searchInput, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            topMargin = dp(6)
            bottomMargin = dp(2)
        })

        emptyView = label(getString(R.string.history_empty), 13f, mutedColor).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(18), 0, dp(6))
        }
        column.addView(emptyView)

        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(list)
        return screenView(column)
    }

    private companion object {
        const val DAY_MS = 86_400_000L
        const val THIRTY_DAYS = 30 * DAY_MS
    }
}
