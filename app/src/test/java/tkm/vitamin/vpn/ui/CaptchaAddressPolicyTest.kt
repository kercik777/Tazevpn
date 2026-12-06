package tkm.vitamin.vpn.ui

import org.junit.Assert.*
import org.junit.Test

class CaptchaAddressPolicyTest {
    @Test fun acceptsTheProvidersHttpsAddresses() {
        for(address in listOf("https://captcha.yandex.ru/","https://yandex.ru/captcha?session=fixture","https://passport.yandex.ru/auth",
            "https://id.yandex.ru/","https://ya.ru/","https://mail.ru/","https://disk.yandex.ru/","https://docs.yandex.ru/d/A")) assertTrue(address,CaptchaAddressPolicy.allowedOpenFlux(address))
    }
    @Test fun rejectsOtherOriginsAndLocalResources() {
        for(address in listOf("about:blank","file:///data/private","http://yandex.ru/captcha","https://yandex.ru.evil.test/","https://evilyandex.ru/",
            "https://yandex.ru@evil.test/","https://user@yandex.ru/","https://yandex.ru:8080/","https://127.0.0.1/","http://localhost:8765/",
            "javascript:alert(1)","https://yandex%2eru/","not a URL")) assertFalse(address,CaptchaAddressPolicy.allowedOpenFlux(address))
    }
    @Test fun aCheckpointIsStillTheCheckAndNotTheDocumentBehindIt() {
        for(address in listOf("https://captcha.yandex.ru/","https://yandex.ru/showcaptcha?key=a","https://passport.yandex.ru/auth","https://yandex.ru/captcha/x"))
            assertTrue(address,CaptchaAddressPolicy.openFluxCheckpoint(address))
        for(address in listOf("https://disk.yandex.ru/d/A","https://docs.yandex.ru/document/d/A","https://boards.yandex.ru/whiteboard/?hash=a"))
            assertFalse(address,CaptchaAddressPolicy.openFluxCheckpoint(address))
    }
}
