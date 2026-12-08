package tkm.vitamin.vpn.group

import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import tkm.vitamin.vpn.database.DataStore
import tkm.vitamin.vpn.ktx.Logs
import tkm.vitamin.vpn.ktx.appHttpClient
import tkm.vitamin.vpn.ktx.serviceConnected
import java.net.URLEncoder

/**
 * Yandex Translate's compact view as a second road to a page: `translate.yandex.ru` fetches the address itself and
 * prints what it got, so a page this network cannot reach still comes through.
 *
 * The mechanics are the ones of ProBela's `YandexTranslateUpdater` (v2whitelist): a browser user agent and headers, the
 * cookies of the session kept between requests (a passed SmartCaptcha leaves `spravka`), a pause between requests, the
 * delay a 429 asks for, the challenge read from the redirect and from the body, and the content taken out of the
 * `<pre>` block that holds the page as it was, HTML escapes undone.
 *
 * The class knows nothing about what the page holds: [extract] returns its text, and the caller decides whether the
 * document is the one it wants.
 */
object YandexTranslate {

    /** The page Yandex renders; [lang] only names the pair the page is asked for. */
    private const val TRANSLATE_URL = "https://translate.yandex.ru/translate?lang="

    /**
     * A browser of its own: a plain client is answered with a challenge. The phone and the Chrome build are the ones
     * ProBela sends.
     */
    const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14; Pixel 7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0.0.0 Mobile Safari/537.36"

    /** Yandex counts the requests of an address; two of ours are at least this far apart. */
    private const val MIN_GAP_MS = 400L

    /** A 429 is waited out for the time it names, within these bounds. */
    private const val MIN_COOLDOWN_MS = 3_000L
    private const val MAX_COOLDOWN_MS = 15_000L

    /** The cookies of the session, by name; `spravka` is the one a passed SmartCaptcha leaves. */
    private const val KEY_COOKIES = "yandexTranslateCookies"

