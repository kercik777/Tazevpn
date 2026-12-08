package tkm.vitamin.vpn.ui

import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import tkm.vitamin.vpn.R
import tkm.vitamin.vpn.config.DeveloperContacts

/**
 * The developer's contacts as plain tiles, two to a row: the activation screen shows them under "где взять ключ", and
 * [show] puts the same grid in a dialog ("Связаться с разработчиком" in the settings and in About), so a user who
 * already has a key can always write.
 *
 * A tile is its name and nothing else. Icons were tried and dropped: the messengers' marks at this size are either a
 * coloured blur or a hand-drawn likeness that is plainly not the real one, and a word reads better than both.
 */
object DeveloperContactsSheet {

    private fun dp(context: Context, value: Int) = (value * context.resources.displayMetrics.density).toInt()

    /** The grid, or null when no contact is set: an empty card is worse than none. */
    fun tiles(context: Context): View? {
        val entries = DeveloperContacts.entries()
        if (entries.isEmpty()) return null
        val grid = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        entries.chunked(2).forEach { pair ->
            val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
            pair.forEachIndexed { index, entry ->
                val tile = tile(context, entry)
                row.addView(
                    tile,
                    LinearLayout.LayoutParams(0, dp(context, 46), 1f).apply { if (index == 0) marginEnd = dp(context, 8) },
                )
                // A lone tile on the last row keeps the width of the pair instead of stretching across it.
                if (pair.size == 1) {
                    row.addView(View(context), LinearLayout.LayoutParams(0, 1, 1f).apply { marginStart = dp(context, 8) })
                }
            }
            grid.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                if (grid.childCount > 0) topMargin = dp(context, 8)
            })
        }
        return grid
    }

    private fun tile(context: Context, entry: DeveloperContacts.Entry): View = TextView(context).apply {
        text = context.getString(entry.nameRes)
        setTextColor(MobilePalette.text)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        setTypeface(typeface, android.graphics.Typeface.BOLD)
        gravity = Gravity.CENTER
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        setPadding(dp(context, 10), 0, dp(context, 10), 0)
        background = GradientDrawable().apply {
            setColor(MobilePalette.well)
            cornerRadius = dp(context, 16).toFloat()
        }
        isClickable = true
        setOnClickListener {
            if (!DeveloperContacts.open(context, entry)) {
                Toast.makeText(context, R.string.action_export_err, Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** The dialog: the same tiles, for a user who is already activated. */
    fun show(context: Context) {
        val grid = tiles(context) ?: run {
            Toast.makeText(context, R.string.activation_contact_soon, Toast.LENGTH_SHORT).show()
            return
        }
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            val inset = dp(context, 20)
            setPadding(inset, dp(context, 4), inset, 0)
            addView(
                TextView(context).apply {
                    text = context.getString(R.string.contact_developer_hint)
                    setTextColor(MobilePalette.muted)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                },
                LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT),
            )
            addView(grid, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(context, 12) })
        }
        MobileAlertDialogBuilder(context)
            .setTitle(R.string.contact_developer)
            .setView(column)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }
}
