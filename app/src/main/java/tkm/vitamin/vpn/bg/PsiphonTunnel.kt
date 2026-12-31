package tkm.vitamin.vpn.bg

import android.content.Context
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import tkm.vitamin.vpn.ktx.Logs
import tkm.vitamin.vpn.outbound.json.JsonArray
import tkm.vitamin.vpn.outbound.json.JsonInput
import tkm.vitamin.vpn.outbound.json.JsonObject
import tkm.vitamin.vpn.outbound.json.jsonObjectOf
import java.io.File

/**
 * The Psiphon tunnel as upstream runs it (core/internal/psiphon): the ConsoleClient binary is packaged as
 * `libpsiphon.so` so Android extracts it into nativeLibraryDir, started with a JSON config for one egress region, and
 * announces its local SOCKS proxy on stderr as JSON notices. What comes out is a plain SOCKS5 proxy on 127.0.0.1,
 * which the app turns into an ordinary server of its own — no core changes, no protocol of ours.
 */
object PsiphonTunnel {

    class Tunnel(@JvmField val region: String, @JvmField val port: Int)

    /** A region the tunnel can be asked for; a 2-letter ISO code, "" meaning "wherever Psiphon lands". */
    @JvmField
    val REGIONS: List<String> = listOf(
        "", "AT", "BE", "BG", "CA", "CH", "CZ", "DE", "DK", "EE", "ES", "FI", "FR", "GB", "HU", "IE", "IN",
        "IT", "JP", "LT", "LV", "NL", "NO", "PL", "RO", "SE", "SG", "SK", "US",
    )

    @Volatile
    private var session: Session? = null

    private class Session(val process: Process, val directory: File, val tunnel: Tunnel) {
        fun stop() {
            try {
                process.destroy()
            } catch (e: Exception) {
                Logs.w(e)
            }
            directory.deleteRecursively()
        }
    }

    fun running(): Tunnel? = session?.tunnel

    /** The binary is only there when the build produced it: the row that uses it hides itself otherwise. */
    fun available(context: Context): Boolean = binary(context) != null

    private fun binary(context: Context): File? = try {
        val file = File(context.applicationInfo.nativeLibraryDir, "libpsiphon.so")
        file.takeIf { it.isFile && it.canExecute() }
    } catch (e: Exception) {
        Logs.w(e)
        null
    }

    fun stop() {
        session?.let { current ->
            session = null
            current.stop()
        }
    }

    /** Blocks until the tunnel is up (up to 50 s, the psiphon-tunnel-core budget) and gives the port it listens on. */
    suspend fun start(context: Context, region: String): Result<Tunnel> = withContext(Dispatchers.IO) {
        stop()
        val bin = binary(context) ?: return@withContext Result.failure(
            IllegalStateException("the Psiphon tunnel is not part of this build"),
        )
        val directory = File(context.cacheDir, "psiphon-${System.currentTimeMillis()}")
        try {
            if (!directory.mkdirs()) throw IllegalStateException("cannot create ${directory.name}")
            val config = File(directory, "psiphon.json")
            config.writeText(config(region, directory))
            val process = ProcessBuilder(bin.absolutePath, "-config", config.absolutePath)
                .directory(directory)
                .start()
            val port = awaitProxyPort(process)
            if (port <= 0) {
                try {
                    process.destroy()
                } catch (e: Exception) {
                    Logs.w(e)
                }
                directory.deleteRecursively()
                return@withContext Result.failure(IllegalStateException("the tunnel did not come up"))
            }
            val tunnel = Tunnel(region, port)
            session = Session(process, directory, tunnel)
            Result.success(tunnel)
        } catch (e: Exception) {
            Logs.w(e)
            directory.deleteRecursively()
            Result.failure(e)
        }
    }

    /**
     * The notices of psiphon-tunnel-core: one JSON object per line on stderr, the proxy announced by
     * `ListeningSocksProxyPort` and the tunnel by a `Tunnels` count above zero. Both are needed before a dial can work.
     */
    private suspend fun awaitProxyPort(process: Process): Int = coroutineScope {
        val notices = Channel<JsonObject>(Channel.UNLIMITED)
        val reader = launch(Dispatchers.IO) {
            try {
                process.errorStream.bufferedReader().useLines { lines ->
                    for (line in lines) {
                        val notice = JsonInput.parseObjectOrNull(line) ?: continue
                        notices.trySend(notice)
                    }
                }
            } catch (e: Exception) {
                Logs.w(e)
            } finally {
                notices.close()
            }
            // Kept drained: a full stderr pipe would stall the tunnel.
            try {
                process.inputStream.skip(Long.MAX_VALUE)
            } catch (_: Exception) {
            }
        }
        var socksPort = 0
        var tunnelsUp = false
        val port = withTimeoutOrNull(TUNNEL_TIMEOUT_MS) {
            for (notice in notices) {
                when (notice.string("noticeType")) {
                    "ListeningSocksProxyPort" -> notice.obj("data").int("port").takeIf { it > 0 }?.let { socksPort = it }
                    "Tunnels" -> if (notice.obj("data").int("count") > 0) tunnelsUp = true
                    "Alert", "Exiting" -> Logs.w("psiphon: ${notice.obj("data")}")
                }
                if (tunnelsUp && socksPort > 0) return@withTimeoutOrNull socksPort
                if (notice.string("noticeType") == "Exiting") return@withTimeoutOrNull 0
            }
            null
        }
        reader.cancel()
        port ?: 0
    }

