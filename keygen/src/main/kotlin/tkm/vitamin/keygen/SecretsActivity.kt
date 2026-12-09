package tkm.vitamin.keygen

import android.os.Bundle
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.StringRes
import tkm.vitamin.license.SecretStrings

/**
 * «Секреты»: an address goes in, a block of Kotlin comes out — the key of its own and the pieces the address was cut
 * into. The block belongs in `AppConfig.kt`, in place of the one standing there, and the app is rebuilt afterwards.
 *
 * The check under the button is the app's own decoding path: the block is decoded back before it is offered, so a
 * piece pasted wrongly, or a block from another key, would not go unnoticed.
 */
class SecretsActivity : KeygenActivity() {

    /** The two addresses the app carries: what each one feeds and what its constants are called. */
    private enum class Target(@StringRes val label: Int, val prefix: String, val property: String) {
        LINKS(R.string.secret_target_links, "LINKS_URL", "SUBSCRIPTION_LINKS_URL"),
        UPDATE(R.string.secret_target_update, "UPDATE_URL", "UPDATE_JSON_URL"),
    }

    private var target = Target.LINKS

    private lateinit var valueInput: EditText
    private lateinit var partsInput: EditText
    private lateinit var targetsRow: LinearLayout
    private lateinit var statusView: TextView
    private lateinit var resultCard: LinearLayout
    private lateinit var resultView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(buildContent())
        applyTheme()
        renderTargets()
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

        form.addView(heading(getString(R.string.secret_target_label)).apply { setPadding(0, dp(14), 0, dp(8)) })
        targetsRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        form.addView(targetsRow, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        form.addView(heading(getString(R.string.secret_value_label)).apply { setPadding(0, dp(14), 0, dp(6)) })
        valueInput = field(getString(R.string.secret_value_hint), numeric = false).apply { isSingleLine = false }
        form.addView(valueInput, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        form.addView(heading(getString(R.string.secret_parts_label)).apply { setPadding(0, dp(12), 0, dp(6)) })
        partsInput = field(getString(R.string.secret_parts_hint), numeric = true).apply { setText(DEFAULT_PARTS.toString()) }
        form.addView(partsInput, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

        form.addView(
            button(getString(R.string.secret_generate), ButtonStyle.PRIMARY) { generate() },
            LinearLayout.LayoutParams(MATCH_PARENT, dp(52)).apply { topMargin = dp(14) },
        )
        column.addView(form, LinearLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))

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

    /** The two addresses as chips: the chosen one is the one the next block is written for. */
    private fun renderTargets() {
        targetsRow.removeAllViews()
        for (item in Target.entries) {
            val selected = item == target
            val chip = button(getString(item.label), if (selected) ButtonStyle.PRIMARY else ButtonStyle.SECONDARY) {
                target = item
                renderTargets()
            }
            targetsRow.addView(chip, LinearLayout.LayoutParams(WRAP_CONTENT, dp(44)).apply { marginEnd = dp(8) })
        }
    }

    private fun generate() {
        val value = valueInput.text.toString().trim()
        if (value.isEmpty()) {
            showMessage(statusView, getString(R.string.secret_no_value), error = true)
            return
        }
        val parts = partsInput.text.toString().trim().toIntOrNull()?.coerceIn(2, 8) ?: DEFAULT_PARTS
        val (key, pieces) = SecretStrings.newSecret(value, parts)
        // The same decoding the app does: a block that does not come back is not offered for copying.
        val back = SecretStrings.decode(key, *pieces.toTypedArray())
        resultView.text = block(key, pieces)
        resultCard.visibility = View.VISIBLE
        if (back == value) showMessage(statusView, getString(R.string.secret_ok, pieces.size), error = false)
        else showMessage(statusView, getString(R.string.secret_bad), error = true)
    }

    /** Exactly what `AppConfig.kt` holds: the key, the pieces, and the property that puts them back together. */
    private fun block(key: ByteArray, pieces: List<String>): String {
        val text = StringBuilder()
        text.append("    private val ").append(target.prefix).append("_KEY = byteArrayOf(")
        text.append(key.joinToString(", "))
        text.append(")\n")
        pieces.forEachIndexed { index, piece ->
            text.append("    private const val ").append(target.prefix).append("_P").append(index + 1)
            text.append(" = \"").append(piece).append("\"\n")
        }
        text.append("\n    val ").append(target.property).append(": String by lazy(LazyThreadSafetyMode.NONE) {\n")
        text.append("        SecretStrings.decode(").append(target.prefix).append("_KEY")
        pieces.indices.forEach { index ->
            text.append(", ").append(target.prefix).append("_P").append(index + 1)
        }
        text.append(")\n    }")
        return text.toString()
    }

    private companion object {
        /** Four pieces: no single literal then holds enough of an address to read it. */
        const val DEFAULT_PARTS = 4
    }
}
