package tkm.vitamin.vpn.group

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import tkm.vitamin.vpn.R
import tkm.vitamin.vpn.SagerNet
import tkm.vitamin.vpn.database.DataStore
import tkm.vitamin.vpn.ktx.app
import tkm.vitamin.vpn.ktx.Logs
import tkm.vitamin.vpn.ui.MessageStore
import tkm.vitamin.vpn.ui.MobileAlertDialogBuilder

/**
 * Answers Yandex's SmartCaptcha the way ProBela's `YandexCaptchaSolver` does: the challenge page is loaded into a
 * WebView of its own, its script does the work, and the cookie it leaves (`spravka` plus the session cookies) is kept
 * for the next request. The challenge is often invisible and passes without the user: the checkbox is clicked by
 * [SOLVER_JS]. When it does not, a dialog with the same page asks the user to confirm, at most once per half an hour.
 *
 * A WebView lives in the app's own process only: the service process calls it with its own `isBgProcess` set and gets
 * no answer rather than a second WebView.
 */
object YandexCaptchaSolver {

    /** How long the invisible pass waits for the challenge to pass on its own. */
    private const val SILENT_TIMEOUT_MS = 8_000L

    /** How long the dialog waits for the user. */
    private const val INTERACTIVE_TIMEOUT_MS = 60_000L

    /** A dialog the user closed is not opened again at once. */
    private const val ASK_INTERVAL_MS = 30 * 60 * 1000L
    private const val KEY_ASKED_AT = "yandexCaptchaAskedAt"

    /** How often the page is asked what it is, while the WebView loads. */
    private const val POLL_MS = 400L

    /** The domains Yandex keeps the session on (ProBela's `YandexCaptchaDetector.YANDEX_DOMAINS`). */
    private val DOMAINS = listOf(
        "https://translate.yandex.ru",
        "https://yandex.ru",
        "https://captcha.yandex.ru",
        "https://smartcaptcha.yandexcloud.net",
        "https://yandex.com",
    )

    /**
     * Clicks the challenge's checkbox and says what the page is: the document once it is there (`CONFIG_FOUND`), the
     * plain page when the challenge was passed (`CLEAN_PAGE`), and the challenge while it is not.
     */
    private const val SOLVER_JS = """
        (function() {
            try {
                var box = document.querySelector('.CheckboxCaptcha-Button, .SmartCaptcha-Button, .CheckboxCaptcha-Anchor, input[type="checkbox"], [data-testid="checkbox-captcha"]');
                if (box && !box.getAttribute('data-clicked')) {
                    box.setAttribute('data-clicked', 'true');
                    box.click();
                }
                var text = document.body ? (document.body.innerText || document.body.textContent || '') : '';
                if (text.indexOf('"subscriptions"') !== -1 || text.indexOf('"version"') !== -1) return 'CONFIG_FOUND';
                var challenge = !!box || location.href.indexOf('showcaptcha') !== -1 || location.href.indexOf('captcha.yandex') !== -1;
                if (!challenge && location.href.indexOf('translate.yandex') !== -1) return 'CLEAN_PAGE';
                return challenge ? 'CAPTCHA_PENDING' : 'READY';
            } catch (e) {
                return 'ERROR';
            }
        })();
    """

    private val mutex = Mutex()

    /**
     * Opens [url] (the challenge, or the page that sent it) and waits for the challenge to be passed. False when the
     * invisible pass did not manage it and [interactive] is off, or the user closed the dialog.
     */
    suspend fun solve(url: String, interactive: Boolean): Boolean {
        if (SagerNet.hasApplication && SagerNet.application.isBgProcess) return false
        return mutex.withLock {
            // A WebView lives on the main thread; the rest of the app's work does not.
            if (withContext(Dispatchers.Main) { silentPass(app, url) }) {
                Logs.i("[Subscription] the Yandex challenge passed without the user")
                return@withLock true
            }
            if (!interactive) {
                Logs.w("[Subscription] the Yandex challenge needs the user, and this request is not theirs")
                return@withLock false
            }
            if (System.currentTimeMillis() - askedAt() < ASK_INTERVAL_MS) {
                Logs.w("[Subscription] the Yandex challenge was put aside less than half an hour ago")
                return@withLock false
            }
            val solved = withContext(Dispatchers.Main) {
                val activity = MessageStore.getCurrentActivity()
                    ?.takeIf { !it.isFinishing && !it.isDestroyed }
                if (activity == null) {
                    Logs.w("[Subscription] the Yandex challenge needs a screen, and there is none")
                    false
                } else {
                    askUser(activity, url)
                }
            }
            if (!solved) DataStore.profileCacheStore.putLong(KEY_ASKED_AT, System.currentTimeMillis())
            solved
        }
    }

    private fun askedAt(): Long = DataStore.profileCacheStore.getLong(KEY_ASKED_AT, 0L)

