package tkm.vitamin.vpn.scan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import tkm.vitamin.vpn.outbound.json.JsonObject

class IpListModelsTest {
    @Test fun scanConfigRoundTripsAndCleansPorts() {
        val config = ScanConfig(ports = listOf(443, 8443))
        assertEquals(listOf(443, 8443), ScanConfig.cleanPorts(listOf(443, 0, 8443, 443, 65536)))
        val decoded = ScanConfig().apply { fromJson(config.toJson()) }
        assertEquals(config.ports, decoded.ports)
        assertEquals(config.portMode, decoded.portMode)
    }

    @Test fun targetHashChangesWhenTargetOrderOrPortModeChanges() {
        val first = ScanConfig(ports = listOf(443, 8443))
        val changedOrder = ScanConfig(ports = listOf(8443, 443))
        val changedMode = ScanConfig(ports = listOf(443, 8443), portMode = ScanConfig.PortMode.Ignore)
        assertNotEquals(first.targetSpecHash(2), changedOrder.targetSpecHash(2))
        assertNotEquals(first.targetSpecHash(2), changedMode.targetSpecHash(2))
        assertNotEquals(first.targetSpecHash(2, IpScan.Kind.Warp.code), first.targetSpecHash(2, IpScan.Kind.Resolver.code))
        val resolverA = first.copy().apply { resolverProfileId = 10 }
        val resolverB = first.copy().apply { resolverProfileId = 11 }
        assertNotEquals(
            resolverA.targetSpecHash(2, IpScan.Kind.Resolver.code),
            resolverB.targetSpecHash(2, IpScan.Kind.Resolver.code),
        )
        assertNotEquals(
            first.targetSpecHash(2, IpScan.Kind.Resolver.code, "profile-v1"),
            first.targetSpecHash(2, IpScan.Kind.Resolver.code, "profile-v2"),
        )
    }

    @Test fun persistedScanStateIsResumableAfterProcessRestart() {
        val scan = IpScan().apply {
            status = IpScan.Status.Paused
            mode = IpScan.Mode.RescanResult
            cursor = 5
            total = 12
            rescanCursor = 3
            rescanTotal = 7
        }
        assertEquals(IpScan.Status.Paused, IpScan.Status.of(scan.status.code))
        assertEquals(3L, scan.activeCursor)
        assertEquals(7L, scan.activeTotal)
        assertEquals(IpScan.Mode.RescanResult, IpScan.Mode.of(scan.mode.code))
    }

    @Test fun resolverDefaultsStopAfterUsefulResults() {
        val config = IpScan.defaultConfig(IpScan.Kind.Resolver)
        assertEquals(20, config.stopAfter)
        assertEquals(ScanConfig.PortMode.List, config.portMode)
        assertTrue(!config.shuffle)
        assertTrue(IpScan().apply { config.fromJson(JsonObject()) }.canResumeInitial().not())
    }
}
