package tkm.vitamin.vpn.route

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteRuleCopyTest {
    @Test fun duplicatesWithUniqueHumanNames() {
        val source = RouteRule().apply { name = "Firefox"; domain.add("example.com") }
        val rules = listOf(source, RouteRule().apply { name = "Firefox 2" })

        val copy = RouteRuleCopy.of(source, rules)!!

        assertNotSame(source, copy)
        assertEquals("Firefox 3", copy.name)
        assertEquals(RuleType.CUSTOM.id, copy.type)
        assertEquals(listOf("example.com"), copy.domain)
        copy.domain.add("other.example")
        assertEquals(listOf("example.com"), source.domain)
    }

    @Test fun numberedRulesUseNextFreeRuleName() {
        val names = listOf("rule_1", "rule_3").map { RouteRule().apply { name = it } }
        assertEquals("rule_4", RouteRuleCopy.name("rule_1", names))
    }

    @Test fun endpointOwnedRulesAreNotDuplicated() {
        val endpoint = RouteRule().apply { type = RuleType.ENDPOINT_PREFERRED_BY.id }
        assertNull(RouteRuleCopy.of(endpoint, listOf(endpoint)))
    }

    @Test fun regularNameGetsIncrementedWithoutNameCollision() {
        val rules = listOf("DNS", "DNS 2", "DNS 3").map { RouteRule().apply { name = it } }
        assertTrue(RouteRuleCopy.name("DNS 2", rules) == "DNS 4")
    }
}
