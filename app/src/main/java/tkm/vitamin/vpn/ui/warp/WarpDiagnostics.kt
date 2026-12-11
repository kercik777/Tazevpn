package tkm.vitamin.vpn.ui.warp

import android.content.Context
import tkm.vitamin.vpn.R
import tkm.vitamin.vpn.bg.proto.CoreConfigs
import tkm.vitamin.vpn.database.DataStore
import tkm.vitamin.vpn.ktx.Logs
import tkm.vitamin.vpn.ktx.readableMessage
import tkm.vitamin.vpn.outbound.config.WarpHop
import tkm.vitamin.vpn.ui.MobileAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

/**
 * What the WARP row is made of and what the app can make of it, in one place: the transport of the active warp_mode,
 * its endpoint, whether the name resolves and the port answers, and the first thing the config generator says about
 * the profile (`skipped` names the reason a profile never reaches the core). A row that connects but carries nothing
 * is diagnosed here instead of in guesses.
 */
object WarpDiagnostics {

    /** Milliseconds a socket probe may spend before its port counts as unreachable. */
    private const val PROBE_TIMEOUT_MS = 4000

    /** Milliseconds one candidate address may take before the next one is counted instead. */
    private const val CANDIDATE_TIMEOUT_MS = 900

    /** The anycast addresses the core tries the tunnel on, in its own order (warpmasque/connection.go). */
    private val CANDIDATES = listOf("162.159.198.2:443", "162.159.199.2:443")

    /** The report as the dialog shows it; every line also goes to the log, so an exported log carries it too. */
    suspend fun report(profileId: Long): String = withContext(Dispatchers.IO) {
        val masque = DataStore.warpMode == WarpClient.TUNNEL_MASQUE
        val rawEndpoint = if (masque) DataStore.warpMasqueEp else DataStore.warpEp
        val addresses = if (masque) DataStore.warpMasqueIfcAddrs else DataStore.warpIfcAddrs
        // The profile completes a bare address with its own default port; the probe must see that same endpoint.
        val (host, port) = WarpHop.splitEndpoint(rawEndpoint, if (masque) 443 else 2408)
        val endpoint = if (host.isEmpty()) "" else "$host:$port"
        val lines = ArrayList<String>()
        lines.add("mode: ${DataStore.warpMode}")
        lines.add("endpoint: ${endpoint.ifEmpty { "-" }}")
        lines.add("addresses: ${addresses.joinToString(", ").ifEmpty { "-" }}")
        if (masque) {
            lines.add("sni: ${DataStore.warpMasqueSni}")
            // Which half of the handshake decides the certificate: a name check, or the key the API returned.
            val byName = "cloudflareclient.com" in DataStore.warpMasqueSni
            lines.add("verify: ${if (byName) "system CA, by name" else "pinned key from the API"}")
            lines.add("http: ${httpMode(DataStore.warpMasqueHttpMode)}")
            lines.add("candidates: " + CANDIDATES.joinToString(", ") { it + if (answers(it)) " open" else " no answer" })
        } else {
            lines.add("reserved: ${DataStore.warpReserved.size} byte(s)")
        }
        lines.addAll(probe(endpoint))
        lines.add(config(profileId))
        lines.forEach { Logs.i("WARP check: $it") }
        lines.joinToString("\n")
    }

    fun show(context: Context, text: String) {
        MobileAlertDialogBuilder(context)
            .setTitle(R.string.warp_diagnostics)
            .setMessage(text)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    /** The endpoint name as the system resolver sees it, then a TCP connect, which only MASQUE can use. */
    private fun probe(endpoint: String): List<String> {
        val separator = endpoint.lastIndexOf(':')
        if (separator <= 0) return listOf("probe: the endpoint has no port")
        var host = endpoint.substring(0, separator)
        if (host.startsWith('[') && host.endsWith(']')) host = host.substring(1, host.length - 1)
        val port = endpoint.substring(separator + 1).toIntOrNull() ?: return listOf("probe: the endpoint has no port")
        val resolved = try {
            InetAddress.getAllByName(host)
        } catch (e: Exception) {
            return listOf("dns: ${e.readableMessage}")
        }
        val lines = ArrayList<String>()
        lines.add("dns: ${resolved.joinToString(", ") { it.hostAddress.orEmpty() }}")
        val tcp = try {
            Socket().use { it.connect(InetSocketAddress(resolved.first(), port), PROBE_TIMEOUT_MS) }
            "tcp $port: open"
        } catch (e: Exception) {
            "tcp $port: ${e.readableMessage}"
        }
        lines.add(tcp)
        lines.add("(WireGuard speaks UDP; TCP says nothing about it. MASQUE tries HTTP/3, then HTTP/2 over TCP.)")
        return lines
    }

    /** A plain TCP connect: on 443 of these addresses it is the port the HTTP/2 carrier of the tunnel uses. */
    private fun answers(endpoint: String): Boolean = try {
        val (host, port) = WarpHop.splitEndpoint(endpoint, 443)
        Socket().use { it.connect(InetSocketAddress(host, port), CANDIDATE_TIMEOUT_MS) }
        true
    } catch (e: Exception) {
        false
    }

    /** What the config generator makes of the profile, including the reason it skips it, if it does. */
    private fun config(profileId: Long): String = try {
        val built = CoreConfigs.buildTest(listOf(profileId))
        when {
            !built.ok -> "config: ${built.error}"
            else -> "config: ok" + (built.skipped[profileId]?.let { ", skipped: $it" } ?: "")
        }
    } catch (e: Exception) {
        "config: ${e.readableMessage}"
    }

    private fun httpMode(mode: Int) = when (mode) {
        1 -> "HTTP/3 only"
        2 -> "HTTP/2"
        else -> "HTTP/3, falling back to HTTP/2"
    }
}
