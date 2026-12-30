package tkm.vitamin.vpn.route

import java.util.Locale
import tkm.vitamin.vpn.validation.Severity

/** Adds one destination or app target to an existing route profile without disturbing unrelated rule conditions. */
object SimpleRules {
    private val ADDRESS = setOf("domain", "domain_suffix", "domain_keyword", "domain_regex", "rule_set", "ip_cidr")
    private val FIXED = listOf(OutboundIds.DIRECT, OutboundIds.PROXY, OutboundIds.BLOCK, OutboundIds.WARP_BYPASS)

    private fun attr(line: String) = when (line.substringBefore(':')) {
        "suffix" -> "domain_suffix"
        "keyword" -> "domain_keyword"
        "ip" -> "ip_cidr"
        "package" -> "package_name"
        else -> error("Unknown rule line")
    }

    private fun value(line: String) = line.substringAfter(':').trim().let {
        if (attr(line).startsWith("domain")) it.lowercase(Locale.ROOT) else it
    }

    private fun targetOf(rule: RouteRule): Long? = when (rule.effectiveAction()) {
        "reject" -> OutboundIds.BLOCK
        "route" -> rule.outbound_id
        else -> null
    }

    private fun rulesFor(profile: RouteProfile, line: String, outbound: Long): List<RouteRule> {
        val address = attr(line) != "package_name"
        return profile.rules.filter { rule ->
            if (address && outbound < 0) {
                val type = RuleType.ofId(rule.type)
                return@filter type.isSimpleAddress && type.simpleOutbound == outbound
            }
            val allowed = if (address) ADDRESS else setOf("package_name")
            rule.type == RuleType.CUSTOM.id && !rule.disabled && rule.hasMatchConditions() &&
                targetOf(rule) == outbound && rule.nonDefaultAttributes().all { it in allowed }
        }
    }

    fun has(profile: RouteProfile, line: String, outbound: Long): Boolean =
        rulesFor(profile, line, outbound).any { value(line) in it.currentValues(attr(line)) }

    fun holders(profile: RouteProfile, line: String, except: Long? = null): List<Long> =
        (FIXED + profile.rules.map { it.outbound_id }.filter { it > 0 }.distinct())
            .filter { it != except && has(profile, line, it) }

    /** Adds [line] to [outbound], removing it from other targets so that first-match ordering stays unambiguous. */
    fun add(profile: RouteProfile, line: String, outbound: Long, serverName: String = ""): Boolean {
        if (!has(profile, line, outbound)) {
            if (attr(line) != "package_name" && outbound < 0) {
                if (!profile.appendSimpleAddressRule(line, outbound)) return false
            } else {
                if (RouteRule.checkValue(attr(line), value(line))?.severity == Severity.Error) return false
                val rule = rulesFor(profile, line, outbound).firstOrNull() ?: RouteRule().apply {
                    name = uniqueName(profile, ruleName(line, outbound, serverName))
                    if (outbound == OutboundIds.BLOCK) action = "reject" else outbound_id = outbound
                    profile.rules.add(this)
                }
                rule.setValues(attr(line), rule.currentValues(attr(line)) + value(line))
            }
        }
        for (other in holders(profile, line, outbound)) remove(profile, line, other)
        return true
    }

    fun remove(profile: RouteProfile, line: String, outbound: Long) {
        for (rule in rulesFor(profile, line, outbound)) {
            val current = rule.currentValues(attr(line))
            val left = current - value(line)
            if (left.size == current.size) continue
            rule.setValues(attr(line), left)
            if (!rule.hasMatchConditions()) profile.rules.remove(rule)
        }
    }

    /** Hosts that can be narrowed independently: each suffix of a domain, or one exact IP address. */
    fun lines(host: String): List<String> {
        val clean = host.trim().trimEnd('.')
        if (clean.isEmpty()) return emptyList()
        if (isAddress(clean)) return listOf("ip:$clean")
        val labels = clean.lowercase(Locale.ROOT).split('.').filter(String::isNotEmpty)
        if (labels.size < 2) return emptyList()
        val result = labels.indices.mapTo(ArrayList()) { "suffix:" + labels.drop(it).joinToString(".") }
        labels.getOrNull(labels.size - 2)?.takeIf { it.length >= 4 }?.let { result.add(result.size - 1, "keyword:$it") }
        return result
    }

    fun label(line: String): String = when (line.substringBefore(':')) {
        "suffix" -> "*." + line.substringAfter(':')
        "keyword" -> "*" + line.substringAfter(':') + "*"
        else -> line.substringAfter(':')
    }

    /** Host from host:port, IPv4:port, or [IPv6]:port; preserves bare IPv6 addresses. */
    fun hostOf(destination: String): String {
        val text = destination.trim()
        if (text.startsWith("[")) return text.substring(1).substringBefore(']')
        return if (text.count { it == ':' } == 1) text.substringBefore(':') else text
    }

    private fun isAddress(host: String): Boolean = ':' in host || host.split('.').let { parts ->
        parts.size == 4 && parts.all { it.toIntOrNull() in 0..255 }
    }

    private fun ruleName(line: String, outbound: Long, server: String): String {
        val app = attr(line) == "package_name"
        return when (outbound) {
            OutboundIds.DIRECT -> "Applications direct"
            OutboundIds.PROXY -> "Applications through proxy"
            OutboundIds.BLOCK -> "Blocked applications"
            OutboundIds.WARP_BYPASS -> "Applications outside WARP"
            else -> "$server (${if (app) "app" else "address"})"
        }
    }

    private fun uniqueName(profile: RouteProfile, base: String): String =
        generateSequence(1) { it + 1 }.map { if (it == 1) base else "$base $it" }
            .first { candidate -> profile.rules.none { it.name == candidate } }
}
