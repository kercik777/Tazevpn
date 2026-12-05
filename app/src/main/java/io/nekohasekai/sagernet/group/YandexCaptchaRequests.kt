package tkm.vitamin.vpn.group

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import tkm.vitamin.vpn.bg.carrier.CarrierUiRequests
import tkm.vitamin.vpn.ktx.Logs
import tkm.vitamin.vpn.ktx.app
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The Yandex check an update runs into when it happens where no screen is - in the service's own process, while the
 * app is closed or on another screen. The page is put to the user: the same sheet the carrier's check uses when the
 * app is on the screen (the broadcast of [CarrierUiRequests]), and a notification in the shade when it is not. The
 * cookies the page leaves come back as the answer of [ask], and the caller asks Yandex again with them.
 *
 * Everything travels inside the app: a file of the app's own, two private broadcasts (`.CAPTCHA_REQUEST` and
 * `.CAPTCHA_RESULT`) and the notification. No address and no cookie leaves the app, and nothing is written to the log.
 */
object YandexCaptchaRequests {

    /** The name the sheet knows the subscription's check by (`MobileCaptchaController`). */
    const val CLIENT = "subscription"

    /** How long an update waits for the user; the sheet itself has five minutes to be closed. */
    private const val TIMEOUT_MS = 180_000L

    /**
     * A check the user closed, or one that waited too long, is not put to them again at once: the links of one update
     * would otherwise each ask for the same page, and the update would never end.
     */
    private const val QUIET_MS = 10 * 60 * 1000L

    @Volatile
    private var quietUntil = 0L

    /**
     * Asks the user to pass the check for [page] and waits for the cookies of the session it leaves, at most
     * [timeoutMs]. True when the cookies are kept and the caller may ask Yandex again.
     */
    fun ask(page: String, timeoutMs: Long = TIMEOUT_MS): Boolean {
        if (System.currentTimeMillis() < quietUntil) {
            Logs.i("[Subscription] the Yandex check was put aside less than ten minutes ago")
            return false
        }
        val id = UUID.randomUUID().toString()
        val done = CountDownLatch(1)
        var cookies: String? = null
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.getStringExtra("id") != id) return
                val result = intent.getStringExtra("result").orEmpty()
                // "error:cancelled" and "error:timeout" carry no cookies: the answer stays negative.
                if (result.isNotEmpty() && !result.startsWith("error:")) cookies = result
                done.countDown()
            }
        }
        val registered = runCatching {
            ContextCompat.registerReceiver(
                app, receiver, IntentFilter(app.packageName + ".CAPTCHA_RESULT"),
                app.packageName + ".SERVICE", null, ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            true
        }.onFailure { Logs.w("[Subscription] the Yandex check cannot be listened for", it) }.getOrDefault(false)
        if (!registered) return false
        try {
            Logs.i("[Subscription] the Yandex check is put to the user")
            if (!CarrierUiRequests.post(
                    id, page, client = CLIENT,
                    title = app.getString(tkm.vitamin.vpn.R.string.yandex_captcha_notice_title),
                    text = app.getString(tkm.vitamin.vpn.R.string.yandex_captcha_notice_text),
                )
            ) {
                Logs.w("[Subscription] another check is already waiting for the user")
                return false
            }
            if (!done.await(timeoutMs, TimeUnit.MILLISECONDS)) {
                Logs.w("[Subscription] the Yandex check was not passed in time")
                quietUntil = System.currentTimeMillis() + QUIET_MS
                return false
            }
            val answer = cookies
            if (answer.isNullOrEmpty()) {
                Logs.w("[Subscription] the Yandex check was closed without an answer")
                quietUntil = System.currentTimeMillis() + QUIET_MS
                return false
            }
            YandexTranslate.saveCookies(answer)
            Logs.i("[Subscription] the Yandex check is behind the app")
            return true
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
            Logs.w("[Subscription] the Yandex check was interrupted")
            return false
        } finally {
            runCatching { app.unregisterReceiver(receiver) }
            // The slot is freed and the notification goes with it, whether the user answered or not.
            runCatching { CarrierUiRequests.clear(id) }
        }
    }
}
