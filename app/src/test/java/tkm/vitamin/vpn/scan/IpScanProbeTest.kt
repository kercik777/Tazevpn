package tkm.vitamin.vpn.scan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tkm.vitamin.vpn.outbound.json.JsonInput

class IpScanProbeTest {
    @Test
    fun requestPreservesUnsignedSeedAndBoundsChunkOptions() {
        val scan = IpScan(seed = -1L).apply {
            config.ports = listOf(443, 443, 0, 8443)
            config.concurrency = 5000
            config.spawnIntervalMs = 1000
        }
        val encoded = IpScanProbe.request(
            scan,
            listOf(IpListEntry("192.0.2.0/30", 443)),
            cursor = -1,
            maxTargets = 100_000,
            timeoutMs = 500,
            fallbackPort = 2408,
        )
        assertTrue(encoded.contains("\"seed\":18446744073709551615"))
        val json = JsonInput.parseObject(encoded)
        assertEquals(0L, json.integer("cursor"))
        assertEquals(65_536, json.int("maxTargets"))
        assertEquals(true, json.obj("tcp").bool("enabled"))
        assertEquals(500, json.obj("tcp").int("timeout") / 1_000_000)
        assertEquals(1000, json.int("concurrency"))
        assertEquals(2, json.obj("spec").array("defaultPorts").size)
    }

    @Test
    fun dnsResolverRequestSelectsDnsPhaseInsteadOfTcp() {
        val encoded = IpScanProbe.request(
            IpScan(),
            listOf(IpListEntry("192.0.2.10")),
            cursor = 0,
            maxTargets = 16,
            timeoutMs = 1500,
            fallbackPort = 53,
            dns = IpScanProbe.DnsSettings("masterdns", """{"type":"masterdns"}""", "quick"),
        )
        val json = JsonInput.parseObject(encoded)
        assertEquals(false, json.obj("tcp").bool("enabled"))
        assertEquals(true, json.obj("dns").bool("enabled"))
        assertEquals("masterdns", json.obj("dns").string("protocol"))
        assertEquals("""{"type":"masterdns"}""", json.obj("dns").string("configJSON"))
        assertEquals("quick", json.obj("dns").string("level"))
    }

    @Test
    fun xdnsProbeConfigCarriesOnlyTunnelDomains() {
        val finalmask = JsonInput.parseObject(
            """{"udp":[{"type":"filter","settings":{}},{"type":"xdns","settings":{"domains":[{"names":["t.example.net"],"lenLimit":180,"labelLimit":50,"edns0":1232}],"resolvers":[{"addrs":["udp://1.1.1.1"]}]}}]}"""
        )
        val config = JsonInput.parseObject(IpScanProbe.xdnsConfig(finalmask))
        val domain = config.array("domains").single() as tkm.vitamin.vpn.outbound.json.JsonObject
        assertEquals("t.example.net", domain.array("names").single())
        assertEquals(180, domain.int("lenLimit"))
        assertEquals(50, domain.int("labelLimit"))
        assertEquals(1232, domain.int("edns0"))
        assertTrue(config["resolvers"] == null)
    }

    @Test
    fun responseMapsCoreResultsAndErrors() {
        val batch = IpScanProbe.response(
            """{"total":8,"nextCursor":3,"sampledEntries":1,"invalidEntries":0,"results":[{"address":"192.0.2.1","port":0,"probePort":2408,"passed":true,"tcpMs":17}]}"""
        )
        assertEquals(8L, batch.total)
        assertEquals(3L, batch.nextCursor)
        assertEquals("192.0.2.1", batch.results.single().address)
        assertEquals(2408, batch.results.single().probePort)
        assertEquals(17, batch.results.single().latencyMs)

        val failed = IpScanProbe.response("""{"error":"no egress"}""")
        assertEquals("no egress", failed.error)
    }
}
