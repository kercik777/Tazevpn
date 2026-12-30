package tkm.vitamin.vpn.outbound.types

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tkm.vitamin.vpn.outbound.OutboundFactory

class TailscaleTest {
    @Test fun factoryAndLinkRoundTripKeepSupportedOptions() {
        assertTrue(OutboundFactory.newByType("tailscale") is Tailscale)
        assertEquals("tailscale", OutboundFactory.typeForScheme("ts://tailscale?hostname=phone"))
        val imported = OutboundFactory.parseLink("ts://tailscale?auth_key=example&hostname=phone&accept_routes=true") as Tailscale
        assertEquals("phone", imported.hostname)
        assertTrue(imported.accept_routes)
        val exported = OutboundFactory.fromJson(imported.exportToJson()) as Tailscale
        assertEquals(imported.hostname, exported.hostname)
        assertEquals(imported.auth_key, exported.auth_key)
        assertTrue(exported.accept_routes)
    }

    @Test fun rejectsDefaultSubnetRouteAndInvalidControlUrl() {
        assertTrue(TailscaleChecks.route("0.0.0.0/0").isNotEmpty())
        assertTrue(TailscaleChecks.route("10.0.0.0/8").isEmpty())
        assertTrue(TailscaleChecks.controlUrl("file:///tmp/control").isNotEmpty())
    }
}
