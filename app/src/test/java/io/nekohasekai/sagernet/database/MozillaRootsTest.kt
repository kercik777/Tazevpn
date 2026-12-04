package tkm.vitamin.vpn.database

import org.junit.Assert.assertTrue
import org.junit.Test

class MozillaRootsTest {
    // Every DNS over HTTPS lookup failed on the old system roots of Android 8.0; 7 to 13 never get new roots without firmware.
    @Test fun oldAndroidUsesTheCoresOwnRoots() {
        for (sdk in 24..33) assertTrue("API $sdk", sdk < SettingsMapper.MOZILLA_ROOTS_BELOW_SDK)
    }
}
