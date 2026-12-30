package tkm.vitamin.vpn.outbound.common

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ResolverSourceTest {
    @Test
    fun selectedListMakesOtherwiseBlankSourceNonEmpty() {
        assertTrue(ResolverSource().isEmpty())
        assertTrue(ResolverSource(lines = listOf("", " # ignored")).isEmpty())
        assertFalse(ResolverSource(ipListId = 42).isEmpty())
        assertFalse(ResolverSource(lines = listOf("1.1.1.1"), ipListId = 42).isEmpty())
        assertTrue(ResolverSource(ipListId = -1).isEmpty())
    }

    @Test
    fun listSelectionHasExplicitPresenceCheck() {
        assertFalse(ResolverSource().hasIpList())
        assertTrue(ResolverSource(ipListId = 0).hasIpList())
    }
}
