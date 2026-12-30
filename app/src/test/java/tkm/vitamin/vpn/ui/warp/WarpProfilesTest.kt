package tkm.vitamin.vpn.ui.warp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import tkm.vitamin.vpn.outbound.types.Masque
import tkm.vitamin.vpn.outbound.types.WireGuard

class WarpProfilesTest {

    private val identity = WarpClient.Identity(
        deviceId = "device",
        token = "token",
        license = "license",
        ipv4 = "172.16.0.2",
        ipv6 = "2606:4700:110:8f1a::2",
        privateKey = "private",
        peerPublicKey = "peer",
        endpoint = "198.51.100.2:2408",
        reserved = listOf("1", "2", "3"),
    )

    @Test
    fun createsWireGuardAndAmneziaProfilesFromIndependentIdentity() {
        val plain = WarpProfiles.outbound(WarpClient.TUNNEL_WIREGUARD, "WARP 1", identity) as WireGuard
        assertEquals("WARP 1", plain.name)
        assertEquals("198.51.100.2", plain.server)
        assertEquals(2408, plain.serverPort)
        assertEquals("private", plain.private_key)
        assertEquals("peer", plain.peer.public_key)
        assertEquals(listOf(1, 2, 3), plain.peer.reserved)
        assertFalse(plain.enable_amnezia)

        val amnezia = WarpProfiles.outbound(WarpClient.MODE_AMNEZIA, "WARP 2", identity, listOf("packet")) as WireGuard
        assertTrue(amnezia.enable_amnezia)
        assertEquals("packet", amnezia.i1)
        assertEquals("1", amnezia.h1)
        assertEquals("2", amnezia.h2)
    }

    @Test
    fun createsMasqueProfileAndUniqueNames() {
        val masqueIdentity = WarpClient.Identity(
            deviceId = "device", token = "token", license = "license", ipv4 = "172.16.0.2",
            ipv6 = "2606:4700:110:8f1a::2", privateKey = "private", peerPublicKey = "peer",
            endpoint = "198.51.100.2:443", reserved = emptyList(),
        )
        val masque = WarpProfiles.outbound(WarpClient.TUNNEL_MASQUE, "WARP 3", masqueIdentity) as Masque
        assertEquals("WARP 3", masque.name)
        assertEquals("198.51.100.2", masque.server)
        assertEquals(443, masque.serverPort)
        assertEquals("private", masque.private_key)
        assertEquals("peer", masque.peer_public_key)
        assertEquals(listOf("172.16.0.2/32", "2606:4700:110:8f1a::2/128"), masque.address)
        assertEquals("WARP 2", WarpProfiles.nextName(setOf("WARP 1", "WARP 1 ")))
    }
}
