package tkm.vitamin.vpn.scan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class IpListParseTest {
    @Test fun normalizesNetworksAndMappedIpv4() {
        assertEquals("192.0.2.0/24", IpListParse.normalizeCidr("192.0.2.42/24"))
        assertEquals("192.0.2.1", IpListParse.normalizeCidr("::ffff:192.0.2.1/128"))
        assertEquals("2001:db8::/32", IpListParse.normalizeCidr("2001:db8::1/32"))
    }

    @Test fun parsesPortsAndDeduplicatesEntries() {
        val result = IpListParse.parseIpListText("192.0.2.1:443\n192.0.2.1 443\n[2001:db8::1]:8443", 53)
        assertEquals(2, result.entries.size)
        assertEquals(1, result.duplicates)
        assertEquals(IpListEntry("192.0.2.1", 443), result.entries[0])
        assertEquals(IpListEntry("2001:db8::1", 8443), result.entries[1])
    }

    @Test fun expandsSmallRangesAndReportsBadTokens() {
        val result = IpListParse.parseIpListText("192.0.2.1-192.0.2.3\nnot-an-ip")
        assertEquals(listOf("192.0.2.1", "192.0.2.2", "192.0.2.3"), result.entries.map { it.cidr })
        assertEquals(1, result.rejected)
        assertTrue(result.samples.single().contains("not-an-ip"))
    }

    @Test fun readsUtf8BomAndFormatsEntriesBackToInput() {
        val bytes = "\uFEFF192.0.2.1:443\n2001:db8::1 8443".toByteArray(Charsets.UTF_8)
        val result = IpListParse.parseIpListText(bytes)
        assertEquals(2, result.entries.size)
        assertEquals("192.0.2.1:443", IpListParse.formatEntry(result.entries[0]))
        assertEquals("[2001:db8::1]:8443", IpListParse.formatEntry(result.entries[1]))
    }
}