    /** The challenge in a WebView nobody sees; its checkbox is clicked for the user. */
    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun silentPass(context: Context, url: String): Boolean {
        val passed = CompletableDeferred<Boolean>()
        var webView: WebView? = null
        var poll: Job? = null
        try {
            cookiesEnabled()
            val view = WebView(context.applicationContext).apply {
                settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    useWideViewPort = true
                    loadWithOverviewMode = true
                    userAgentString = YandexTranslate.USER_AGENT
                    cacheMode = WebSettings.LOAD_DEFAULT
                }
                webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView, currentUrl: String?) = inspect(view, passed)

                    override fun doUpdateVisitedHistory(view: WebView, currentUrl: String?, isReload: Boolean) =
                        inspect(view, passed)
                }
            }
            webView = view
            CookieManager.getInstance().setAcceptThirdPartyCookies(view, true)
            poll = CoroutineScope(Dispatchers.Main).launch {
                while (!passed.isCompleted) {
                    delay(POLL_MS)
                    inspect(view, passed)
                }
            }
            view.loadUrl(url)
            return withTimeoutOrNull(SILENT_TIMEOUT_MS) { passed.await() } ?: false
        } catch (e: Exception) {
            Logs.w("[Subscription] the Yandex challenge could not be loaded", e)
            return false
        } finally {
            poll?.cancel()
            runCatching {
                webView?.stopLoading()
                webView?.destroy()
            }
        }
    }

    /** The same page in a dialog, for the challenges only a person can pass. */
    @SuppressLint("SetJavaScriptEnabled")
    private suspend fun askUser(activity: Activity, url: String): Boolean {
        val passed = CompletableDeferred<Boolean>()
        var dialog: androidx.appcompat.app.AlertDialog? = null
        var webView: WebView? = null
        var poll: Job? = null
        try {
            cookiesEnabled()
            val density = activity.resources.displayMetrics.density
            val view = WebView(activity).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    (420 * density).toInt(),
                )
                settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    useWideViewPort = true
                    loadWithOverviewMode = true
                    userAgentString = YandexTranslate.USER_AGENT
                    cacheMode = WebSettings.LOAD_DEFAULT
                }
                webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView, currentUrl: String?) = inspect(view, passed) {
                        dialog?.dismiss()
                    }

                    override fun doUpdateVisitedHistory(view: WebView, currentUrl: String?, isReload: Boolean) =
                        inspect(view, passed) { dialog?.dismiss() }
                }
            }
            webView = view
            CookieManager.getInstance().setAcceptThirdPartyCookies(view, true)
            poll = CoroutineScope(Dispatchers.Main).launch {
                while (!passed.isCompleted) {
                    delay(POLL_MS)
                    inspect(view, passed) { dialog?.dismiss() }
                }
            }
            val container = FrameLayout(activity).apply {
                val padding = (12 * density).toInt()
                setPadding(padding, padding, padding, padding)
                addView(view)
            }
            // Each call on the builder itself: its own create() is what gives the dialog the app's surface.
            val builder = MobileAlertDialogBuilder(activity)
            builder.setTitle(R.string.yandex_captcha_title)
            builder.setMessage(R.string.yandex_captcha_message)
            builder.setView(container)
            builder.setNegativeButton(android.R.string.cancel) { _, _ -> passed.complete(false) }
            builder.setOnCancelListener { passed.complete(false) }
            val shown = builder.create()
            dialog = shown
            shown.show()
            view.loadUrl(url)
            return withTimeoutOrNull(INTERACTIVE_TIMEOUT_MS) { passed.await() } ?: false
        } catch (e: Exception) {
            Logs.w("[Subscription] the Yandex challenge dialog failed", e)
            return false
        } finally {
            poll?.cancel()
            runCatching {
                dialog?.dismiss()
                webView?.stopLoading()
                webView?.destroy()
            }
        }
    }

    /** The cookies of the session as one header, the way Yandex keeps them across its domains. */
    private fun sessionCookies(): String {
        val manager = CookieManager.getInstance()
        val parts = ArrayList<String>(DOMAINS.size)
        for (domain in DOMAINS) manager.getCookie(domain)?.takeIf { it.isNotEmpty() }?.let(parts::add)
        return parts.joinToString("; ")
    }

    /** Whether the challenge was passed: a `spravka` cookie, or the plain page with the session's own cookie. */
    private fun challengePassed(url: String?, cookies: String): Boolean {
        if (cookies.contains("spravka=")) return true
        val lower = url?.lowercase().orEmpty()
        if (lower.contains("showcaptcha") || lower.contains("captcha.yandex")) return false
        return lower.contains("translate.yandex") && cookies.contains("yandexuid=")
    }

    /** Reads the page, and keeps its cookies the moment the challenge is behind it. */
    private fun inspect(view: WebView?, passed: CompletableDeferred<Boolean>, onSolved: () -> Unit = {}) {
        if (view == null || passed.isCompleted) return
        val cookies = sessionCookies()
        if (challengePassed(view.url, cookies)) {
            YandexTranslate.saveCookies(cookies)
            onSolved()
            passed.complete(true)
            return
        }
        view.evaluateJavascript(SOLVER_JS) { result ->
            val answer = result?.trim('"').orEmpty()
            if (answer == "CONFIG_FOUND" || answer == "CLEAN_PAGE") {
                YandexTranslate.saveCookies(sessionCookies())
                onSolved()
                passed.complete(true)
            }
        }
    }

    /** The kept cookies go into the WebView before the page loads, so a session that already passed is reused. */
    private fun cookiesEnabled() {
        val manager = CookieManager.getInstance()
        manager.setAcceptCookie(true)
        val stored = YandexTranslate.cookies()
        if (stored.isBlank()) return
        for (part in stored.split(';')) {
            val cookie = part.trim()
            if (cookie.isEmpty()) continue
            for (domain in DOMAINS) manager.setCookie(domain, cookie)
        }
        runCatching { manager.flush() }
    }
}
