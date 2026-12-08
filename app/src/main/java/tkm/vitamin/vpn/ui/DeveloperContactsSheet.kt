package tkm.vitamin.vpn.ui

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import tkm.vitamin.vpn.R
import tkm.vitamin.vpn.config.DeveloperContacts

/**
 * The developer's contacts as tiles, two to a row: the activation screen shows them under "где взять ключ", and
 * [show] puts the same grid in a dialog ("Связаться с разработчиком" in About and in the home screen's group menu), so
 * a user who already has a key can always write.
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
                row.addView(
                    tile(context, entry),
                    LinearLayout.LayoutParams(0, dp(context, 46), 1f).apply { if (index == 0) marginEnd = dp(context, 8) },
                )
            }
            grid.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
                if (grid.childCount > 0) topMargin = dp(context, 8)
            })
        }
        return grid
    }

    private fun tile(context: Context, entry: DeveloperContacts.Entry): View {
        val tile = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply {
                setColor(MobilePalette.well)
                cornerRadius = dp(context, 16).toFloat()
            }
            setPadding(dp(context, 10), dp(context, 6), dp(context, 10), dp(context, 6))
            isClickable = true
            setOnClickListener {
                if (!DeveloperContacts.open(context, entry)) {
                    Toast.makeText(context, R.string.action_export_err, Toast.LENGTH_SHORT).show()
                }
            }
        }
        val icon = ImageView(context).apply {
            setImageResource(entry.iconRes)
            if (!entry.coloredIcon) setColorFilter(Color.WHITE)
            if (entry.coloredIcon) {
                background = null
            } else {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(entry.color)
                }
                setPadding(dp(context, 7), dp(context, 7), dp(context, 7), dp(context, 7))
            }
        }
        tile.addView(icon, LinearLayout.LayoutParams(dp(context, 30), dp(context, 30)))
        tile.addView(
            TextView(context).apply {
                text = context.getString(entry.nameRes)
                setTextColor(MobilePalette.text)
                setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13f)
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setPadding(dp(context, 8), 0, 0, 0)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            },
            LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f),
        )
        return tile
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
                    setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13f)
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
