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
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.graphics.ColorUtils
import tkm.vitamin.license.LicenseDates
import java.util.Locale

/** Every key issued here, newest first, with the way to copy one again or delete it from the list. */
class HistoryActivity : KeygenActivity() {

    private lateinit var header: TextView
    private lateinit var emptyView: TextView
    private lateinit var clearButton: TextView
    private lateinit var list: ReorderColumn
    private lateinit var reorderHint: TextView

    /** The ids of the cards on screen, in the order they are drawn; the drag compares against it. */
    private var shownIds: List<String> = emptyList()
    private lateinit var searchInput: EditText
    private lateinit var filterHost: LinearLayout

    /** What the search field holds: the key, the note, the device, an id or a date. */
    private var query = ""

    /** Which folder is on show: null for every key, "" for the ones that are not filed anywhere. */
    private var folderFilter: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        KeyState.load(this)
        setContentView(buildContent())
        applyTheme()
        render()
    }

    private fun render() {
        val all = KeyState.ordered()
        val needle = query.trim()
        renderFilters()
        var shown = if (needle.isEmpty()) all else all.filter { matches(it, needle) }
        if (folderFilter != null) {
            val folder = folderFilter.orEmpty()
            shown = shown.filter { if (folder.isEmpty()) it.category.isBlank() else it.category == folder }
        }
        list.removeAllViews()
        shownIds = shown.map { it.id }
        // How the order is changed is worth saying once, and only when there is something to move.
        if (::reorderHint.isInitialized) {
            reorderHint.visibility = if (shown.size > 1) View.VISIBLE else View.GONE
        }
        header.text = if (needle.isEmpty()) getString(R.string.history_title, all.size)
        else getString(R.string.history_found, shown.size, all.size)
        if (::searchInput.isInitialized) searchInput.visibility = if (all.isEmpty()) View.GONE else View.VISIBLE
        emptyView.text = when {
            all.isEmpty() -> getString(R.string.history_empty)
            needle.isEmpty() && folderFilter != null -> getString(R.string.history_folder_empty)
            else -> getString(R.string.history_no_matches)
        }
        emptyView.visibility = if (shown.isEmpty()) View.VISIBLE else View.GONE
        clearButton.visibility = if (all.isEmpty()) View.GONE else View.VISIBLE
        for (item in shown) {
            list.addView(itemCard(item), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) })
        }
    }

    /** The folders as chips, each with the number of keys it holds; the chosen one is filled in. */
    private fun renderFilters() {
        if (!::filterHost.isInitialized) return
        val named = folderFilter
        if (!named.isNullOrEmpty() && named !in KeyState.folders) folderFilter = null
        filterHost.removeAllViews()
        val visible = KeyState.history.isNotEmpty()
        filterHost.visibility = if (visible) View.VISIBLE else View.GONE
        if (!visible) return
        val chips = mutableListOf<View>()
        chips += chip(getString(R.string.folders_all), folderFilter == null) {
            folderFilter = null
            render()
        }
        for (name in KeyState.folders) {
            chips += chip(folderLabel(name), folderFilter == name) {
                folderFilter = name
                render()
            }
        }
        val plain = KeyState.unfoldedCount()
        if (plain > 0) {
            chips += chip(getString(R.string.folders_none) + " · " + plain, folderFilter == "") {
                folderFilter = ""
                render()
            }
        }
        chips += chip("＋", false) { manageFolders() }
        filterHost.addView(chipRow(chips), LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
    }

    /** A folder as the chips and the rows show it: a star when it is pinned, and how many keys it holds. */
    private fun folderLabel(name: String): String =
        (if (KeyState.isFolderPinned(name)) "★ " else "") + name + " · " + KeyState.countInFolder(name)

    /**
     * Whether [item] matches what was typed: the key itself, the note, the device code, the id, or a piece of a date
     * (issued, expires). A word like "истёк" finds the keys whose term is over, "актив" the ones still working.
     */
    private fun matches(item: KeyState.Issued, needle: String): Boolean {
        val text = needle.lowercase(Locale.ROOT)
        val fields = arrayOf(
            item.id, item.note, item.device, item.key, item.expires, item.category,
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
            KeyState.clearHistory()
            render()
        }
    }

    private fun delete(item: KeyState.Issued) {
        confirm(getString(R.string.confirm_delete_key_title), getString(R.string.confirm_delete_key)) {
            KeyState.remove(item.id)
            render()
        }
    }

    private fun togglePin(item: KeyState.Issued) {
        KeyState.pinKey(item.id, !item.pinned)
        render()
    }

    /** Rewrites the note of a key: the name of the person it was issued to, or a word to remember it by. */
    private fun editNote(item: KeyState.Issued) {
        val input = field(getString(R.string.history_note_hint), numeric = false).apply {
            setText(item.note)
            setSelection(item.note.length)
        }
        val body = dialogBody(getString(R.string.history_note_title))
        body.addView(input, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12) })
        val dialog = AlertDialog.Builder(this).setView(body).create()
        body.addView(
            button(getString(R.string.save), ButtonStyle.PRIMARY) {
                KeyState.update(item.copy(note = input.text?.toString()?.trim().orEmpty()))
                dialog.dismiss()
                render()
            },
            LinearLayout.LayoutParams(MATCH_PARENT, dp(46)).apply { topMargin = dp(12) },
        )
        showDialog(dialog)
    }

    /** Moves one key into a folder, into a folder made right here, or out of every folder. */
    private fun moveTo(item: KeyState.Issued) {
        val body = dialogBody(getString(R.string.history_move))
        val scroller = ScrollView(this).apply { addView(body) }
        val dialog = AlertDialog.Builder(this).setView(scroller).create()
        fun row(text: String, chosen: Boolean, action: () -> Unit) {
            body.addView(
                button(text, if (chosen) ButtonStyle.PRIMARY else ButtonStyle.SECONDARY) {
                    dialog.dismiss()
                    action()
                    render()
                },
                LinearLayout.LayoutParams(MATCH_PARENT, dp(44)).apply { topMargin = dp(8) },
            )
        }
        row(getString(R.string.folders_none), item.category.isBlank()) {
            KeyState.update(item.copy(category = ""))
        }
        for (name in KeyState.folders) {
            row(name, item.category == name) { KeyState.update(item.copy(category = name)) }
        }
        row("＋ " + getString(R.string.folders_new), false) {
            newFolder { name -> KeyState.update(item.copy(category = name)) }
        }
        // A short list stays a compact dialog; a long one is capped and scrolls inside it.
        showDialog(dialog, tall = KeyState.folders.size + 2 > 7)
    }

    private fun newFolder(after: (String) -> Unit) {
        val input = field(getString(R.string.folders_hint), numeric = false)
        val body = dialogBody(getString(R.string.folders_new))
        body.addView(input, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12) })
        val dialog = AlertDialog.Builder(this).setView(body).create()
        body.addView(
            button(getString(R.string.folders_create), ButtonStyle.PRIMARY) {
                when {
                    input.text.isNullOrBlank() -> toast(R.string.folders_empty)
                    !KeyState.addFolder(input.text.toString()) -> toast(R.string.folders_exists)
                    else -> {
                        val typed = input.text.toString().trim()
                        dialog.dismiss()
                        // The name may already be in the list in another case: that folder is used instead.
                        after(KeyState.folders.firstOrNull { it.equals(typed, ignoreCase = true) } ?: typed)
                        render()
                    }
                }
            },
            LinearLayout.LayoutParams(MATCH_PARENT, dp(46)).apply { topMargin = dp(12) },
        )
        showDialog(dialog)
    }

    /** Every folder in one place: pin one, rename it, empty it, or drag it into another place. */
    private fun manageFolders() {
        val body = dialogBody(getString(R.string.folders_manage))
        val rows = ReorderColumn(this).apply {
            onReordered = { tags ->
                KeyState.reorderFolders(tags.map { it.toString() })
                render()
            }
        }
        var dialog: AlertDialog? = null
        if (KeyState.folders.isEmpty()) {
            body.addView(
                label(getString(R.string.folders_empty_list), 13f, mutedColor).apply { setPadding(0, dp(12), 0, 0) },
            )
        } else {
            body.addView(
                label(getString(R.string.folders_reorder_hint), 12f, mutedColor).apply { setPadding(0, dp(8), 0, 4) },
            )
            for (name in KeyState.folders.toList()) {
                val row = button(folderLabel(name), ButtonStyle.SECONDARY) {
                    dialog?.dismiss()
                    folderActions(name)
                }
                // Holding a row moves it; a tap still opens what can be done with the folder.
                row.tag = name
                row.setOnLongClickListener {
                    rows.beginDrag(row)
                    true
                }
                rows.addView(row, LinearLayout.LayoutParams(MATCH_PARENT, dp(44)).apply { topMargin = dp(8) })
            }
            body.addView(rows, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        body.addView(
            button("＋ " + getString(R.string.folders_new), ButtonStyle.PRIMARY) {
                dialog?.dismiss()
                newFolder { }
            },
            LinearLayout.LayoutParams(MATCH_PARENT, dp(44)).apply { topMargin = dp(12) },
        )
        val scroller = ScrollView(this).apply { addView(body) }
        val created = AlertDialog.Builder(this).setView(scroller).create()
        dialog = created
        // A short list stays a compact dialog; a long one is capped and scrolls inside it.
        showDialog(created, tall = KeyState.folders.size + 2 > 7)
    }

    private fun folderActions(name: String) {
        val body = dialogBody(name)
        val dialog = AlertDialog.Builder(this).setView(body).create()
        val pinned = KeyState.isFolderPinned(name)
        body.addView(
            button(getString(if (pinned) R.string.folders_unpin else R.string.folders_pin), ButtonStyle.SECONDARY) {
                dialog.dismiss()
                // A pinned folder goes to the front of the chips and stays there until it is let go.
                KeyState.setFolderPinned(name, !pinned)
                render()
            },
            LinearLayout.LayoutParams(MATCH_PARENT, dp(44)).apply { topMargin = dp(10) },
        )
        body.addView(
            button(getString(R.string.folders_rename), ButtonStyle.SECONDARY) {
                dialog.dismiss()
                renameFolder(name)
            },
            LinearLayout.LayoutParams(MATCH_PARENT, dp(44)).apply { topMargin = dp(10) },
        )
        body.addView(
            button(getString(R.string.folders_remove), ButtonStyle.DANGER) {
                dialog.dismiss()
                deleteFolder(name)
            },
            LinearLayout.LayoutParams(MATCH_PARENT, dp(44)).apply { topMargin = dp(8) },
        )
        showDialog(dialog)
    }

    private fun renameFolder(name: String) {
        val input = field(getString(R.string.folders_hint), numeric = false).apply {
            setText(name)
            setSelection(name.length)
        }
        val body = dialogBody(getString(R.string.folders_rename))
        body.addView(input, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(12) })
        val dialog = AlertDialog.Builder(this).setView(body).create()
        body.addView(
            button(getString(R.string.save), ButtonStyle.PRIMARY) {
                val clean = input.text?.toString()?.trim().orEmpty()
                when {
                    clean.isEmpty() -> toast(R.string.folders_empty)
                    !KeyState.renameFolder(name, clean) -> toast(R.string.folders_exists)
                    else -> {
                        if (folderFilter == name) folderFilter = clean
                        dialog.dismiss()
                        render()
                    }
                }
            },
            LinearLayout.LayoutParams(MATCH_PARENT, dp(46)).apply { topMargin = dp(12) },
        )
        showDialog(dialog)
    }

    /** Emptying a folder takes the keys in it with it, so the count is spelled out before anything goes. */
    private fun deleteFolder(name: String) {
        val count = KeyState.countInFolder(name)
        confirm(
            getString(R.string.folders_remove_title),
            getString(R.string.folders_remove_body, name, count),
        ) {
            KeyState.deleteFolder(name)
            if (folderFilter == name) folderFilter = null
            render()
        }
    }

    private fun dialogBody(title: String) = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(20), dp(20), dp(16))
        addView(label(title, 18f, textColor, bold = true))
    }

    /** [tall] caps the height so a long list of folders scrolls inside the dialog instead of running off screen. */
    private fun showDialog(dialog: AlertDialog, tall: Boolean = false) {
        dialog.show()
        dialog.window?.setBackgroundDrawable(shape(cardColor, 28))
        val height = if (tall) (resources.displayMetrics.heightPixels * 0.72).toInt() else WRAP_CONTENT
        dialog.window?.setLayout((resources.displayMetrics.widthPixels * 0.9).toInt(), height)
    }

    /** A card with a thin edge in the accent colour, so a pinned key stands out in the list. */
    private fun outline(fill: Int, edge: Int, radiusDp: Int) = android.graphics.drawable.GradientDrawable().apply {
        cornerRadius = dp(radiusDp).toFloat()
        setColor(fill)
        setStroke(dp(1), ColorUtils.setAlphaComponent(edge, 150))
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
            background = if (item.pinned) outline(wellColor, accentStart, 18) else shape(wellColor, 18)
            setPadding(dp(14), dp(12), dp(14), dp(12))
        }
        val title = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        if (item.pinned) {
            title.addView(
                label("★", 15f, accentStart).apply { setPadding(0, 0, dp(6), 0) },
            )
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
        if (item.category.isNotBlank()) {
            box.addView(detailRow(getString(R.string.folder_label), item.category))
        }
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
        // The two things done most often sit side by side; the rest scrolls with the card when the screen is narrow.
        val firstRow = LinearLayout(this).apply { orientation = HORIZONTAL }
        firstRow.addView(
            button(getString(R.string.history_copy), ButtonStyle.SECONDARY) { copy(item.key) },
            LinearLayout.LayoutParams(0, dp(40), 1f).apply { marginEnd = dp(8) },
        )
        firstRow.addView(
            button(getString(R.string.history_note), ButtonStyle.SECONDARY) { editNote(item) },
            LinearLayout.LayoutParams(0, dp(40), 1f),
        )
        box.addView(firstRow, LinearLayout.LayoutParams(MATCH_PARENT, dp(40)).apply { topMargin = dp(10) })

        // Pinning, filing and deleting share the second row; the middle word is the longest, so it gets more room.
        val secondRow = LinearLayout(this).apply { orientation = HORIZONTAL }
        fun slot(text: String, style: ButtonStyle, weight: Float, margin: Int, onClick: () -> Unit) {
            secondRow.addView(
                button(text, style, onClick).apply {
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(dp(4), 0, dp(4), 0)
                },
                LinearLayout.LayoutParams(0, dp(38), weight).apply { marginEnd = dp(margin) },
            )
        }
        slot(
            getString(if (item.pinned) R.string.history_unpin else R.string.history_pin),
            ButtonStyle.SECONDARY, 1f, 8,
        ) { togglePin(item) }
        slot(getString(R.string.history_move), ButtonStyle.SECONDARY, 1.3f, 8) { moveTo(item) }
        slot(getString(R.string.history_delete), ButtonStyle.DANGER, 1f, 0) { delete(item) }
        box.addView(secondRow, LinearLayout.LayoutParams(MATCH_PARENT, dp(38)).apply { topMargin = dp(8) })
        // Holding the card anywhere but a button picks it up; the list hands back the order it lands in.
        box.tag = item.id
        box.setOnLongClickListener {
            list.beginDrag(box)
            true
        }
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

        filterHost = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        column.addView(filterHost, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6) })

        reorderHint = label(getString(R.string.history_reorder_hint), 11f, mutedColor).apply {
            setPadding(0, dp(8), 0, 0)
        }
        column.addView(reorderHint)

        emptyView = label(getString(R.string.history_empty), 13f, mutedColor).apply {
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, dp(18), 0, dp(6))
        }
        column.addView(emptyView)

        list = ReorderColumn(this).apply {
            onReordered = { tags ->
                val ids = tags.map { it.toString() }
                if (ids != shownIds) {
                    KeyState.reorderKeys(ids)
                    // The list is rebuilt once the finger is off it, never in the middle of the touch.
                    post { render() }
                }
            }
        }
        column.addView(list)
        return screenView(column)
    }

    private companion object {
        const val DAY_MS = 86_400_000L
        const val THIRTY_DAYS = 30 * DAY_MS
    }
}
