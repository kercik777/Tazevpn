package tkm.vitamin.vpn.outbound.config

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The guard itself runs on the device (it asks for the app's own uid); what a JVM test can hold down is the selection
 * it is given and whether that selection is a loaded listing at all.
 */
class VpnAppGuardTest {
    @Test fun sharedUidCannotBypassExcludedApp() {
        val packages = mapOf(10001 to listOf("browser"), 10002 to listOf("allowed", "excluded"))
        assertEquals(listOf(10001), VpnAppGuard.allowedUids(packages, setOf("excluded"), true))
        assertEquals(listOf(10001), VpnAppGuard.allowedUids(packages, setOf("browser"), false))
    }

    @Test fun aListingThatDidNotLoadIsNotEnforced() {
        // Nothing but this app, or nothing at all, would wall the tunnel off for the whole phone.
        assertFalse(VpnAppGuard.enforceable(emptyList(), 10001, false))
        assertFalse(VpnAppGuard.enforceable(listOf(10001), 10001, false))
        assertTrue(VpnAppGuard.enforceable(listOf(10001, 10002), 10001, false))
    }

    @Test fun aBypassListingNeedsMoreThanAHandful() {
        // "Everything except the chosen apps" leaves dozens of apps allowed on a real phone; three means it did not load.
        assertFalse(VpnAppGuard.enforceable(listOf(10001, 20001), 10001, true))
        assertFalse(VpnAppGuard.enforceable(listOf(10001, 20001, 20002), 10001, true))
        assertTrue(VpnAppGuard.enforceable(listOf(10001, 20001, 20002, 20003), 10001, true))
        // The allow-list direction has no such floor.
        assertTrue(VpnAppGuard.enforceable(listOf(10001, 20001), 10001, false))
    }
}
