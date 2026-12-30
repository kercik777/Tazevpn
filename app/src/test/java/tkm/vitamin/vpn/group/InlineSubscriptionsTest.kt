package tkm.vitamin.vpn.group

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InlineSubscriptionsTest {
    @Test fun onlyTreatsOneProfileSetDeepLinkAsInlineSubscription() {
        assertTrue(InlineSubscriptions.isLink("rawline://add/eyJ0eXBlIjoiZGlyZWN0In0="))
        assertTrue(InlineSubscriptions.isLink("sagernet://add/eyJ0eXBlIjoiZGlyZWN0In0="))
        assertFalse(InlineSubscriptions.isLink("rawline://addsub/aHR0cHM6Ly9leGFtcGxlLmNvbQ=="))
        assertFalse(InlineSubscriptions.isLink("https://example.com/subscription"))
        assertFalse(InlineSubscriptions.isLink("rawline://add/one two"))
    }
}
