package tkm.vitamin.vpn.ui.warp

import tkm.vitamin.vpn.outbound.Outbound
import tkm.vitamin.vpn.outbound.OutboundFactory
import tkm.vitamin.vpn.outbound.types.Masque
import tkm.vitamin.vpn.scan.WarpPresets

/**
 * The WARP finder: the stored identity against the endpoint list, one probe build for the whole list. A network that
 * filters a port, or a range that moved, answers here before it costs a failed connection.
 */
object WarpFinder {

    class Found(@JvmField val host: String, @JvmField val port: Int, @JvmField val latency: Int)

    /** The candidates one run tries: the seeded ranges, the documented ports, and the rare ones only when asked. */
    fun endpoints(masque: Boolean, extended: Boolean, limit: Int = CANDIDATES): List<Pair<String, Int>> {
        val hosts = if (masque) addresses(WarpPresets.MASQUE_ENDPOINTS, MASQUE_HOSTS_PER_RANGE)
        else addresses(WarpPresets.WIREGUARD_RANGES, WIREGUARD_HOSTS_PER_RANGE)
        val ports = when {
            masque && extended -> WarpPresets.MASQUE_PORTS
            masque -> WarpPresets.MASQUE_PRIMARY_PORTS
            extended -> WarpPresets.WIREGUARD_ALL_PORTS.take(EXTENDED_PORTS)
            else -> WarpPresets.WIREGUARD_PORTS
        }
        val result = ArrayList<Pair<String, Int>>(limit)
        // Port-major: the documented ports of every host first, so a capped run still covers the ranges.
        for (port in ports) for (host in hosts) {
            if (result.size >= limit) return result
            result.add(host to port)
        }
        return result
    }

    /**
     * The endpoint of [base] moved to each candidate. MASQUE carries the address in `server`/`server_port`, WireGuard
     * in those and in its peer; the rest of the profile — keys, addresses, camouflage — stays as it is.
     */
    fun candidates(base: Outbound, masque: Boolean, extended: Boolean, limit: Int = CANDIDATES): List<Pair<Pair<String, Int>, Outbound>> =
        endpoints(masque, extended, limit).mapNotNull { endpoint ->
            val json = base.exportToJson()
            json["server"] = endpoint.first
            json["server_port"] = endpoint.second
            if (json.contains("peer")) {
                val peer = json.obj("peer")
                peer["address"] = endpoint.first
                peer["port"] = endpoint.second
            }
            val outbound = OutboundFactory.newByType(base.type)
            if (outbound.invalid || !outbound.parseFromJson(json)) null else endpoint to outbound
        }

    /** Runs the batch and keeps what answered, fastest first. */
    suspend fun run(base: Outbound, masque: Boolean, extended: Boolean): List<Found> {
        // A MASQUE candidate opens its whole tunnel inside the probe box, so a run asks fewer of them.
        val candidates = candidates(base, masque, extended, if (masque) MASQUE_CANDIDATES else CANDIDATES)
        if (candidates.isEmpty()) return emptyList()
        val checks = WarpClient.checkMany(candidates.map { it.second })
        return candidates.mapIndexedNotNull { index, (endpoint, _) ->
            val check = checks.getOrNull(index) ?: return@mapIndexedNotNull null
            if (check.connected) Found(endpoint.first, endpoint.second, check.latency) else null
        }.sortedBy { it.latency }
    }

    /** A CIDR family as plain addresses: `.1` of a MASQUE /24 is a plain CDN edge, so it is skipped there. */
    private fun addresses(cidrs: List<String>, perRange: Int): List<String> = buildList {
        for (cidr in cidrs) {
            val slash = cidr.indexOf('/')
            if (slash < 0) {
                add(cidr)
                continue
            }
            val base = cidr.substring(0, slash)
            if (base.contains(':')) {
                // An IPv6 entry is written as one address already (a /64 prefix is not a host).
                add(base)
                continue
            }
            val parts = base.split('.')
            if (parts.size != 4) continue
            val prefix = (parts[0].toIntOrNull() ?: continue) to (parts[1].toIntOrNull() ?: continue)
            val third = parts[2].toIntOrNull() ?: continue
            for (i in 1..perRange) {
                add("${prefix.first}.${prefix.second}.$third.${i + 1}")
            }
        }
    }.distinct()

    private const val CANDIDATES = 48
    private const val MASQUE_CANDIDATES = 24
    private const val MASQUE_HOSTS_PER_RANGE = 3
    private const val WIREGUARD_HOSTS_PER_RANGE = 4
    private const val EXTENDED_PORTS = 8

    /** The outbound's kind, as the screen's switch names it. */
    fun isMasque(outbound: Outbound): Boolean = outbound is Masque || outbound.type == "masque"

    /** Reads a check's answer back into the profile it was for. */
    fun endpointOf(outbound: Outbound): Pair<String, Int>? {
        val json: tkm.vitamin.vpn.outbound.json.JsonObject = outbound.exportToJson()
        val host = json.string("server")
        if (host.isEmpty()) return null
        return host to json.int("server_port")
    }
}
