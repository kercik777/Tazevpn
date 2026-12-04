package tkm.vitamin.keygen

import android.graphics.Typeface
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import tkm.vitamin.license.LicenseDates

/** Every key issued here, newest first, with the way to copy one again or delete it from the list. */
class HistoryActivity : KeygenActivity() {

    private lateinit var header: TextView
    private lateinit var emptyView: TextView
    private lateinit var clearButton: TextView
    private lateinit var list: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        KeyState.load(this)
        setContentView(buildContent())
        applyTheme()
        render()
    }

    private fun render() {
        list.removeAllViews()
        header.text = getString(R.string.history_title, KeyState.history.size)
        emptyView.visibility = if (KeyState.history.isEmpty()) View.VISIBLE else View.GONE
        clearButton.visibility = if (KeyState.history.isEmpty()) View.GONE else View.VISIBLE
        for (item in KeyState.history) {
            list.addView(itemCard(item), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) })
        }
    }

    private fun requestClear() {
        if (KeyState.history.isEmpty()) return
        confirm(getString(R.string.confirm_clear_history_title), getString(R.string.confirm_clear_history)) {
            KeyState.history.clear()
            KeyState.saveHistory()
            render()
        }
    }

    private fun delete(item: KeyState.Issued) {
        KeyState.history.remove(item)
        KeyState.saveHistory()
        render()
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

        emptyView = label(getString(R.string.history_empty), 13f, mutedColor).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(18), 0, dp(6))
        }
        column.addView(emptyView)

        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(list)
        return screenView(column)
    }
}
