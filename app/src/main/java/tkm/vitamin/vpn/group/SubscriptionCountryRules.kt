package tkm.vitamin.vpn.group

import java.util.Locale

/** Per-subscription exit-country rules: "HK,JP" keeps those countries; "!RU" excludes one. */
class CountryRules(val keep: Set<String>, val drop: Set<String>) {

    val active: Boolean get() = keep.isNotEmpty() || drop.isNotEmpty()

    /** Unknown country is not grounds for deleting a profile. */
    fun accepts(country: String?): Boolean {
        val code = country.orEmpty().trim().uppercase(Locale.ROOT)
        if (code.isEmpty()) return true
        if (code in drop) return false
        return keep.isEmpty() || code in keep
    }

    companion object {
        @JvmStatic
        fun parse(text: String, problems: MutableList<String>? = null): CountryRules {
            val keep = LinkedHashSet<String>()
            val drop = LinkedHashSet<String>()
            for ((code, excluded) in items(text, problems)) (if (excluded) drop else keep).add(code)
            return CountryRules(keep, drop)
        }

        @JvmStatic
        fun problems(text: String): List<String> = ArrayList<String>().also { items(text, it) }

        @JvmStatic
        fun normalize(text: String): String {
            val keep = LinkedHashSet<String>()
            val drop = LinkedHashSet<String>()
            for ((code, excluded) in items(text, null)) (if (excluded) drop else keep).add(code)
            return (keep + drop.map { "!$it" }).joinToString(",")
        }

        private fun items(text: String, problems: MutableList<String>?): List<Pair<String, Boolean>> {
            val result = ArrayList<Pair<String, Boolean>>()
            for (raw in text.split(',')) {
                val item = raw.trim()
                if (item.isEmpty()) continue
                val excluded = item.startsWith('!')
                val rawCode = (if (excluded) item.drop(1) else item).trim().uppercase(Locale.ROOT)
                if (rawCode.length != 2 || !rawCode.all { it in 'A'..'Z' }) {
                    problems?.add(item)
                    continue
                }
                result += (if (rawCode == "UK") "GB" else rawCode) to excluded
            }
            return result
        }
    }
}
