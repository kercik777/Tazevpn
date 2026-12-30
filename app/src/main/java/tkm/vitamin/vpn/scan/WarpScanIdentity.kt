package tkm.vitamin.vpn.scan

import tkm.vitamin.vpn.database.DataStore
import tkm.vitamin.vpn.outbound.config.WarpHop
import tkm.vitamin.vpn.outbound.json.JsonArray
import tkm.vitamin.vpn.outbound.json.jsonObjectOf
import java.security.MessageDigest

/**
 * The WARP identity a handshake scan runs with: the profile's own key pair, the endpoint Cloudflare handed out and the
 * reserved header bytes of its WireGuard transport. The core builds the profile's own Noise handshake from it, so a
 * "hit" means the endpoint accepted *this* profile - not that the port answered.
 *
 * A MASQUE identity cannot be probed this way: its transport is HTTP/3 or HTTP/2 over TLS, not a WireGuard handshake.
 * The scan is refused rather than reported as a WireGuard result.
 */
object WarpScanIdentity {
    /** The port of a WARP endpoint when the stored one carries none; WARP's own default (WarpHop.outbound). */
    const val DEFAULT_PORT = 2408

    /** What keeps a handshake scan from starting; the UI turns it into a message. */
    enum class Blocker { Missing, Masque }

    class Identity(
        @JvmField val json: String,
        /** A short digest of the identity, so a resumed scan notices a regenerated WARP profile. */
        @JvmField val digest: String,
        @JvmField val port: Int,
    )

    /** Why the stored WARP identity cannot be handshaked with, or null when it can. Reads the settings only. */
    fun blocker(): Blocker? = when {
        DataStore.warpMode == "masque" -> Blocker.Masque
        DataStore.warpPrivateKey.isBlank() || DataStore.warpPublicKey.isBlank() || DataStore.warpEp.isBlank() -> Blocker.Missing
        reservedBytes() == null -> Blocker.Missing
        else -> null
    }

    /** The identity of the stored WARP profile, or null when [blocker] reports a reason. Reads the settings only. */
    fun current(): Identity? {
        if (blocker() != null) return null
        val reserved = reservedBytes() ?: return null
        val json = jsonObjectOf(
            "privateKey" to DataStore.warpPrivateKey.trim(),
            "publicKey" to DataStore.warpPublicKey.trim(),
            "reserved" to JsonArray().also { bytes -> for (byte in reserved) bytes.add(byte) },
        ).toCompact()
        return Identity(json, digest(json), WarpHop.splitEndpoint(DataStore.warpEp, DEFAULT_PORT).second)
    }

    /**
     * The reserved header bytes of the registration: none, or exactly three. Anything else means the stored
     * registration is incomplete, and a handshake built from it could never authenticate.
     */
    private fun reservedBytes(): List<Int>? {
        val values = DataStore.warpReserved.map { it.trim() }.filter { it.isNotEmpty() }
        if (values.isEmpty()) return emptyList()
        if (values.size != 3) return null
        val bytes = ArrayList<Int>(3)
        for (value in values) {
            val byte = value.toIntOrNull() ?: return null
            if (byte !in 0..255) return null
            bytes.add(byte)
        }
        return bytes
    }

    private fun digest(json: String): String =
        MessageDigest.getInstance("SHA-256").digest(json.toByteArray(Charsets.UTF_8))
            .take(8)
            .joinToString("") { "%02x".format(it) }
}
