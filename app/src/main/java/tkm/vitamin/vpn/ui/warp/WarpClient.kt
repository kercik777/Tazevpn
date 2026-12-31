package tkm.vitamin.vpn.ui.warp

import tkm.vitamin.vpn.R
import tkm.vitamin.vpn.bg.CoreServiceClient
import tkm.vitamin.vpn.database.DataStore
import tkm.vitamin.vpn.ktx.appProxyHost
import tkm.vitamin.vpn.ktx.Logs
import tkm.vitamin.vpn.ktx.app
import tkm.vitamin.vpn.ktx.appRequestsNeedProxy
import tkm.vitamin.vpn.ktx.appRequestsViaProxy
import tkm.vitamin.vpn.ktx.LOCALHOST
import tkm.vitamin.vpn.outbound.Outbound
import tkm.vitamin.vpn.outbound.json.JsonInput
import tkm.vitamin.vpn.outbound.link.LinkCodec
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID

/** Main-process side of the WARP registration (src/configs/sub/warp.cpp); the core call itself runs in :bg. */
object WarpClient {

    const val TUNNEL_WIREGUARD = "wireguard"
    const val TUNNEL_MASQUE = "masque"
    /** The warp_mode that runs the WireGuard identity as AmneziaWG; it registers as [TUNNEL_WIREGUARD]. */
    const val MODE_AMNEZIA = "amnezia"
    const val DEFAULT_API_HOST = "api.cloudflareclient.com"
    const val TERMS_URL = "https://www.cloudflare.com/application/terms/"

    /** One registration of the requested tunnel type; device id, token and license are not stored (as on the desktop). */
    class Identity(
        val deviceId: String,
        val token: String,
        val license: String,
        val ipv4: String,
        val ipv6: String,
        val privateKey: String,
        val peerPublicKey: String,
        val endpoint: String,
        val reserved: List<String>,
    ) {
        /** `ipv4/32`, `ipv6/128` (dialog_manage_routes.cpp:481-483). */
        val addresses: List<String>
            get() = listOfNotNull(
                ipv4.takeIf { it.isNotEmpty() }?.let { "$it/32" },
                ipv6.takeIf { it.isNotEmpty() }?.let { "$it/128" },
            )

        /** The endpoint split into host (IPv6 unbracketed) and port (edit_wireguard.cpp:44-49); null without a port. */
        fun endpointHostPort(): Pair<String, String>? {
            val sep = endpoint.lastIndexOf(':')
            if (sep <= 0) return null
            var host = endpoint.substring(0, sep)
            if (host.startsWith('[') && host.endsWith(']')) host = host.substring(1, host.length - 1)
            return host to endpoint.substring(sep + 1)
        }
    }

    fun modeName(mode: String): String = app.getString(
        when (mode) {
            TUNNEL_MASQUE -> R.string.warp_mode_masque
            MODE_AMNEZIA -> R.string.warp_mode_amnezia
            else -> R.string.warp_mode_wireguard
        }
    )

    /** generate.cpp:559-571: the key, endpoint or addresses of the active mode, or the amnezia packets, are missing. */
    fun isGenerated(): Boolean {
        val mode = DataStore.warpMode
        return if (mode == TUNNEL_MASQUE) {
            DataStore.warpMasquePrivateKey.isNotEmpty() && DataStore.warpMasquePeerPublicKey.isNotEmpty() &&
                DataStore.warpMasqueEp.isNotEmpty() && DataStore.warpMasqueIfcAddrs.isNotEmpty()
        } else {
            DataStore.warpPrivateKey.isNotEmpty() && DataStore.warpPublicKey.isNotEmpty() &&
                DataStore.warpEp.isNotEmpty() && DataStore.warpIfcAddrs.isNotEmpty() &&
                (mode != MODE_AMNEZIA || DataStore.warpAmneziaPackets.isNotEmpty())
        }
    }

    /** normalizeWarpApiHosts (dialog_manage_routes.cpp:38-49). */
    fun normalizeApiHosts(text: String?): List<String> {
        val hosts = ArrayList<String>()
        for (line in text.orEmpty().split('\n')) {
            var host = line.trim().lowercase()
            if (host.startsWith("https://")) host = host.substring(8)
            else if (host.startsWith("http://")) host = host.substring(7)
            val end = host.indexOfFirst { it == '/' || it == '?' || it == '#' }
            if (end >= 0) host = host.substring(0, end)
            if (host.isNotEmpty() && host !in hosts) hosts.add(host)
        }
        return hosts
    }

