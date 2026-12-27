package tkm.vitamin.vpn.update

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdatesCheckIntervalTest {
    @Test fun automaticNetworkCheckIsThrottledForThreeHours() {
        val lastCheck = 1_000_000L
        assertFalse(AppUpdates.checkDue(lastCheck + 3 * 60 * 60 * 1000L - 1, lastCheck))
        assertTrue(AppUpdates.checkDue(lastCheck + 3 * 60 * 60 * 1000L, lastCheck))
    }

    @Test fun missingOrFutureTimestampAllowsCheck() {
        assertTrue(AppUpdates.checkDue(5_000L, 0L))
        assertTrue(AppUpdates.checkDue(5_000L, 6_000L))
    }
}
