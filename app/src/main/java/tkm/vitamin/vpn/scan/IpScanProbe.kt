package tkm.vitamin.vpn.scan

import tkm.vitamin.vpn.outbound.json.JsonArray
import tkm.vitamin.vpn.outbound.json.JsonInput
import tkm.vitamin.vpn.outbound.json.JsonObject
import tkm.vitamin.vpn.bg.CoreServiceClient
import tkm.vitamin.vpn.outbound.json.jsonObjectOf

/** Kotlin-side JSON contract for the core/mobile scan bridge; requests are chunked to keep binder calls bounded. */
object IpScanProbe {
    class DnsSettings(
        @JvmField val protocol: String,
        @JvmField val configJson: String,
        @JvmField val level: String,
    )

    /**
     * A WARP handshake probe: the stored profile's identity ([WarpScanIdentity]), the port its endpoint uses when a
     * list entry carries none, and the attempts one endpoint gets.
     */
    class WarpSettings(
        @JvmField val identityJson: String,
        @JvmField val digest: String,
        @JvmField val port: Int,
        @JvmField val attempts: Int,
        @JvmField val timeoutMs: Long,
    )

    class Result(
        @JvmField val address: String,
        @JvmField val port: Int,
        @JvmField val probePort: Int,
        @JvmField val passed: Boolean,
        @JvmField val failedPhase: String,
        @JvmField val error: String,
        @JvmField val latencyMs: Int,
        /** WARP phase only: handshakes sent, handshakes the endpoint answered, and their median round trip. */
        @JvmField val sent: Int,
        @JvmField val answered: Int,
        @JvmField val handshakeMs: Int,
    )

    class Batch(
        @JvmField val error: String,
        @JvmField val total: Long,
        @JvmField val nextCursor: Long,
        @JvmField val aborted: Boolean,
        @JvmField val sampledEntries: Int,
        @JvmField val invalidEntries: Int,
        @JvmField val results: List<Result>,
    )

    /**
     * Make one bounded chunk: a reachability probe, a DNS-tunnel probe of the selected profile, or the WARP handshake of
     * the stored identity. The core refuses a WARP phase that is combined with the other phases.
     */
    @JvmStatic
    fun request(
        scan: IpScan,
        entries: List<IpListEntry>,
        cursor: Long,
        maxTargets: Int,
        timeoutMs: Long,
        fallbackPort: Int,
        dns: DnsSettings? = null,
        warp: WarpSettings? = null,
    ): String {
        val specEntries = JsonArray()
        for (entry in entries) specEntries.add(jsonObjectOf("cidr" to entry.cidr, "port" to entry.port))
        val defaultPorts = JsonArray()
        for (port in ScanConfig.cleanPorts(scan.config.ports)) defaultPorts.add(port)
        val spec = jsonObjectOf(
            "entries" to specEntries,
            "defaultPorts" to defaultPorts,
            "portMode" to scan.config.portMode.key,
            "maxHostsPerEntry" to 0,
            "shuffle" to scan.config.shuffle,
        )
        val unsignedSeed = scan.seed.toULong().toString()
        spec["seed"] = unsignedSeed
        val timeoutNanos = timeoutMs.coerceIn(100, 60_000) * 1_000_000L
        val request = jsonObjectOf(
            "spec" to spec,
            "cursor" to cursor.coerceAtLeast(0),
            "maxTargets" to maxTargets.coerceIn(0, 65_536),
            "tcp" to jsonObjectOf(
                "enabled" to (dns == null && warp == null),
                "timeout" to timeoutNanos,
                "attempts" to 1,
                "fallbackPort" to fallbackPort,
            ),
            "concurrency" to scan.config.concurrency.coerceIn(1, 1000),
            "spawnInterval" to (scan.config.spawnIntervalMs.coerceIn(0, 10_000).toLong() * 1_000_000L),
        )
        dns?.let {
            request["dns"] = jsonObjectOf(
                "enabled" to true,
                "protocol" to it.protocol,
                "configJSON" to it.configJson,
                "level" to it.level,
                "timeout" to timeoutNanos,
            )
        }
        warp?.let {
            request["warp"] = jsonObjectOf(
                "enabled" to true,
                "configJSON" to it.identityJson,
                "attempts" to it.attempts.coerceIn(1, 10),
                "timeout" to (it.timeoutMs.coerceIn(100, 60_000) * 1_000_000L),
                "fallbackPort" to it.port.coerceIn(1, 65_535),
            )
        }
        // JsonObject intentionally supports signed Long only; emit the uint64 seed as a raw JSON number for Go.
        return request.toCompact().replace("\"seed\":\"$unsignedSeed\"", "\"seed\":$unsignedSeed")
    }

    /** Extract only the XDNS domains used for polling candidate resolver addresses from an Xray finalmask. */
    @JvmStatic
    fun xdnsConfig(finalmask: JsonObject): String {
        val mask = finalmask.array("udp").asSequence()
            .mapNotNull { it as? JsonObject }
            .firstOrNull { it.string("type").equals("xdns", ignoreCase = true) }
            ?: error("XDNS profile has no UDP XDNS mask")
        val domains = mask.obj("settings").array("domains")
        require(domains.isNotEmpty()) { "XDNS profile has no probe domain" }
        val copied = JsonArray()
        for (domain in domains) copied.add(domain)
        return jsonObjectOf("domains" to copied).toCompact()
    }

    /** Invoke one chunk over the existing :bg binder; call from an IO dispatcher because core probes block. */
    suspend fun probe(sessionId: String, requestJson: String): Batch =
        CoreServiceClient.call { response(it.scanProbe(sessionId, requestJson)) }

    suspend fun query(sessionId: String, afterSeq: Long): String =
        CoreServiceClient.call { it.queryScan(sessionId, afterSeq) }

    suspend fun stop(sessionId: String) = CoreServiceClient.call { it.stopScan(sessionId) }

    suspend fun checkNetwork(targetsJson: String, timeoutMs: Long): String =
        CoreServiceClient.call { it.scanCheckNetwork(targetsJson, timeoutMs) }

    @JvmStatic
    fun response(json: String): Batch {
        val root = JsonInput.parseObject(json)
        val results = ArrayList<Result>()
        for (value in root.array("results")) {
            val item = value as? tkm.vitamin.vpn.outbound.json.JsonObject ?: continue
            results.add(
                Result(
                    address = item.string("address"),
                    port = item.int("port"),
                    probePort = item.int("probePort"),
                    passed = item.bool("passed"),
                    failedPhase = item.string("failedPhase"),
                    error = item.string("error"),
                    latencyMs = maxOf(
                        item.int("icmpMs"), item.int("tcpMs"), item.int("tlsMs"), item.int("httpMs"), item.int("dnsMs"),
                        item.int("handshakeMs"),
                    ),
                    sent = item.int("sent"),
                    answered = item.int("answered"),
                    handshakeMs = item.int("handshakeMs"),
                )
            )
        }
        return Batch(
            error = root.string("error"),
            total = root.integer("total"),
            nextCursor = root.integer("nextCursor"),
            aborted = root.bool("aborted"),
            sampledEntries = root.int("sampledEntries"),
            invalidEntries = root.int("invalidEntries"),
            results = results,
        )
    }
}
