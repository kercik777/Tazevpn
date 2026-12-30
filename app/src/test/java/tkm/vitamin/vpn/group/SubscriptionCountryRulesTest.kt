package tkm.vitamin.vpn.group

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SubscriptionCountryRulesTest {

    @Test
    fun parsesAndNormalizesIncludeAndExcludeRules() {
        val rules = CountryRules.parse(" hk, JP, !ru, !cn ")
        assertEquals(setOf("HK", "JP"), rules.keep)
        assertEquals(setOf("RU", "CN"), rules.drop)
        assertEquals("HK,JP,!RU,!CN", CountryRules.normalize(" hk,JP,!ru,!cn,HK "))
        assertEquals("GB", CountryRules.normalize("uk"))
    }

    @Test
    fun acceptsOnlyIncludedCountriesAndHonorsExclusions() {
        val rules = CountryRules.parse("HK,JP,!JP")
        assertTrue(rules.accepts("hk"))
        assertFalse(rules.accepts("JP"))
        assertFalse(rules.accepts("US"))
        assertTrue(CountryRules.parse("!RU").accepts("DE"))
    }

    @Test
    fun unknownCountryIsNeverRejectedAndMalformedRulesAreReported() {
        val rules = CountryRules.parse("HK,!RU")
        assertTrue(rules.accepts(null))
        assertTrue(rules.accepts("  "))
        assertEquals(listOf("USA", "!"), CountryRules.problems("HK,USA,!"))
        assertFalse(CountryRules.parse("USA").active)
    }
}