    /**
     * warpProxy (warp.cpp:10-25) with the Android app-request rule of ktx/Nets.kt httpGet: when app requests use the
     * proxy they go through the mixed inbound, which speaks HTTP; without that inbound a VPN tunnels the request.
     * While no profile runs only net_use_proxy fails, the proxy service mode goes direct. "" is a direct request.
     */
    fun proxy(): String {
        if (!appRequestsViaProxy()) return ""
        if (!DataStore.serviceState.connected) {
            if (appRequestsNeedProxy()) error(app.getString(R.string.warp_proxy_not_started))
            return ""
        }
        if (DataStore.mixedInboundDisabled) return ""
        var host = DataStore.inboundAddress.let { if (it == "::") LOCALHOST else it }
        if (host.contains(':')) host = "[$host]"
        val credentials = if (DataStore.effectiveInboundAuth) {
            val user = LinkCodec.percentEncodeAll(DataStore.listenerUser)
            "$user:${LinkCodec.percentEncodeAll(DataStore.listenerPass)}@"
        } else {
            ""
        }
        return "http://$credentials$host:${DataStore.inboundHttpPort}"
    }

    /** RegisterWarp (warp.cpp:28-54) through ICoreService.warpRegister; failures throw with the core's text. */
    suspend fun register(tunnelType: String): Identity = withContext(Dispatchers.IO) {
        val useCurrent = DataStore.serviceState.connected
        val proxy = if (useCurrent) "" else proxy()
        val hosts = DataStore.warpApiHosts.toTypedArray()
        val fragment = DataStore.warpApiTlsFragment
        val recordFragment = DataStore.warpApiTlsRecordFragment
        val fallbackDelay = if (fragment) DataStore.warpApiTlsFragmentFallbackDelay.trim() else ""
        val raw = try {
            CoreServiceClient.call {
                it.warpRegister(tunnelType, proxy, hosts, useCurrent, fragment, recordFragment, fallbackDelay)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logs.w(e)
            null
        }
        val result = raw?.let { JsonInput.parseObjectOrNull(it) }
            ?: error(app.getString(R.string.warp_core_unreachable))
        val coreError = result.string("error")
        if (coreError.isNotEmpty()) {
            // Some filtered DNS resolvers sinkhole Cloudflare API names to loopback; retrying another API
            // hostname cannot help when both resolve to this device, so explain the actual failure plainly.
            if (LOOPBACK_API_FAILURE.containsMatchIn(coreError)) {
                error(app.getString(R.string.warp_api_dns_loopback))
            }
            error(coreError)
        }
        Identity(
            deviceId = result.string("device_id"),
            token = result.string("token"),
            license = result.string("license"),
            ipv4 = result.string("ipv4"),
            ipv6 = result.string("ipv6"),
            privateKey = result.string("private_key"),
            peerPublicKey = result.string("peer_public_key"),
            endpoint = result.string("endpoint"),
            reserved = result.string("reserved").split(',').map { it.trim() }.filter { it.isNotEmpty() },
        )
    }

    /**
     * GenerateWarpCamouflage (warp.cpp): a fresh offline QUIC flight through ICoreService.genQuicSignature, the
     * amnezia mode's I1-I5. A failure, or anything but one to five non-empty packets, fails with the text to show.
     */
    suspend fun generateCamouflage(): Result<List<String>> = withContext(Dispatchers.IO) {
        val raw = try {
            CoreServiceClient.call { it.genQuicSignature(CAMOUFLAGE_DOMAIN) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logs.w(e)
            null
        }
        val result = raw?.let { JsonInput.parseObjectOrNull(it) }
        val packets = result?.array("packets")?.strings().orEmpty()
        var message = if (result == null) app.getString(R.string.warp_core_unreachable) else result.string("error")
        if (message.isEmpty() && (packets.isEmpty() || packets.size > 5 || packets.any { it.isEmpty() })) {
            message = app.getString(R.string.warp_quic_signature_invalid)
        }
        if (message.isEmpty()) {
            Result.success(packets)
        } else {
            Result.failure(IllegalStateException(app.getString(R.string.warp_quic_signature_failed, message)))
        }
    }

    /** One check: [latency] in ms and the core's text; [connected] means the page came through. */
    class Check(@JvmField val latency: Int, @JvmField val error: String) {
        val connected: Boolean get() = error.isEmpty() && latency >= 0
    }

    /**
     * CheckWarp (warp.cpp) through ICoreService.checkWarp: opens a page through this unsaved WARP, behind the saved
     * server [serverId] when it is > 0. Nothing is written to the database. A MASQUE tunnel a filtered network drops
     * is retried the way PrepareWarp does it: the same endpoint over HTTP/2, then on the edge's other port.
     */
    suspend fun check(outbound: Outbound, serverId: Long = 0L): Check = withContext(Dispatchers.IO) {
        val json = outbound.exportToJson()
        val direct = checkJson(outbound.type, json, serverId)
        if (direct.connected || outbound.type != TUNNEL_MASQUE) return@withContext direct
        if (json.int("http_version") != 2) {
            val h2 = json.copy().apply {
                this["http_version"] = 2
                // The fallback would spend the budget of the check on the version that just failed.
                this["disable_version_fallback"] = true
            }
            val overH2 = checkJson(outbound.type, h2, serverId)
            if (overH2.connected) return@withContext overH2
        }
        // A network that drops a ClientHello without SNI: the edge's own name is the one it expects.
        if (json.obj("tls").string("server_name").isEmpty()) {
            val withSni = json.copy()
            val tls = withSni.obj("tls")
            tls["server_name"] = MASQUE_SNI_FALLBACK
            withSni["tls"] = tls
            val overSni = checkJson(outbound.type, withSni, serverId)
            if (overSni.connected) return@withContext overSni
        }
        // The edge answers on a few ports; a network that blocks one of them usually leaves another.
        for (port in ALT_PORTS) {
            if (json.int("server_port") == port) continue
            val otherPort = json.copy().apply { this["server_port"] = port }
            val onAltPort = checkJson(outbound.type, otherPort, serverId)
            if (onAltPort.connected) return@withContext onAltPort
        }
        direct
    }

    /** The same check for a list at once (the finder): one probe box for all of them, answers in the same order. */
    suspend fun checkMany(candidates: List<Outbound>): List<Check> = withContext(Dispatchers.IO) {
        if (candidates.isEmpty()) return@withContext emptyList()
        val array = tkm.vitamin.vpn.outbound.json.JsonArray()
        candidates.forEach { array.add(tkm.vitamin.vpn.outbound.json.jsonObjectOf("type" to it.type, "json" to it.exportToJson())) }
        val raw = try {
            CoreServiceClient.call { it.checkWarpMany(array.toCompact(), UUID.randomUUID().toString()) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logs.w(e)
            null
        }
        val result = raw?.let { JsonInput.parseObjectOrNull(it) }
        val items = result?.array("results")
        val coreError = result?.string("error").orEmpty()
        candidates.mapIndexed { index, _ ->
            val item = if (items != null && index < items.size) {
                items[index] as? tkm.vitamin.vpn.outbound.json.JsonObject
            } else {
                null
            }
            when {
                item != null -> Check(item.int("latency"), item.string("error"))
                coreError.isNotEmpty() -> Check(-1, coreError)
                else -> Check(-1, app.getString(R.string.warp_core_unreachable))
            }
        }
    }

    private suspend fun checkJson(type: String, json: tkm.vitamin.vpn.outbound.json.JsonObject, serverId: Long): Check {
        val checkId = UUID.randomUUID().toString()
        val raw = try {
            CoreServiceClient.call { it.checkWarp(type, json.toCompact(), serverId, checkId) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logs.w(e)
            null
        }
        val result = raw?.let { JsonInput.parseObjectOrNull(it) }
            ?: return Check(-1, app.getString(R.string.warp_core_unreachable))
        if (result.bool("unsupported")) return Check(-1, "")
        return Check(result.int("latency"), result.string("error"))
    }

    private const val CAMOUFLAGE_DOMAIN = "www.cloudflare.com"

    /** The other ports Cloudflare's MASQUE edge listens on, the ones the desktop retries too. */
    private val ALT_PORTS = intArrayOf(8443, 2408, 4500, 500)

    /** The name Cloudflare's own MASQUE clients present, and the one a DPI expects to see. */
    private const val MASQUE_SNI_FALLBACK = "masque.cloudflareclient.com"
    private val LOOPBACK_API_FAILURE = Regex("""(?i)dial tcp (?:127(?:\.\d{1,3}){3}|\[::1\]):443""")
}
