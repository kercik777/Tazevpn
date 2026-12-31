package tkm.vitamin.vpn.outbound.types

import org.junit.Assert.*
import org.junit.Test

class OlcRtcLinkTest {
    @Test fun ghostlaneCallLinksKeepTheProviderAndRoom() {
        val providers = mapOf("mtslink" to "https://my.mts-link.ru/j/test", "dion" to "https://dion.example/j/test")
        for ((provider, room) in providers) {
            val link = "olcrtc://$provider?vp8channel@$room#" + "a".repeat(64)
            val profile = OlcRtc()
            assertTrue(profile.parseFromLink(link + "\$Test #1"))
            assertEquals("Test #1", profile.name)
            assertEquals(link + "\$Test%20%231", profile.exportToLink())
            assertFalse(OlcRtc().parseFromLink(link.replace("vp8channel", "datachannel")))
        }
    }

    @Test fun installScriptLinkWithFlagNameReads() {
        val profile = OlcRtc()
        assertTrue(profile.parseFromLink("olcrtc://jitsi?datachannel@https://meet.egovm.ru/olcrtc-antinet-room#d823fa01cb3e0609b67322f7cf984c4ee2e4ce2e294936fc24ef38c9e59f4799\$🇩🇪кфвл"))
        assertEquals("🇩🇪кфвл", profile.name)
        assertEquals("meet.egovm.ru", profile.server)
    }

    @Test fun olderLinksDropTheVideoOptionsTheClientNoLongerTakes() {
        val profile = OlcRtc()
        assertTrue(profile.parseFromLink("olcrtc://jitsi?videochannel<video-w=1080&video-h=1080&video-fps=30&video-bitrate=900&video-hw=none&video-codec=qrcode>@https://meet.example.org/room#" + "a".repeat(64)))
        assertFalse(profile.exportToJson().obj("options").contains("video-bitrate"))
    }

    @Test fun legacyEscapedRoomExportsUsingTheOriginalLinkFormat() {
        val profile = OlcRtc()
        val prefix = "olcrtc://jitsi?datachannel@"
        val tail = "#" + "a".repeat(64)
        assertTrue(profile.parseFromLink(prefix + "https%3A%2F%2Fmeet.example.org%2Froom" + tail))
        assertEquals(prefix + "https://meet.example.org/room" + tail, profile.exportToLink())
    }

    @Test fun shortTransportNamesAndFpsBatchAliasesNormalize() {
        val key = "a".repeat(64)
        val profile = OlcRtc()
        assertTrue(profile.parseFromLink("olcrtc://jitsi?vp8<fps=25&batch=8>@meet.example.org/room#$key"))
        val json = profile.exportToJson()
        assertEquals("vp8channel", json.string("transport"))
        assertEquals("25", json.obj("options").string("vp8-fps"))
        assertEquals("8", json.obj("options").string("vp8-batch"))
        // A value that is not a number is left out, the bridge then keeps its own default.
        val loose = OlcRtc()
        assertTrue(loose.parseFromLink("olcrtc://jitsi?vp8<fps=lots>@meet.example.org/room#$key"))
        assertFalse(loose.exportToJson().obj("options").contains("vp8-fps"))
        assertEquals("datachannel", OlcRtc().apply { parseFromLink("olcrtc://jitsi?dc@meet.example.org/room#$key") }
            .exportToJson().string("transport"))
    }

    @Test fun roomUrlWithItsOwnFragmentKeepsTheKey() {
        val key = "b".repeat(64)
        val profile = OlcRtc()
        assertTrue(profile.parseFromLink("olcrtc://jitsi?datachannel@https://meet.example.org/room#section#$key"))
        val json = profile.exportToJson()
        assertEquals("https://meet.example.org/room#section", json.string("room"))
        assertEquals(key, json.string("key"))
    }

    @Test fun bitrix24TakesOnlyItsConferenceRooms() {
        val key = "c".repeat(64)
        assertTrue(OlcRtc().parseFromLink("olcrtc://bitrix24?dc@mycompany.bitrix24.ru/video/abc12345#$key"))
        assertFalse(OlcRtc().parseFromLink("olcrtc://bitrix24?dc@example.org/room#$key"))
        assertFalse(OlcRtc().parseFromLink("olcrtc://bitrix24?vp8channel@mycompany.bitrix24.ru/video/abc12345#$key"))
    }

    @Test fun tcpOnlyBridgesAreTheDataChannelOfSomeProvidersPlusVp8() {
        assertFalse(OlcRtc.tcpOnly("jitsi", "vp8channel"))
        assertTrue(OlcRtc.tcpOnly("jitsi", "datachannel"))
        assertFalse(OlcRtc.tcpOnly("salutejazz", "datachannel"))
        assertFalse(OlcRtc.tcpOnly("bitrix24", "datachannel"))
    }

    @Test fun vkAndMaxProvidersAreLeftOutOnPurpose() {
        val key = "d".repeat(64)
        // The VK/MAX family stays out of the app, so their olcRTC rooms are refused at import.
        assertFalse(OlcRtc().parseFromLink("olcrtc://vkcalls?vp8channel@https://vk.com/call/abc#$key"))
        assertFalse(OlcRtc().parseFromLink("olcrtc://vkteams?vp8channel@https://vk.com/teams/abc#$key"))
        assertFalse(OlcRtc().parseFromLink("olcrtc://max?dc@https://max.ru/room/abc#$key"))
    }
}
