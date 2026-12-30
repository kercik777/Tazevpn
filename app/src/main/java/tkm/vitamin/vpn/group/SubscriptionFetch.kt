package tkm.vitamin.vpn.group

import androidx.core.net.toUri
import tkm.vitamin.vpn.R
import tkm.vitamin.vpn.database.SubHttpVersion
import tkm.vitamin.vpn.database.SubUserInfo
import tkm.vitamin.vpn.ktx.HttpGetOptions
import tkm.vitamin.vpn.ktx.Logs
import tkm.vitamin.vpn.ktx.app
import tkm.vitamin.vpn.ktx.httpGet
import tkm.vitamin.vpn.ktx.readableMessage
import java.io.ByteArrayOutputStream

/** GroupUpdater::fetch (GroupUpdater.cpp:448-463), plus the Android `content://` subscription URLs. */
object SubscriptionFetch {

    /** kMaxSubscriptionBytes (GroupUpdater.cpp:24). */
    const val MAX_BYTES = 64L * 1024 * 1024

    /** The body of an HTTP error status is logged up to this size. */
    private const val MAX_LOGGED_BODY = 4096

    /**
     * [error] is null on success; [subInfo] is what the headers and the body's head said ([SubscriptionMetadata]);
     * [routing] is the trimmed `routing` header (GroupUpdater.cpp fetch), "" when absent.
     */
    class Result(
        @JvmField val body: String,
        @JvmField val subInfo: SubUserInfo,
        @JvmField val error: String?,
        @JvmField val routing: String = "",
        /** [ProviderApps.read]: the per-app-proxy fields, "" when the subscription sends none. */
        @JvmField val apps: String = "",
    )

    fun fetch(url: String, rawName: String, identity: RequestIdentity): Result {
        // ImportUrl names the request by its URL, whose userinfo is the Basic auth credential.
        val name = withoutUserInfo(rawName)
        val encrypted = ProviderLinks.isEncrypted(url)
        Logs.i(">>>>>>>> " + app.getString(R.string.subs_requesting, name))
        // Inline profile-set links are local data, not URLs: never pass them to an HTTP client.
        if (InlineSubscriptions.isLink(url)) return Result(url.trim(), SubUserInfo(), null)
        val result = try {
            val resolved = ProviderLinks.decodeChecked(url)?.data ?: url
            if (!encrypted && resolved.startsWith("content://", ignoreCase = true)) readContent(resolved)
            else {
                require(SubscriptionCrypto.isHttpUrl(resolved))
                request(resolved, identity)
            }
        } catch (_: Exception) {
            Result("", SubUserInfo(), app.getString(R.string.provider_crypto_import_error))
        }
        if (result.error != null && !encrypted && SubscriptionCrypto.isHttpUrl(url)) {
            if (YandexTranslate.available()) {
                // The provider's own address does not answer - in Russia it can be the whole of Cloudflare's own - so
                // the same address is asked for through Yandex Translate, whose network is not the one the app is on.
                viaYandex(url, name)?.let { answer ->
                    SubscriptionCache.save(url, answer.body)
                    Logs.i("<<<<<<<< " + app.getString(R.string.subs_request_finished, name))
                    return answer
                }
            } else {
                // No DNS at all: the translator's page is out of reach as much as the link is, and its twelve seconds
                // would be spent to learn that. The cache below still has the last answer the app got.
                Logs.w("[Subscription] no DNS for Yandex either, the link is not asked through it: $name")
            }
        }
        if (result.error != null) {
            // The built-in subscription falls back to the last successful answer when its server is unreachable.
            val cached = SubscriptionCache.load(url)
            if (cached != null) {
                Logs.w("<<<<<<<< " + app.getString(R.string.subscription_from_cache))
                return Result(cached, SubscriptionMetadata.read({ "" }, cached), null)
            }
            if (encrypted) {
                // HTTP clients can include the decoded URL in exceptions and providers can echo them in error bodies.
                val safeError = app.getString(R.string.provider_crypto_fetch_error)
                Logs.w("<<<<<<<< " + app.getString(R.string.subs_request_error, name, safeError))
                return Result("", SubUserInfo(), safeError)
            }
            val reason = withoutUrls(result.error, url)
            Logs.w("<<<<<<<< " + app.getString(R.string.subs_request_error, name, reason + "\n" + withoutUrls(result.body, url)))
            return Result("", SubUserInfo(), reason)
        }
        SubscriptionCache.save(url, result.body)
        Logs.i("<<<<<<<< " + app.getString(R.string.subs_request_finished, name))
        if (result.subInfo.serverInterval > 0) {
            Logs.i(app.getString(R.string.subs_server_interval, result.subInfo.serverInterval))
        }
        return result
    }

    /** How long the page of a link is waited for through Yandex: it is fetched by Yandex itself, not by the phone. */
    private const val YANDEX_TIMEOUT_SECONDS = 12L

