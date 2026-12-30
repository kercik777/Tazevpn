package tkm.vitamin.vpn.route

import org.junit.Assert.*
import org.junit.Test

class RouteSourceTest {
    @Test fun providerRoutingLocksTheClientProfilesOnlyWhileItIsOn() {
        val on = RouteSource.kind("Happ", true, """{"Name":"RoscomVPN","DirectSites":[]}""", "Default", null)
        assertEquals(RouteSource.Kind.PROVIDER, on.kind)
        assertEquals("RoscomVPN", on.name)
        assertTrue(on.providerLocked)
        assertEquals("Incy", RouteSource.kind("Incy", true, "{}", "Default", null).name)
        val off = RouteSource.kind("Happ", true, "off", "Default", null)
        assertEquals(RouteSource.Kind.PROVIDER_OFF, off.kind)
        assertTrue(off.providerLocked)
        // Switched off by the user, or never sent: the client's profile.
        val temporarilyDisabled = RouteSource.kind("Happ", false, """{"Name":"RoscomVPN"}""", "Default", null)
        assertEquals(RouteSource.Kind.CLIENT, temporarilyDisabled.kind)
        assertEquals("Default", temporarilyDisabled.name)
        assertFalse(temporarilyDisabled.providerLocked)
        assertEquals("RoscomVPN", temporarilyDisabled.provider)
        assertNull(RouteSource.kind("Happ", false, "off", "Default", null).provider)
        val noProvider = RouteSource.kind("", true, "", "Default", null)
        assertEquals(RouteSource.Kind.CLIENT, noProvider.kind)
        assertEquals("Default", noProvider.name)
        assertNull(noProvider.provider)
    }
}