    private val PRE_TAG = Regex("<pre[^>]*>(.*?)</pre>", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))
    private val BREAK_TAG = Regex("<br\\s*/?>", RegexOption.IGNORE_CASE)
    private val PARAGRAPH_END = Regex("</p>", RegexOption.IGNORE_CASE)
    private val PARAGRAPH_START = Regex("<p[^>]*>", RegexOption.IGNORE_CASE)
    private val ANY_TAG = Regex("<[^>]+>")
    private val NUMERIC_ENTITY = Regex("&#(x?)([0-9a-fA-F]+);")
    private val WHITESPACE = Regex("\\s+")

    /**
     * What one request answered: the page's text, or why there is none.
     *
     * [captcha] says the page has to be opened by a browser - a challenge, or a refusal that a browser's own session
     * clears; [challenge] says the marks of the challenge itself were seen, which is what tells a stale session
     * (worth dropping) from a challenge (worth solving).
     */
    class Answer(
        @JvmField val body: String?,
        @JvmField val status: Int,
        @JvmField val captcha: Boolean,
        @JvmField val captchaUrl: String? = null,
        @JvmField val rateLimited: Boolean = false,
        @JvmField val retryAfterMs: Long = 0L,
        @JvmField val challenge: Boolean = captcha,
    )

    private val rateLock = Any()
    private var lastRequestAt = 0L
    private var coolDownUntil = 0L

    /** The translator's page is opened once per run of the app; a page that answered nothing is not asked again. */
    @Volatile
    private var warmedUp = false

    /** The answer of [available], asked once per run of the app. */
    @Volatile
    private var reachable: Boolean? = null

    /** The host the whole fallback goes through: if this one does not resolve, none of it is reachable. */
    private const val HOST = "translate.yandex.ru"

    /**
     * Opens the translator's page now, on the calling thread, so the requests that follow share one session instead of
     * racing each other through the warm-up (only one of them would get the cookies).
     */
    fun prepare(timeoutSeconds: Long = 8L) = warmUp(timeoutSeconds)

    /**
     * Whether this phone can reach Yandex at all. When the resolver is dead - another VPN holding the DNS is what the
     * user's own log shows - the translator's page is out of reach as much as the subscription is, and the fallback
     * only spends its timeouts before saying so. A plain name lookup answers that in milliseconds.
     */
    fun available(): Boolean {
        reachable?.let { return it }
        val ok = runCatching { java.net.InetAddress.getByName(HOST) }.isSuccess
        reachable = ok
        return ok
    }

    /** The translator's own page: it is what gives a session its cookies. */
    private const val HOME_URL = "https://translate.yandex.ru/"

    /** The address of the compact view of [target], with [target] encoded as the page wants it. */
    fun translateUrl(target: String, lang: String = "en-ru"): String =
        TRANSLATE_URL + lang + "&view=compact&url=" + URLEncoder.encode(target, "UTF-8")

    /**
     * One request through the compact view, cookies and the pause included. Blocking: call it away from the main
     * thread.
     *
     * A 403 that is not a challenge is a refusal of the session as much as of the address: a stale `spravka` answers
     * 403 on its own, so the session is dropped once and the page is asked for again, the way a first visit would.
     */
    fun get(target: String, lang: String = "en-ru", timeoutSeconds: Long = 8L): Answer {
        val answer = request(target, lang, timeoutSeconds)
        if (answer.status == 403 && !answer.challenge && stored().isNotEmpty()) {
            clearCookies()
            Logs.w("[Subscription] Yandex refused the page, the session is dropped and the page is asked for again")
            return request(target, lang, timeoutSeconds)
        }
        return answer
    }

    /** The request itself, with the session as it is kept now. */
    private fun request(target: String, lang: String, timeoutSeconds: Long): Answer {
        val url = translateUrl(target, lang)
        pause()
        // The page of the translator first, when the app has no session at all: the cookies it sets are what a
        // browser would carry into the request below, and Yandex refuses a request that has none.
        warmUp(timeoutSeconds)
        pause()
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", USER_AGENT)
            .header(
                "Accept",
                "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,image/apng,*/*;q=0.8," +
                    "application/signed-exchange;v=b3;q=0.7",
            )
            .header("Accept-Language", "ru-RU,ru;q=0.9,en-US;q=0.8,en;q=0.7")
            .header("Sec-Ch-Ua", "\"Not/A)Brand\";v=\"8\", \"Chromium\";v=\"126\", \"Google Chrome\";v=\"126\"")
            .header("Sec-Ch-Ua-Mobile", "?1")
            .header("Sec-Ch-Ua-Platform", "\"Android\"")
            .header("Sec-Fetch-Dest", "document")
            .header("Sec-Fetch-Mode", "navigate")
            .header("Sec-Fetch-Site", "none")
            .header("Sec-Fetch-User", "?1")
            .header("Upgrade-Insecure-Requests", "1")
            .apply {
                // The session of the earlier requests, as the browser would send it.
                val session = stored()
                if (session.isNotEmpty()) header("Cookie", session)
            }
            .build()
        val client = yandexClient(timeoutSeconds)
        return try {
            client.newCall(request).execute().use { response ->
                // The cookies of the answer join the session: "name=value" is all of a Set-Cookie that is kept.
                val setCookies = response.headers.values("Set-Cookie")
                if (setCookies.isNotEmpty()) {
                    saveCookies(setCookies.joinToString("; ") { it.substringBefore(';') })
                }
                val finalUrl = response.request.url.toString()
                val code = response.code
                val type = response.header("Content-Type").orEmpty().ifEmpty { "no type" }
                val body = runCatching { response.body?.string() }.getOrNull()
                val captcha = isCaptcha(body, finalUrl)
                when {
                    // ProBela reads the address the challenge redirected to, not the one it asked for.
                    isCaptchaUrl(finalUrl) -> {
                        Logs.w("[Subscription] Yandex redirected to a captcha: $finalUrl")
                        Answer(null, code, captcha = true, captchaUrl = finalUrl, challenge = true)
                    }
                    code == 429 -> {
                        val seconds = response.header("Retry-After")?.trim()?.toLongOrNull() ?: 5L
                        val retryMs = (seconds * 1000L).coerceIn(MIN_COOLDOWN_MS, MAX_COOLDOWN_MS)
                        coolDown(retryMs)
                        Logs.w("[Subscription] Yandex is rate-limiting, waiting ${retryMs / 1000}s")
                        Answer(null, code, captcha = false, rateLimited = true, retryAfterMs = retryMs)
                    }
                    code == 403 && refused(body) -> {
                        // The translator itself could not open the address: its own page says so, and no check of
                        // any kind stands behind this answer. Opening it in a browser would only show the same page.
                        Logs.w("[Subscription] Yandex cannot open the address itself: ${head(body)}")
                        Answer(body, code, captcha = false)
                    }
                    code == 403 -> {
                        // A 403 is the page refusing the request, and its body is either the challenge itself or a
                        // refusal a browser's session clears (ProBela opens the page whenever the body says nothing
                        // it can read). Either way the page is opened in a browser, so the answer counts as a
                        // challenge; [challenge] keeps the marks apart for the log and for a stale session.
                        Logs.w("[Subscription] Yandex answered HTTP 403 (challenge=$captcha, $type): ${head(body)}")
                        Answer(body, code, captcha = true, captchaUrl = finalUrl, challenge = captcha)
                    }
                    code in 200..299 -> {
                        if (captcha) Logs.w("[Subscription] Yandex answered with a challenge ($type): ${head(body)}")
                        Answer(body, code, captcha, if (captcha) finalUrl else null, challenge = captcha)
                    }
                    else -> {
                        Logs.w("[Subscription] Yandex answered HTTP $code ($type): ${head(body)}")
                        Answer(null, code, captcha = false, challenge = captcha)
                    }
                }
            }
        } catch (e: Exception) {
            Logs.w("[Subscription] Yandex cannot be reached", e)
            Answer(null, -1, captcha = false)
        }
    }

    /**
     * The client of these requests: the app's own (proxy, TLS settings) with HTTP/1.1 only, the way the browser of
     * ProBela speaks to Yandex. A request of a different protocol is answered differently by the same page.
     */
    private fun yandexClient(timeoutSeconds: Long): OkHttpClient =
        appHttpClient(viaProxy = serviceConnected(), timeoutSeconds = timeoutSeconds).newBuilder()
            .protocols(listOf(Protocol.HTTP_1_1))
            .build()

    /** One opening of the translator's page at a time: the links of a subscription are asked side by side. */
    private val warmLock = Any()

    /** The page that sets the translator's session cookies; asked for once, when the app has none. */
    private fun warmUp(timeoutSeconds: Long) {
        if (warmedUp || stored().isNotEmpty()) return
        // A request that starts without the cookies of the session is refused and drops them for the others too, so the
        // callers wait for the one that opens it instead of racing it.
        synchronized(warmLock) {
            if (warmedUp || stored().isNotEmpty()) return
            warmedUp = true
            runCatching {
                val request = Request.Builder()
                    .url(HOME_URL)
                    .header("User-Agent", USER_AGENT)
                    .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                    .header("Accept-Language", "ru-RU,ru;q=0.9,en-US;q=0.8,en;q=0.7")
                    .header("Upgrade-Insecure-Requests", "1")
                    .build()
                yandexClient(timeoutSeconds).newCall(request).execute().use { response ->
                    val setCookies = response.headers.values("Set-Cookie")
                    if (setCookies.isNotEmpty()) saveCookies(setCookies.joinToString("; ") { it.substringBefore(';') })
                    Logs.i("[Subscription] Yandex opened its page: HTTP ${response.code}, ${setCookies.size} cookies")
                }
            }.onFailure { Logs.w("[Subscription] Yandex did not open its page", it) }
        }
    }

    /**
     * The text of the page Yandex printed: the `<pre>` block that holds it, with the HTML escapes undone, or the
     * text of a page that did not come as HTML at all. Null when there is nothing to read.
     */
    fun extract(html: String): String? {
        val blocks = PRE_TAG.findAll(html).map { unescape(it.groupValues[1]).trim() }
            .filter { it.isNotEmpty() }.toList()
        // The block with the document itself, not a wrapper Yandex put around it.
        blocks.firstOrNull { looksLikeDocument(it) }?.let { return it }
        if (!html.contains("<html", true) && !html.contains("<body", true)) {
            return unescape(html).trim().takeIf { it.isNotEmpty() }
        }
        val text = html
            .replace(BREAK_TAG, "\n")
            .replace(PARAGRAPH_END, "\n")
            .replace(PARAGRAPH_START, "")
            .replace(ANY_TAG, "")
        return unescape(text).trim().takeIf { it.isNotEmpty() }
    }

    /** Whether the page is a SmartCaptcha challenge rather than the page that was asked for. */
    fun isCaptcha(body: String?, url: String? = null): Boolean {
        if (isCaptchaUrl(url)) return true
        val text = body?.lowercase() ?: return false
        // Only the marks of the challenge pages themselves: the page that was asked for is wrapped in Yandex's own
        // scripts, and a word about a captcha in them must not turn a good answer into a challenge.
        return text.contains("smartcaptcha") || text.contains("checkboxcaptcha") || text.contains("showcaptcha") ||
            text.contains("advancedcaptcha") || text.contains("captcha.yandex") || text.contains("/captcha") ||
            (text.contains("<title>") && text.contains("captcha"))
    }

    /**
     * Whether the page is the translator's own refusal: it fetched the address and gave up - the address is blocked
     * for Yandex too, or it is not a page Yandex translates at all (a JSON document is not). No challenge is behind
     * such an answer, so no browser is opened for it.
     */
    fun refused(body: String?): Boolean {
        if (body == null) return false
        val text = body.lowercase()
        return REFUSED.any { text.contains(it) }
    }

    /** The words of the translator's refusal page, in the languages it is shown in. */
    private val REFUSED = listOf(
        "не удалось перевести",
        "не удалось загрузить",
        "could not translate",
        "unable to translate",
        "couldn't translate",
        "failed to translate",
    )

    /** The first words of an answer, for the log: what Yandex said instead of the page. */
    private fun head(body: String?, limit: Int = 160): String {
        val text = body?.replace(WHITESPACE, " ")?.trim().orEmpty()
        if (text.isEmpty()) return "no body"
        return if (text.length <= limit) "\"$text\"" else "\"${text.take(limit)}…\""
    }

    private fun isCaptchaUrl(url: String?): Boolean {
        val lower = url?.lowercase() ?: return false
        return lower.contains("showcaptcha") || lower.contains("captcha.yandex") || lower.contains("smartcaptcha")
    }

    /** The document itself, not a sentence about it. */
    private fun looksLikeDocument(text: String) = text.startsWith("{") || text.startsWith("[")

    /** Undoes the escapes of the HTML the block was written into, `&amp;` last so that `&amp;lt;` stays `&lt;`. */
    fun unescape(text: String): String {
        if (!text.contains('&')) return text
        var result = text
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&quot;", "\"")
            .replace("&apos;", "'")
            .replace("&#39;", "'")
            .replace("&nbsp;", " ")
            .replace("&#x2F;", "/")
            .replace("&#47;", "/")
            .replace("&amp;", "&")
        if (result.contains("&#")) result = NUMERIC_ENTITY.replace(result) { match ->
            val radix = if (match.groupValues[1].isEmpty()) 10 else 16
            val code = match.groupValues[2].toIntOrNull(radix)
            if (code == null || code <= 0 || code > Character.MAX_CODE_POINT) match.value
            else String(Character.toChars(code))
        }
        return result
    }

    // ------------------------------------------------------------------------------------------------ cookies

    private fun stored(): String = DataStore.profileCacheStore.getString(KEY_COOKIES).orEmpty()

    /** The cookies kept from the last sessions, as a `Cookie` header. */
    fun cookies(): String = stored()

    /** Adds [header] ("name=value; name=value") to the kept cookies; a name keeps its newest value. */
    fun saveCookies(header: String) {
        if (header.isBlank()) return
        val merged = linkedMapOf<String, String>()
        parseCookies(merged, stored())
        parseCookies(merged, header)
        if (merged.isEmpty()) return
        DataStore.profileCacheStore.putString(KEY_COOKIES, joinCookies(merged))
        Logs.i("[Subscription] Yandex cookies: ${merged.size} names, spravka=${merged.containsKey("spravka")}")
    }

    /** Forgets the session: the next challenge starts from no cookies at all. */
    fun clearCookies() {
        runCatching { DataStore.profileCacheStore.remove(KEY_COOKIES) }
    }

    private fun parseCookies(into: MutableMap<String, String>, header: String) {
        for (part in header.split(';')) {
            val trimmed = part.trim()
            if (trimmed.isEmpty()) continue
            val equals = trimmed.indexOf('=')
            if (equals <= 0) continue
            into[trimmed.substring(0, equals).trim()] = trimmed.substring(equals + 1).trim()
        }
    }

    private fun joinCookies(cookies: Map<String, String>): String =
        cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }

    // ------------------------------------------------------------------------------------------------ rate limit

    /** Waits out the pause of the previous answer and the gap between two requests. */
    private fun pause() {
        val waitMs = synchronized(rateLock) {
            val now = System.currentTimeMillis()
            val target = maxOf(coolDownUntil, lastRequestAt + MIN_GAP_MS)
            lastRequestAt = maxOf(now, target)
            (target - now).coerceAtLeast(0L)
        }
        if (waitMs > 0L) runCatching { Thread.sleep(waitMs.coerceAtMost(MAX_COOLDOWN_MS)) }
    }

    private fun coolDown(ms: Long) {
        synchronized(rateLock) { coolDownUntil = maxOf(coolDownUntil, System.currentTimeMillis() + ms) }
    }
}