    /** BuildConfigJSON (core/internal/psiphon/config.go), field for field. */
    private fun config(region: String, directory: File): String {
        val config = jsonObjectOf(
            "PropagationChannelId" to PROPAGATION_CHANNEL_ID,
            "SponsorId" to SPONSOR_ID,
            "ClientPlatform" to "Android",
            "ClientVersion" to "1",
            "RemoteServerListURLs" to JsonArray().add(jsonObjectOf("URL" to base64(SERVER_LIST_URL))),
            "RemoteServerListSignaturePublicKey" to SERVER_LIST_SIGNATURE_KEY,
            "DataRootDirectory" to directory.absolutePath,
            "LocalSocksProxyPort" to 0,
            "DisableLocalHTTPProxy" to true,
            "DisableTactics" to false,
            "TunnelPoolSize" to 1,
            "EstablishTunnelTimeoutSeconds" to 45,
            "LimitTunnelProtocols" to JsonArray().apply { TUNNEL_PROTOCOLS.forEach { add(it) } },
            "EmitDiagnosticNotices" to false,
        )
        val code = region.trim().uppercase()
        if (code.length == 2) config["EgressRegion"] = code
        return config.toCompact()
    }

    private fun base64(text: String): String = Base64.encodeToString(text.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)

    private const val PROPAGATION_CHANNEL_ID = "FFFFFFFFFFFFFFFF"
    private const val SPONSOR_ID = "FFFFFFFFFFFFFFFF"
    private const val SERVER_LIST_URL = "https://s3.amazonaws.com//psiphon/web/mjr4-p23r-puwl/server_list_compressed"
    private const val SERVER_LIST_SIGNATURE_KEY = "MIICIDANBgkqhkiG9w0BAQEFAAOCAg0AMIICCAKCAgEAt7Ls+/39r+T6zNW7GiVpJfzq/xvL9SBH" +
        "5rIFnk0RXYEYavax3WS6HOD35eTAqn8AniOwiH+DOkvgSKF2caqk/y1dfq47Pdymtwzp9ikpB1C5" +
        "OfAysXzBiwVJlCdajBKvBZDerV1cMvRzCKvKwRmvDmHgphQQ7WfXIGbRbmmk6opMBh3roE42Kcot" +
        "LFtqp0RRwLtcBRNtCdsrVsjiI1Lqz/lH+T61sGjSjQ3CHMuZYSQJZo/KrvzgQXpkaCTdbObxHqb6" +
        "/+i1qaVOfEsvjoiyzTxJADvSytVtcTjijhPEV6XskJVHE1Zgl+7rATr/pDQkw6DPCNBS1+Y6fy7G" +
        "stZALQXwEDN/qhQI9kWkHijT8ns+i1vGg00Mk/6J75arLhqcodWsdeG/M/moWgqQAnlZAGVtJI1O" +
        "geF5fsPpXu4kctOfuZlGjVZXQNW34aOzm8r8S0eVZitPlbhcPiR4gT/aSMz/wd8lZlzZYsje/Jr8" +
        "u/YtlwjjreZrGRmG8KMOzukV3lLmMppXFMvl4bxv6YFEmIuTsOhbLTwFgh7KYNjodLj/LsqRVfwz" +
        "31PgWQFTEPICV7GCvgVlPRxnofqKSjgTWI4mxDhBpVcATvaoBl1L/6WLbFvBsoAUBItWwctO2xal" +
        "KxF5szhGm8lccoc5MZr8kfE0uxMgsxz4er68iCID+rsCAQM="

    /** The protocols psiphon-tunnel-core may use: everything but the in-proxy ones, as upstream limits it. */
    private val TUNNEL_PROTOCOLS = listOf(
        "SSH", "OSSH", "TLS-OSSH", "UNFRONTED-MEEK-OSSH", "UNFRONTED-MEEK-HTTPS-OSSH",
        "UNFRONTED-MEEK-SESSION-TICKET-OSSH", "QUIC-OSSH", "SHADOWSOCKS-OSSH", "FRONTED-MEEK-OSSH",
        "FRONTED-MEEK-CDN-OSSH", "FRONTED-MEEK-HTTP-OSSH", "FRONTED-MEEK-CDN-HTTP-OSSH",
        "FRONTED-MEEK-QUIC-OSSH", "FRONTED-MEEK-CDN-QUIC-OSSH",
    )

    private const val TUNNEL_TIMEOUT_MS = 50_000L
}
