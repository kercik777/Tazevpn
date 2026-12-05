package tkm.vitamin.vpn.group

import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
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

    private val PRE_TAG = Regex("<pre[^>]*>(.*?)</pre>", setOf(RegexOption.DOTALL, RegexOption.IGNORE_CASE))
    private val BREAK_TAG = Regex("<br\\s*/?>", RegexOption.IGNORE_CASE)
    private val PARAGRAPH_END = Regex("</p>", RegexOption.IGNORE_CASE)
    private val PARAGRAPH_START = Regex("<p[^>]*>", RegexOption.IGNORE_CASE)
    private val ANY_TAG = Regex("<[^>]+>")
    private val NUMERIC_ENTITY = Regex("&#(x?)([0-9a-fA-F]+);")

    /** What one request answered: the page's text, or why there is none. */
    class Answer(
        @JvmField val body: String?,
        @JvmField val status: Int,
        @JvmField val captcha: Boolean,
        @JvmField val captchaUrl: String? = null,
        @JvmField val rateLimited: Boolean = false,
        @JvmField val retryAfterMs: Long = 0L,
    )

    private val rateLock = Any()
    private var lastRequestAt = 0L
    private var coolDownUntil = 0L

    /** The address of the compact view of [target], with [target] encoded as the page wants it. */
    fun translateUrl(target: String, lang: String = "en-ru"): String =
        TRANSLATE_URL + lang + "&view=compact&url=" + URLEncoder.encode(target, "UTF-8")

    /**
     * One request through the compact view, cookies and the pause included. Blocking: call it away from the main
     * thread.
     */
    fun get(target: String, lang: String = "en-ru", timeoutSeconds: Long = 8L): Answer {
        val url = translateUrl(target, lang)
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
            .build()
        val client = appHttpClient(viaProxy = serviceConnected(), timeoutSeconds = timeoutSeconds)
            .newBuilder()
            .cookieJar(jar)
            .build()
        return try {
            client.newCall(request).execute().use { response ->
                val finalUrl = response.request.url.toString()
                val code = response.code
                val body = runCatching { response.body?.string() }.getOrNull()
                when {
                    // ProBela reads the address the challenge redirected to, not the one it asked for.
                    isCaptchaUrl(finalUrl) -> {
                        Logs.w("[Subscription] Yandex redirected to a captcha: $finalUrl")
                        Answer(null, code, captcha = true, captchaUrl = finalUrl)
                    }
                    code == 429 -> {
                        val seconds = response.header("Retry-After")?.trim()?.toLongOrNull() ?: 5L
                        val retryMs = (seconds * 1000L).coerceIn(MIN_COOLDOWN_MS, MAX_COOLDOWN_MS)
                        coolDown(retryMs)
                        Logs.w("[Subscription] Yandex is rate-limiting, waiting ${retryMs / 1000}s")
                        Answer(null, code, captcha = false, rateLimited = true, retryAfterMs = retryMs)
                    }
                    code == 403 -> {
                        // The error body of a 403 is the challenge page of a blocked address.
                        val captcha = isCaptcha(body, finalUrl)
                        Logs.w("[Subscription] Yandex answered HTTP 403 (captcha=$captcha)")
                        Answer(body, code, captcha, if (captcha) finalUrl else null)
                    }
                    code in 200..299 -> {
                        val captcha = isCaptcha(body, finalUrl)
                        if (captcha) Logs.w("[Subscription] Yandex answered with a challenge")
                        Answer(body, code, captcha, if (captcha) finalUrl else null)
                    }
                    else -> {
                        Logs.w("[Subscription] Yandex answered HTTP $code")
                        Answer(null, code, captcha = false)
                    }
                }
            }
        } catch (e: Exception) {
            Logs.w("[Subscription] Yandex cannot be reached", e)
            Answer(null, -1, captcha = false)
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
        return text.contains("smartcaptcha") || text.contains("checkboxcaptcha") || text.contains("showcaptcha") ||
            text.contains("captcha.yandex") || (text.contains("<title>") && text.contains("captcha"))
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

    /** The session of the requests: Yandex's own domains only, the newest value of a name wins. */
    private val jar = object : CookieJar {

        override fun loadForRequest(url: HttpUrl): List<Cookie> {
            if (!url.host.contains("yandex")) return emptyList()
            val header = stored()
            if (header.isEmpty()) return emptyList()
            return runCatching { Cookie.parseAll(url, header) }.getOrDefault(emptyList())
        }

        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            if (cookies.isEmpty()) return
            val merged = linkedMapOf<String, String>()
            parseCookies(merged, stored())
            for (cookie in cookies) merged[cookie.name] = cookie.value
            DataStore.profileCacheStore.putString(KEY_COOKIES, joinCookies(merged))
        }
    }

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
