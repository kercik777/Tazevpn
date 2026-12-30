package tkm.vitamin.vpn.route

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SimpleRulesTest {
    @Test fun parsesDomainAndIpDestinations() {
        assertEquals("example.com", SimpleRules.hostOf("example.com:443"))
        assertEquals("192.0.2.1", SimpleRules.hostOf("192.0.2.1:443"))
        assertEquals("2001:db8::1", SimpleRules.hostOf("[2001:db8::1]:443"))
        assertEquals("2001:db8::1", SimpleRules.hostOf("2001:db8::1"))
        assertEquals(listOf("suffix:sub.example.com", "suffix:example.com", "keyword:example", "suffix:com"), SimpleRules.lines("sub.example.com"))
        assertEquals(listOf("ip:192.0.2.1"), SimpleRules.lines("192.0.2.1"))
    }

    @Test fun movesFixedAddressRuleToNewOutbound() {
        val profile = RouteProfile.defaultProfile()
        val target = "suffix:example.com"
        assertTrue(SimpleRules.add(profile, target, OutboundIds.DIRECT))
        assertTrue(SimpleRules.has(profile, target, OutboundIds.DIRECT))
        assertTrue(SimpleRules.add(profile, target, OutboundIds.PROXY))
        assertFalse(SimpleRules.has(profile, target, OutboundIds.DIRECT))
        assertTrue(SimpleRules.has(profile, target, OutboundIds.PROXY))
        assertEquals(listOf(OutboundIds.PROXY), SimpleRules.holders(profile, target))
    }

    @Test fun appPackageRulesCanBeMovedBetweenTargets() {
        val profile = RouteProfile.defaultProfile()
        val target = "package:com.example.vpn"
        assertTrue(SimpleRules.add(profile, target, OutboundIds.DIRECT))
        assertTrue(SimpleRules.has(profile, target, OutboundIds.DIRECT))
        assertTrue(SimpleRules.add(profile, target, OutboundIds.BLOCK))
        assertFalse(SimpleRules.has(profile, target, OutboundIds.DIRECT))
        assertTrue(SimpleRules.has(profile, target, OutboundIds.BLOCK))
    }

    @Test fun aCustomServerRuleKeepsItsTargetAndCanBeRemoved() {
        val profile = RouteProfile.defaultProfile()
        val target = "keyword:example"
        assertTrue(SimpleRules.add(profile, target, 42L, "Test server"))
        assertTrue(SimpleRules.has(profile, target, 42L))
        assertEquals(listOf(42L), SimpleRules.holders(profile, target))
        SimpleRules.remove(profile, target, 42L)
        assertFalse(SimpleRules.has(profile, target, 42L))
        assertTrue(profile.rules.isEmpty())
    }
}
