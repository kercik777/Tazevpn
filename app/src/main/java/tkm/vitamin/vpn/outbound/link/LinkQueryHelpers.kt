package tkm.vitamin.vpn.outbound.link

import tkm.vitamin.vpn.outbound.QtStrings

fun readQueryFlag(query: LinkQuery, key: String, fallback: Boolean): Boolean {
    if (!query.has(key)) return fallback
    return when (QtStrings.trimmed(query.valueFully(key)).lowercase()) {
        "1", "true", "yes", "on", "" -> true
        "0", "false", "no", "off" -> false
        else -> fallback
    }
}