    /**
     * The same subscription through Yandex Translate ([YandexTranslate]): the page comes back as the text of its
     * document, and the servers are read from it untouched. A check Yandex answers with is put to the user
     * ([YandexCaptchaRequests]) - on the screen or in the shade - and the page is asked for once more with the
     * cookies the check left. Null when neither the page nor the check worked out.
     */
    private fun viaYandex(url: String, name: String): Result? {
        var answer = YandexTranslate.get(url, "en-ru", YANDEX_TIMEOUT_SECONDS)
        if (answer.captcha) {
            Logs.i(">>>>>>>> Yandex asks for a check before the subscription of $name")
            val page = answer.captchaUrl ?: YandexTranslate.translateUrl(url, "en-ru")
            if (!YandexCaptchaRequests.ask(page)) {
                Logs.w("[Subscription] the Yandex check did not come back, the link is left as it was")
                return null
            }
            answer = YandexTranslate.get(url, "en-ru", YANDEX_TIMEOUT_SECONDS)
        }
        if (answer.captcha) return null
        val page = answer.body ?: return null
        val body = YandexTranslate.extract(page) ?: return null
        // An error page is not a subscription: it would take the servers of the group away instead of adding them.
        if (!looksLikeSubscription(body)) {
            Logs.w("[Subscription] Yandex answered with a page, not with the subscription of $name")
            return null
        }
        return Result(body, SubscriptionMetadata.read({ "" }, body), null, "", ProviderApps.read({ "" }, body))
    }

    /** Whether [body] can be a subscription at all: server links, a whole config, or the one token of a base64 list. */
    private fun looksLikeSubscription(body: String): Boolean {
        val text = body.trim()
        if (text.isEmpty()) return false
        if (text.contains("://") || text.contains("proxies:") || text.contains("outbounds")) return true
        val token = WHITESPACE.replace(text, "")
        return token.length >= 24 && token.all { it.isLetterOrDigit() || it == '+' || it == '/' || it == '=' }
    }

    private val WHITESPACE = Regex("\\s+")

    private val URL = Regex("""[A-Za-z][A-Za-z0-9+.\-]*://[^\s"'<>]+""")

    private val USER_INFO = Regex("""([A-Za-z][A-Za-z0-9+.\-]*://)[^/?#\s]*@""")

    private fun withoutUserInfo(text: String): String = USER_INFO.replace(text, "$1")

    /** withoutUrls (GroupUpdater.cpp): an HTTP error text can embed the request or redirect URL, and with it the subscription token. */
    private fun withoutUrls(text: String, url: String): String {
        fun hostOf(u: String): String = runCatching { u.toUri().host }.getOrNull()?.takeIf { it.isNotEmpty() } ?: "\u2026"
        var redacted = text
        if (url.isNotEmpty()) redacted = redacted.replace(url, hostOf(url))
        return URL.replace(redacted) { hostOf(it.value) }
    }

    private fun request(url: String, identity: RequestIdentity): Result {
        val result = requestAs(url, identity)
        // Some subscription proxies (p.kfwl.lol) serve a web page to a client they do not know; with the app's own
        // agent (not one the user set) the request is made once more as the widespread v2rayNG.
        if (result.error == null && identity.userAgent.startsWith("Happ/3.0 ") && looksLikeWebPage(result.body)) {
            Logs.i("The server returned a web page; requesting the subscription again as another client")
            return requestAs(url, RequestIdentity("v2rayNG/1.10.16", identity.sendHwid, identity.device, identity.timeoutSeconds,
                identity.sendHwidInCookie, identity.allowInsecureRequests))
        }
        return result
    }

    private fun looksLikeWebPage(body: String): Boolean {
        val head = body.trimStart().take(16).lowercase()
        return head.startsWith("<!doctype html") || head.startsWith("<html")
    }

    private fun requestAs(url: String, identity: RequestIdentity): Result {
        val response = httpGet(
            url,
            HttpGetOptions(
                userAgent = identity.userAgent,
                // turnplus.xyz and the like answer a request without Accept with their web page.
                headers = listOf("Accept" to "*/*") + identity.headers(),
                maxBytes = MAX_BYTES,
                timeoutSeconds = identity.timeoutSeconds,
                // A host that answers nothing must not hold the update on its route retries: the headers are waited
                // for one timeout, and the translator is asked next.
                headersTimeoutSeconds = identity.timeoutSeconds,
                allowInsecure = identity.allowInsecureRequests,
                tlsVersion = identity.tlsVersion,
                http2 = identity.httpVersion != SubHttpVersion.HTTP11,
            ),
        )
        if (!response.ok) {
            val body = String(response.data, 0, minOf(response.data.size, MAX_LOGGED_BODY), Charsets.UTF_8)
            return Result(body, SubUserInfo(), response.error)
        }
        val body = try {
            SubscriptionCrypto.decryptResponse(response.finalUrl.ifBlank { url }, String(response.data, Charsets.UTF_8), response.header("Encrypt-Tag"), url)
        } catch (_: Exception) {
            return Result("", SubUserInfo(), app.getString(R.string.provider_crypto_response_error))
        }
        return Result(body, SubscriptionMetadata.read(response::header, body), null, response.header(SubscriptionRoute.HEADER).trim(), ProviderApps.read(response::header, body))
    }

    private fun readContent(url: String): Result = try {
        val input = app.contentResolver.openInputStream(url.toUri()) ?: error("cannot open $url")
        val out = ByteArrayOutputStream()
        input.use {
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val read = it.read(buffer)
                if (read < 0) break
                out.write(buffer, 0, read)
                if (out.size() > MAX_BYTES) error(app.getString(R.string.subs_response_too_large, MAX_BYTES / (1024 * 1024)))
            }
        }
        val body = out.toString(Charsets.UTF_8.name())
        Result(body, SubscriptionMetadata.read({ "" }, body), null, "", ProviderApps.read({ "" }, body))
    } catch (e: Exception) {
        Result("", SubUserInfo(), e.readableMessage)
    }
}
