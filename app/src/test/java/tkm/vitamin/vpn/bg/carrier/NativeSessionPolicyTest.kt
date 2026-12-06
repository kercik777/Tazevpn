package tkm.vitamin.vpn.bg.carrier

import org.junit.Assert.*
import org.junit.Test

class NativeSessionPolicyTest {
    @Test fun slowTunnelsHaveTheirOwnStartupBudget() {
        for(kind in listOf(CarrierKind.DNSTT,CarrierKind.VAYDNS,CarrierKind.SLIPSTREAM,CarrierKind.MASTERDNS,
            CarrierKind.COTTENDNS,CarrierKind.SOAR,CarrierKind.S3BYPASS,CarrierKind.AIVPN,CarrierKind.SSTP)) {
            assertEquals(120_000L,NativeSessionPolicy.startupTimeoutMs(kind,60_000))
            assertEquals(400_000L,NativeSessionPolicy.startupTimeoutMs(kind,400_000))
        }
        assertEquals(60_000L,NativeSessionPolicy.startupTimeoutMs(CarrierKind.OPENFLUX,60_000))
    }
    @Test fun openFluxExitServesOneClientSoSharedCarriersAreOneSession() {
        val active="""{"negotiate":true,"transports":[{"type":"vyandex","url":"https://docs.yandex.ru/d/A"},{"type":"direct","dial":"203.0.113.7:9443"}]}"""
        val sameNode="""{"negotiate":true,"transports":[{"type":"direct","dial":"203.0.113.7:9443"}]}"""
        val otherNode="""{"negotiate":true,"transports":[{"type":"vyandex","url":"https://docs.yandex.ru/d/B"}]}"""
        assertTrue(NativeSessionPolicy.sharesRemoteSession(CarrierKind.OPENFLUX,active,CarrierKind.OPENFLUX,sameNode))
        assertFalse(NativeSessionPolicy.sharesRemoteSession(CarrierKind.OPENFLUX,active,CarrierKind.OPENFLUX,otherNode))
        // olcRTC rooms carry a session per client.
        assertFalse(NativeSessionPolicy.sharesRemoteSession(CarrierKind.OLCRTC,"""{"room":"r"}""",CarrierKind.OLCRTC,"""{"room":"r"}"""))
    }
    @Test fun oneBoardCarriesOneOpenFluxKeyClient() {
        val active="""{"transport":"boards","doc_url":"https://boards.yandex.ru/whiteboard/?hash=a","doc_urls":["https://boards.yandex.ru/whiteboard/?hash=b"]}"""
        val same="""{"transport":"boards","doc_urls":["https://boards.yandex.ru/whiteboard/?hash=a"]}"""
        val other="""{"transport":"boards","doc_url":"https://boards.yandex.ru/whiteboard/?hash=c"}"""
        assertTrue(NativeSessionPolicy.sharesRemoteSession(CarrierKind.OPENFLUXKEY,active,CarrierKind.OPENFLUXKEY,same))
        assertFalse(NativeSessionPolicy.sharesRemoteSession(CarrierKind.OPENFLUXKEY,active,CarrierKind.OPENFLUXKEY,other))
    }
    @Test fun oneSstpAccountIsOneSession() {
        val active="""{"server":"sstp.example","server_port":443,"username":"user"}"""
        assertTrue(NativeSessionPolicy.sharesRemoteSession(CarrierKind.SSTP,active,CarrierKind.SSTP,
            """{"server":"sstp.example","server_port":443,"username":"user","password":"changed"}"""))
        assertFalse(NativeSessionPolicy.sharesRemoteSession(CarrierKind.SSTP,active,CarrierKind.SSTP,active.replace("user","other")))
        assertFalse(NativeSessionPolicy.sharesRemoteSession(CarrierKind.SSTP,active,CarrierKind.SSTP,active.replace("sstp.example","other.example")))
        assertFalse(NativeSessionPolicy.sharesRemoteSession(CarrierKind.SSTP,"{}",CarrierKind.SSTP,"{}"))
        // Different kinds never share a session.
        assertFalse(NativeSessionPolicy.sharesRemoteSession(CarrierKind.SSTP,active,CarrierKind.OPENFLUX,active))
    }
    @Test fun serverRejectionsAreReportedWithoutEchoingSecretsOrGuessingOneCause() {
        val auth=NativeSessionPolicy.startupFailure("SSTP_AUTH_FAILED user=fixture-secret")!!
        assertFalse(auth.contains("fixture-secret"))
        assertTrue(auth.contains("пароль"))
        assertNotNull(NativeSessionPolicy.startupFailure("SSTP_TLS_FAILED"))
        assertNotNull(NativeSessionPolicy.startupFailure("FATAL_SSTP: link down"))
        assertNotNull(NativeSessionPolicy.startupFailure("SSTP connection failed: refused"))
        assertNotNull(NativeSessionPolicy.startupFailure("SSTP configuration error: bad port"))
        assertNotNull(NativeSessionPolicy.startupFailure("SSTP virtualNet error: no route"))
        assertNull(NativeSessionPolicy.startupFailure("error_code=9 Flood control"))
        assertNull(NativeSessionPolicy.startupFailure("[READY] worker is up"))
        assertEquals("Ошибка Soar: soar: no usable resolvers", NativeSessionPolicy.startupFailure("Soar: soar: no usable resolvers"))
    }
}
