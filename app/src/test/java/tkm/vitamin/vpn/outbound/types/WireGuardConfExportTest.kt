package tkm.vitamin.vpn.outbound.types

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WireGuardConfExportTest {
    private fun profile(block: WireGuard.() -> Unit = {}) = WireGuard().apply {
        private_key = "wFNC2jmaWZaW3SrWi4FpXDQmVM8KPgtwlahJ8or8i1g="
        address = arrayListOf("10.88.3.164/32")
        dns = arrayListOf("1.1.1.1")
        peer.public_key = "tjMSwMQMt0wGxNHzOQhYuY20//KhyQpAYPpcexim00s="
        peer.address = "162.159.192.1"
        peer.port = 2408
        block()
    }

    @Test fun plainWireGuardStaysPlain() {
        val conf = profile().exportWireGuardConf()!!
        assertTrue(conf.contains("Endpoint = 162.159.192.1:2408"))
        assertTrue(!conf.contains("Jc ="))
        assertTrue(!conf.contains("# Reserved ="))
    }

    @Test fun amneziaWritesItsMasking() {
        val conf = profile {
            enable_amnezia = true
            jc = 4
            jmin = 40
            jmax = 70
            s1 = 15
            h1 = "100-200"
            i1 = "<b 0x01000001000000000000037777770a636c6f7564666c61726503636f6d0000010001>"
            header_protection_key = "MzMzMzMzMzMzMzMzMzMzMzMzMzMzMzMzMzMzMzMzMzM="
            rekey_after_time = "18-22"
            random_trailers = true
            disable_cookies = true
        }.exportWireGuardConf()!!
        assertTrue(conf.contains("Jc = 4"))
        assertTrue(conf.contains("Jmin = 40"))
        assertTrue(conf.contains("Jmax = 70"))
        assertTrue(conf.contains("S1 = 15"))
        assertTrue(conf.contains("H1 = 100-200"))
        assertTrue(conf.contains("I1 = <b 0x01000000"))
        assertTrue(conf.contains("HeaderProtectionKey = MzMz"))
        assertTrue(conf.contains("RekeyAfterTime = 18-22"))
        assertTrue(conf.contains("RandomTrailers = true"))
        assertTrue(conf.contains("DisableCookies = true"))
    }

    @Test fun reservedBytesRideAlongAsAComment() {
        val conf = profile { peer.reserved = arrayListOf(1, 2, 3) }.exportWireGuardConf()!!
        assertTrue(conf.contains("# Reserved = 1,2,3"))
    }

    @Test fun phobosObfuscationHasNoVanillaConf() {
        assertNull(profile { obfs_type = "wg-obfuscator" }.exportWireGuardConf())
    }

    @Test fun keepaliveGoesToTheFileUnchanged() {
        val conf = profile { peer.persistent_keepalive = "25" }.exportWireGuardConf()!!
        assertTrue(conf.contains("PersistentKeepalive = 25"))
    }

    @Test fun multiWordDnsArrivesSplittable() {
        val wg = WireGuard()
        assertTrue(
            wg.parseFromLink(
                listOf(
                    "[Interface]", "PrivateKey = wFNC2jmaWZaW3SrWi4FpXDQmVM8KPgtwlahJ8or8i1g=",
                    "Address = 10.88.3.164/32", "DNS = 1.1.1.1+1.0.0.1", "",
                    "[Peer]", "PublicKey = tjMSwMQMt0wGxNHzOQhYuY20//KhyQpAYPpcexim00s=",
                    "Endpoint = wg.example.org:51111", "AllowedIPs = 0.0.0.0/0",
                ).joinToString("\n"),
            ),
        )
        assertEquals(listOf("1.1.1.1", "1.0.0.1"), wg.dns)
    }
}
