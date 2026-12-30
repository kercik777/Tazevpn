package tkm.vitamin.vpn.route

/** Creates an editable custom copy of a route rule with a unique name. */
object RouteRuleCopy {
    private val numberedRule = Regex("rule_(\\d{1,6})")
    private val numericSuffix = Regex(" \\d{1,4}$")

    fun nextRuleName(rules: List<RouteRule>): String {
        val used = rules.mapTo(HashSet()) { it.name }
        var number = rules.mapNotNull { numberedRule.matchEntire(it.name)?.groupValues?.get(1)?.toIntOrNull() }
            .maxOrNull() ?: 0
        do number++ while ("rule_$number" in used)
        return "rule_$number"
    }

    fun name(source: String, rules: List<RouteRule>): String {
        if (source.isBlank() || numberedRule.matches(source)) return nextRuleName(rules)
        val used = rules.mapTo(HashSet()) { it.name }
        val base = source.replace(numericSuffix, "")
        return generateSequence(2) { it + 1 }.map { "$base $it" }.first { it !in used }
    }

    /** Endpoint preference rules are owned by the endpoint and are not independently duplicable. */
    fun of(rule: RouteRule, rules: List<RouteRule>): RouteRule? {
        if (rule.type == RuleType.ENDPOINT_PREFERRED_BY.id) return null
        return rule.copy().apply {
            name = RouteRuleCopy.name(rule.name, rules)
            type = RuleType.CUSTOM.id
        }
    }
}
