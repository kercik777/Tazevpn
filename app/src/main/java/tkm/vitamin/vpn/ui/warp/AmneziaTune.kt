package tkm.vitamin.vpn.ui.warp

import tkm.vitamin.vpn.outbound.types.WireGuard
import java.security.SecureRandom

/**
 * The camouflage presets the WireGuard editor tries on its own before the user tries them by hand. Every preset is a
 * set of I1-I5 packets in the form the core's signature generator writes them (`<b 0x…>`), so a preset that connects
 * is stored exactly like a generated one.
 */
object AmneziaTune {

    class Preset(@JvmField val name: String, @JvmField val packets: List<String>)

    /** Cloudflare's own handshake headers: the endpoint expects the standard ones, only the packets are the gamble. */
    fun apply(base: WireGuard, preset: Preset): WireGuard {
        base.enable_amnezia = true
        base.jc = 4
        base.jmin = 40
        base.jmax = 70
        base.h1 = "1"
        base.h2 = "2"
        base.h3 = "3"
        base.h4 = "4"
        base.i1 = preset.packets.getOrElse(0) { "" }
        base.i2 = preset.packets.getOrElse(1) { "" }
        base.i3 = preset.packets.getOrElse(2) { "" }
        base.i4 = preset.packets.getOrElse(3) { "" }
        base.i5 = preset.packets.getOrElse(4) { "" }
        return base
    }

    /** QUIC first when the core could capture it, then the shapes a filtered network sees anyway. */
    fun presets(quic: List<String>): List<Preset> = buildList {
        if (quic.isNotEmpty()) add(Preset("QUIC", quic))
        add(Preset("DNS", DNS_PACKETS))
        add(Preset("STUN", STUN_PACKETS))
        add(Preset("Random", randomPackets()))
    }

    /** A DNS A/AAAA query for a name every resolver knows; the transaction ids are fixed, they carry nothing. */
    private val DNS_PACKETS = listOf(
        "518b01000001000000000000037777770a636c6f7564666c61726503636f6d0000010001",
        "d878010000010000000000000a636c6f7564666c61726503636f6d00001c0001",
        "b86e01000001000000000000036f6e65036f6e65036f6e65036f6e650000010001",
    ).map { "<b 0x$it>" }

    /** A STUN binding request: the first packet a call setup sends, and one no filter drops. */
    private val STUN_PACKETS = listOf(
        "000100002112a442849ad10b90dad51ecff386e0",
        "000100002112a4424b9f329d7b22e939b2de8383",
    ).map { "<b 0x$it>" }

    private fun randomPackets(): List<String> {
        val random = SecureRandom()
        return (0 until 5).map {
            val bytes = ByteArray(40 + random.nextInt(41))
            random.nextBytes(bytes)
            // A QUIC long header: the first byte's high bits are what a DPI looks at first.
            bytes[0] = 0xC0.toByte()
            "<b 0x" + bytes.joinToString("") { b -> "%02x".format((b.toInt() and 0xFF)) } + ">"
        }
    }
}
