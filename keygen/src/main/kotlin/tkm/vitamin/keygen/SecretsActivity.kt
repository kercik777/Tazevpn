package tkm.vitamin.keygen

import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import tkm.vitamin.license.SecretStrings
import java.util.Locale

/**
 * «Секреты»: the addresses the app carries are typed here, as many as needed, and one block of Kotlin comes out — a key
 * of its own for every address, the text cut into pieces. The block belongs in `AppConfig.kt`, in place of the one
 * standing there, and the app is rebuilt afterwards.
 *
 * The app asks for `LINKS_URL`, `UPDATE_URL` and `GITLAB_SUBSCRIPTION_URL` by name; any other entry is carried along untouched and costs nothing.
 * The check under the button decodes every address back with the app's own code, so a block that does not come back is
 * never offered for copying.
 */
class SecretsActivity : KeygenActivity() {

    /** One line of the list: the name the app will ask for, and the address it stands for. */
    private class Entry(val name: String, val value: String)

    /** An entry with what was made of it: the key, and the pieces the encoded text was cut into. */
    private class Made(val entry: Entry, val key: ByteArray, val pieces: List<String>)

    private val entries = mutableListOf<Entry>()

    private lateinit var nameInput: EditText
    private lateinit var valueInput: EditText
    private lateinit var partsInput: EditText
    private lateinit var listView: LinearLayout
    private lateinit var statusView: TextView
    private lateinit var resultCard: LinearLayout
    private lateinit var resultView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        restore(savedInstanceState)
        setContentView(buildContent())
        applyTheme()
        render()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putStringArray(KEY_NAMES, entries.map { it.name }.toTypedArray())
        outState.putStringArray(KEY_VALUES, entries.map { it.value }.toTypedArray())
    }

    /** The list survives a rotation: the screen is rebuilt, what was typed into it is not lost. */
    private fun restore(state: Bundle?) {
        val names = state?.getStringArray(KEY_NAMES) ?: return
        val values = state.getStringArray(KEY_VALUES).orEmpty()
        names.forEachIndexed { index, name -> values.getOrNull(index)?.let { entries += Entry(name, it) } }
    }

    private fun buildContent(): View {
        val column = column()
        column.addView(
            topBar(
                getString(R.string.secrets_screen),
                button(getString(R.string.back), ButtonStyle.SMALL) { finish() },
            )
        )

        val form = card()
        form.addView(label(getString(R.string.secrets_title), 18f, textColor, bold = true))
        form.addView(
            label(getString(R.string.secrets_hint), 12f, mutedColor).apply {
                setPadding(0, dp(6), 0, 0)
                setLineSpacing(dp(2).toFloat(), 1f)
            }
        )

        form.addView(heading(getString(R.string.secret_name_label)).apply { setPadding(0, dp(14), 0, dp(6)) })
        // The names the app itself asks for: one tap puts the right one in, and the address is all that is left.
        val ready = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        ready.addView(
            button(getString(R.string.secret_name_links), ButtonStyle.SMALL) { nameInput.setText(R.string.secret_name_links) },
            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginEnd = dp(8) },
        )
        ready.addView(
            button(getString(R.string.secret_name_update), ButtonStyle.SMALL) { nameInput.setText(R.string.secret_name_update) },
            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT),
        )
        form.addView(ready, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { bottomMargin = dp(4) })
        form.addView(
            button(getString(R.string.secret_name_gitlab), ButtonStyle.SMALL) {
                nameInput.setText(R.string.secret_name_gitlab_value)
            },
            LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { bottomMargin = dp(8) },
        )
        nameInput = field(getString(R.string.secret_name_hint), numeric = false)
        form.addView(nameInput, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        form.addView(heading(getString(R.string.secret_value_label)).apply { setPadding(0, dp(12), 0, dp(6)) })
        valueInput = field(getString(R.string.secret_value_hint), numeric = false).apply { isSingleLine = false }
        form.addView(valueInput, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        form.addView(
            button(getString(R.string.secret_add), ButtonStyle.SECONDARY) { add() },
            LinearLayout.LayoutParams(MATCH_PARENT, dp(48)).apply { topMargin = dp(10) },
        )

        form.addView(heading(getString(R.string.secret_list_label)).apply { setPadding(0, dp(14), 0, dp(4)) })
        listView = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        form.addView(listView, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        column.addView(form, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        val build = card()
        build.addView(heading(getString(R.string.secret_parts_label)))
        partsInput = field(getString(R.string.secret_parts_hint), numeric = true).apply { setText(DEFAULT_PARTS.toString()) }
        build.addView(partsInput, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(6) })
        build.addView(
            button(getString(R.string.secret_generate), ButtonStyle.PRIMARY) { generate() },
            LinearLayout.LayoutParams(MATCH_PARENT, dp(52)).apply { topMargin = dp(12) },
        )
        column.addView(build, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) })

        statusView = messageView()
        column.addView(statusView, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) })

        resultCard = card().apply { visibility = View.GONE }
        resultCard.addView(
            labelRow(getString(R.string.secret_result_label), getString(R.string.copy)) {
                copy(resultView.text.toString())
            }
        )
        resultView = mono("")
        resultCard.addView(resultView, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        column.addView(resultCard, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = dp(10) })

        return screenView(column)
    }

    /** The list as it stands: one row per entry, the address under its name, a cross to take it back out. */
    private fun render() {
        listView.removeAllViews()
        if (entries.isEmpty()) {
            listView.addView(
                label(getString(R.string.secret_list_empty), 12f, mutedColor).apply { setPadding(0, dp(4), 0, dp(4)) }
            )
            return
        }
        for (entry in entries) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(6), 0, dp(6))
            }
            val texts = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
            texts.addView(label(entry.name, 14f, textColor, bold = true))
            texts.addView(
                label(entry.value, 11f, mutedColor).apply {
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.MIDDLE
                }
            )
            row.addView(texts, LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f))
            row.addView(
                button("✕", ButtonStyle.SMALL) {
                    entries.remove(entry)
                    render()
                },
                LinearLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT).apply { marginStart = dp(8) },
            )
            listView.addView(row)
        }
    }

    private fun add() {
        // As in the block: the name is a constant there, so anything that is not a letter, a digit or an underscore
        // becomes one, and the app can ask for it by exactly what is shown in the list.
        val name = nameInput.text.toString().trim().uppercase(Locale.ROOT).replace(NOT_IN_NAME, "_")
        val value = valueInput.text.toString().trim()
        when {
            name.isEmpty() -> showMessage(statusView, getString(R.string.secret_no_name), error = true)
            !NAME.matches(name) -> showMessage(statusView, getString(R.string.secret_bad_name), error = true)
            value.isEmpty() -> showMessage(statusView, getString(R.string.secret_no_value), error = true)
            entries.any { it.name == name } -> showMessage(statusView, getString(R.string.secret_duplicate, name), error = true)
            else -> {
                entries += Entry(name, value)
                nameInput.setText("")
                valueInput.setText("")
                render()
                showMessage(statusView, getString(R.string.secret_added, name), error = false)
            }
        }
    }

    private fun generate() {
        if (entries.isEmpty()) {
            showMessage(statusView, getString(R.string.secret_no_entries), error = true)
            return
        }
        val parts = partsInput.text.toString().trim().toIntOrNull()?.coerceIn(2, 8) ?: DEFAULT_PARTS
        val made = entries.map { entry ->
            val (key, pieces) = SecretStrings.newSecret(entry.value, parts)
            Made(entry, key, pieces)
        }
        // The app's own decoding, run over every entry before the block is offered.
        val broken = made.filter { SecretStrings.decode(it.key, *it.pieces.toTypedArray()) != it.entry.value }
        resultView.text = block(made)
        resultCard.visibility = View.VISIBLE
        if (broken.isEmpty()) showMessage(statusView, getString(R.string.secret_ok, made.size), error = false)
        else showMessage(statusView, getString(R.string.secret_bad, broken.joinToString(", ") { it.entry.name }), error = true)
    }

    /** The two maps `AppConfig.kt` holds: every entry, its key, its pieces, and nothing else. */
    private fun block(made: List<Made>): String {
        val text = StringBuilder()
        text.append("    private val SECRET_KEYS: Map<String, ByteArray> = mapOf(\n")
        made.forEachIndexed { index, item ->
            text.append("        \"").append(item.entry.name).append("\" to byteArrayOf(")
            text.append(item.key.joinToString(", "))
            text.append(")")
            if (index < made.size - 1) text.append(",")
            text.append("\n")
        }
        text.append("    )\n\n")
        text.append("    private val SECRET_PARTS: Map<String, Array<String>> = mapOf(\n")
        made.forEachIndexed { index, item ->
            text.append("        \"").append(item.entry.name).append("\" to arrayOf(")
            text.append(item.pieces.joinToString(", ") { piece -> "\"$piece\"" })
            text.append(")")
            if (index < made.size - 1) text.append(",")
            text.append("\n")
        }
        text.append("    )")
        return text.toString()
    }

    private companion object {
        /** The names a constant may take: as in the block, so that the app can ask for it. */
        val NAME = Regex("[A-Z][A-Z0-9_]*")

        /** Anything that cannot stand in a constant's name. */
        val NOT_IN_NAME = Regex("[^A-Za-z0-9_]")

        /** Five pieces: no single literal then holds enough of an address to read it. */
        const val DEFAULT_PARTS = 5

        const val KEY_NAMES = "secretNames"
        const val KEY_VALUES = "secretValues"
    }
}
