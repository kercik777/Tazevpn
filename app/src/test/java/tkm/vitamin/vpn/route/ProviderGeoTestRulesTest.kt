package tkm.vitamin.vpn.route

import tkm.vitamin.vpn.outbound.json.JsonInput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A server test without the provider's geo file keeps everything but the rules that need it. */
class ProviderGeoTestRulesTest {
    private val config = """{"routing":{"rules":[{"domain":["geosite:ru"],"outboundTag":"direct"},{"ip":["!geoip:ru"],"outboundTag":"proxy"},""" +
        """{"domain":["example.com"],"outboundTag":"block"}]},"dns":{"hosts":{"geosite:ru":"192.0.2.1","example.com":"192.0.2.2"},"servers":[{"address":"1.1.1.1","domains":["geosite:ru"]},"8.8.8.8"]},"outbounds":[{"tag":"proxy"}]}"""

    @Test fun lostProxyRuleUnderDirectDefaultFailsClosedAndRemovesEmptyRule() {
        val profile = RouteProfile.defaultProfile().apply {
            default_outbound_id = OutboundIds.DIRECT
            rules += RouteRule().apply {
                outbound_id = OutboundIds.PROXY
                rule_set += "geosite:ru"
            }
        }
        assertTrue(ProviderGeoAssets.dropLost(profile, setOf("geosite:ru")))
        assertEquals(OutboundIds.PROXY, profile.default_outbound_id)
        assertTrue(profile.rules.isEmpty())
    }

    @Test fun lostDirectRuleDoesNotChangeProxyDefault() {
        val profile = RouteProfile.defaultProfile().apply {
            default_outbound_id = OutboundIds.PROXY
            rules += RouteRule().apply {
                outbound_id = OutboundIds.DIRECT
                rule_set += "geoip:ru"
            }
        }
        assertFalse(ProviderGeoAssets.dropLost(profile, setOf("geoip:ru")))
        assertEquals(OutboundIds.PROXY, profile.default_outbound_id)
        assertTrue(profile.rules.isEmpty())
    }

    @Test fun rulesAndDnsServersNamingTheMissingFileGo() {
        val noSites = JsonInput.parseObject(ProviderGeoAssets.withoutGeoRules(config, "geosite"))
        assertEquals(listOf("proxy", "block"), noSites.obj("routing").array("rules").map { (it as tkm.vitamin.vpn.outbound.json.JsonObject).string("outboundTag") })
        assertEquals(listOf("8.8.8.8"), noSites.obj("dns").array("servers").strings())
        assertEquals(listOf("example.com"), noSites.obj("dns").obj("hosts").keys())
        assertEquals(1, noSites.array("outbounds").size)
        val noIps = JsonInput.parseObject(ProviderGeoAssets.withoutGeoRules(config, "geoip"))
        assertEquals(listOf("direct", "block"), noIps.obj("routing").array("rules").map { (it as tkm.vitamin.vpn.outbound.json.JsonObject).string("outboundTag") })
        assertEquals("not json", ProviderGeoAssets.withoutGeoRules("not json", "geoip"))
    }
}
