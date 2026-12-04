package tkm.vitamin.vpn.outbound

import tkm.vitamin.vpn.bg.carrier.NativeHashPolicy
import tkm.vitamin.vpn.outbound.common.Transport
import tkm.vitamin.vpn.outbound.config.flagCountry
import tkm.vitamin.vpn.outbound.json.JsonArray
import tkm.vitamin.vpn.outbound.json.JsonObject
import tkm.vitamin.vpn.outbound.types.Qwdtt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Fixes331Test {
    private fun tls(type: String, alpn: JsonArray?) = Transport().apply { this.type = type }.tlsFor(JsonObject().also { json ->
        json["enabled"] = true
        if (alpn != null) json["alpn"] = alpn
    })

    @Test fun alpnFollowsTheTransportOnlyWhereTheLinkNamedOne() {
        assertEquals(listOf("http/1.1"), tls("ws", JsonArray.of("h2", "http/1.1")).array("alpn").strings())
        assertEquals(listOf("http/1.1"), tls("httpupgrade", JsonArray.of("h2")).array("alpn").strings())
        assertEquals(listOf("h2"), tls("grpc", JsonArray.of("http/1.1")).array("alpn").strings())
        assertEquals(listOf("h2", "http/1.1"), tls("tcp", JsonArray.of("h2", "http/1.1")).array("alpn").strings())
        assertFalse(tls("ws", null).contains("alpn"))
    }

    @Test fun trojanOverGrpcRunsOnXrayWithTheAuthorityOfItsLink() {
        val trojan = tkm.vitamin.vpn.outbound.types.Trojan()
        assertTrue(trojan.parseFromLink("trojan://secret@example.com:443?security=tls&sni=a.example&type=grpc&serviceName=svc&authority=auth.example#n"))
        assertTrue(trojan.isXray())
        val built = trojan.buildXray(BuildContext()).json.toCompact()
        for (part in listOf("\"protocol\":\"trojan\"", "\"password\":\"secret\"", "svc", "auth.example", "a.example")) assertTrue(part, built.contains(part))
    }

    @Test fun anUnverifiedCertificateStaysOnSingBox() {
        val trojan = tkm.vitamin.vpn.outbound.types.Trojan()
        assertTrue(trojan.parseFromLink("trojan://secret@example.com:443?security=tls&allowInsecure=1&type=ws&path=%2Fp#n"))
        assertFalse(trojan.isXray())
        assertFalse(trojan.build(BuildContext()).json.obj("transport").contains("authority"))
    }

    @Test fun flagInTheNameNamesTheCountry() {
        assertEquals("NL", flagCountry("🇳🇱 Нидерланды"))
        assertEquals("FI", flagCountry("[VLESS] 🇫🇮 ws"))
        assertEquals("", flagCountry("Без флага"))
        assertEquals("", flagCountry("🏳️ Белый"))
    }

    @Test fun anAutoProfileLaunchesWithItsOwnHashes() {
        val saved = Qwdtt().apply {
            server = "192.0.2.1"; password = "fixture"; hashSource = "auto"; workers = 108
            hashes = listOf("a".repeat(16), "b".repeat(16))
        }
        val runtime = NativeHashPolicy.runtimeProfile(saved)
        assertEquals(saved.hashes, runtime.hashes)
        assertEquals("manual", runtime.hashSource)
        // The stored profile is not rewritten by the launch.
        assertEquals("auto", saved.hashSource)
    }

    @Test fun anAutoProfileWithoutHashesStopsTheLaunch() {
        val saved = Qwdtt().apply { server = "192.0.2.1"; password = "fixture"; hashSource = "auto" }
        try {
            NativeHashPolicy.runtimeProfile(saved)
            throw AssertionError("a profile without hashes must not launch")
        } catch (_: IllegalStateException) {}
    }
}
