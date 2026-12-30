package tkm.vitamin.vpn.outbound.common

import tkm.vitamin.vpn.outbound.BuildContext
import tkm.vitamin.vpn.outbound.json.JsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class XrayMuxTest {
    @Test fun absentXhttpExtrasDoNotWarnButMalformedExtrasDo() {
        for (extra in listOf("null", "{}", "")) {
            tkm.vitamin.vpn.validation.ParseDiag.Scope().use { scope ->
                assertTrue(XrayXhttp().parseFromLink("vless://id@example.org:443?type=xhttp&extra=$extra"))
                assertTrue("Unexpected warning for extra=$extra", scope.issues().isEmpty())
            }
        }
        tkm.vitamin.vpn.validation.ParseDiag.Scope().use { scope ->
            XrayXhttp().parseFromLink("vless://id@example.org:443?type=xhttp&extra=broken")
            assertTrue(scope.issues().isNotEmpty())
        }
    }

    @Test fun poolCapAndUdp443RoundTrip() {
        val mux = XrayMultiplex()
        mux.parseFromLink("vless://id@example.org:443?mux=1&mux_max_connections=4&mux_xudp_proxy_udp443=Skip")
        assertEquals(4, mux.maxConnections)
        assertEquals("skip", mux.xudpProxyUDP443)
        val built = mux.build(BuildContext())
        assertEquals(4, (built["maxConnections"] as Number).toInt())
        assertEquals("skip", built["xudpProxyUDP443"])

        val restored = XrayMultiplex()
        restored.parseFromJson(mux.exportToJson())
        assertEquals(4, restored.maxConnections)
        // ParseFromJson also loads the database, so only an import drops values; validate refuses them before a start
        val loaded = XrayMultiplex()
        loaded.parseFromJson(JsonObject().also { it["enabled"] = true; it["xudpProxyUDP443"] = "bogus"; it["maxConnections"] = 99999 })
        assertEquals("bogus", loaded.xudpProxyUDP443)
        assertEquals(99999, loaded.maxConnections)
    }

    @Test fun systemCaOnlyWhenEnabled() {
        val stream = XrayStreamSetting().apply {
            security = "tls"
            tls.serverName = "example.org"
        }
        val outbound = tkm.vitamin.vpn.outbound.json.jsonObjectOf("protocol" to "vless", "streamSettings" to stream.build(BuildContext()).json)
        assertNull(outbound.obj("streamSettings").obj("tlsSettings")["useSystemCA"])
        // The setting applies to the whole Xray outbound (ChainBuilder), the XHTTP download leg included.
        useXraySystemCA(outbound)
        assertTrue(outbound.obj("streamSettings").obj("tlsSettings")["useSystemCA"] == true)
    }

    @Test fun xdnsResolverListIdSurvivesJsonRoundTrip() {
        val stream = XrayStreamSetting()
        stream.parseFromJson(tkm.vitamin.vpn.outbound.json.JsonInput.parseObject(
            """{"network":"kcp","xdnsResolvers":["udp://1.1.1.1"],"xdnsResolverList":42}"""
        ))
        assertEquals(42, stream.xdnsResolvers.ipListId)
        assertFalse(stream.xdnsResolvers.isEmpty())
        val exported = stream.exportToJson()
        assertEquals(42, (exported["xdnsResolverList"] as Number).toInt())
        val restored = XrayStreamSetting()
        restored.parseFromJson(exported)
        assertEquals(42, restored.xdnsResolvers.ipListId)

        val outOfRange = XrayStreamSetting()
        outOfRange.parseFromJson(tkm.vitamin.vpn.outbound.json.JsonInput.parseObject(
            """{"xdnsResolverList":2147483648}"""
        ))
        assertEquals(-1, outOfRange.xdnsResolvers.ipListId)
    }

    @Test fun xdriveSurvivesJson() {
        val stream = XrayStreamSetting()
        stream.parseFromJson(tkm.vitamin.vpn.outbound.json.JsonInput.parseObject(
            """{"network":"xdrive","security":"none","address":"front.example","port":443,
            "xdriveSettings":{"service":"Google Drive","remoteFolder":"q","secrets":["a","b","c"],"pollIntervalMs":250}}"""
        ))
        assertEquals("google-drive", stream.xdrive.service)
        assertEquals(250L, stream.xdrive.pollIntervalMs)
        val json = stream.exportToJson()
        assertEquals("front.example", json["address"])
        assertEquals(3, json.obj("xdriveSettings").array("secrets").size)
    }
}
