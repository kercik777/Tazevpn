package tkm.vitamin.vpn.group

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import tkm.vitamin.vpn.config.AppConfig
import tkm.vitamin.vpn.database.SagerDatabase
import tkm.vitamin.vpn.ktx.Logs
import tkm.vitamin.vpn.ktx.readableMessage
import tkm.vitamin.vpn.ktx.app
import tkm.vitamin.vpn.ktx.appHttpClient
import tkm.vitamin.vpn.ktx.serviceConnected
import java.io.File

/**
 * The links the app's subscription is made of, as the provider publishes them at [AppConfig.SUBSCRIPTION_LINKS_URL]:
 *
 * ```json
 * {"version": 1, "subscriptions": [{"id": "sub-1", "url": "https://...", "enabled": true, "priority": 1}]}
 * ```
 *
 * The answer is kept in the app's files together with its version. The list is asked for once per run of the app, and
 * a version the app already has is used as it is: only a different version replaces the stored one. Links come in the
 * order of their `priority`, and the links with `enabled` set to false are left out, so a link added, removed or
 * reordered by the provider reaches the app without a new build.
 *
 * A page is asked for at the provider's own address first. When that one fails or answers with something else, the
 * same page is fetched through Yandex Translate ([YandexTranslate]). If neither returns a usable link list, the app
 * switches to its pre-aggregated subscription on GitLab Raw as one source. A challenge of Yandex is answered in a
 * WebView ([YandexCaptchaSolver]).
 *
 * A list that cannot be fetched changes nothing: the last one that was fetched is used, and while there is none the
 * link of the subscription the app already has is used, so the app never shows a subscription of its own that the
 * provider did not publish. Nothing is built into the app: a build without a fetched list and without a subscription
 * has no servers at all.
 */
object SubscriptionLinks {

    /**
     * One list as it was read; [version] is the number its publisher bumps when the links change, [ids] maps a link
     * to the id its publisher gave it ("sub-1"), which is how the logs name it instead of the address.
     */
    private class Snapshot(
        val version: Int,
        val links: List<String>,
        val ids: Map<String, String> = emptyMap(),
        /** Epoch seconds of the answer this list came in; 0 for a list stored by a build that kept no stamp. */
        val fetchedAt: Long = 0L,
    )

    private const val FILE_NAME = "subscription-links.json"
    private const val KEY_VERSION = "version"
    private const val KEY_SUBSCRIPTIONS = "subscriptions"
    private const val KEY_URL = "url"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_PRIORITY = "priority"
    private const val KEY_ID = "id"
    private const val KEY_IDS = "ids"
    private const val KEY_LINKS = "links"
    private const val KEY_FETCHED_AT = "fetchedAt"

    /** The list is a few hundred bytes and the app is starting while it is asked for, so the request is a short one. */
    private const val TIMEOUT_SECONDS = 8L

    /** Pre-aggregated subscription used only when both the link-list origin and its Yandex fallback fail. */
    private val gitLabAggregateUrl: String get() = AppConfig.GITLAB_SUBSCRIPTION_URL.trim()
    private const val GITLAB_AGGREGATE_ID = "gitlab-aggregate"

    /** What the logs and the change sheet call the online list itself, instead of writing its address. */
    const val MAIN_LABEL = "global_link"

    /** The versions of the list this build reads. A newer one is left aside: the last list the app has stays. */
    private const val SUPPORTED_VERSION = 1

    /**
     * The pairs the compact view is asked for: `en-ru` as ProBela asks it, then `en-en` for the page without a
     * translation, whose text a document of ours must match to the letter.
     */
    private val LANGUAGES = listOf("en-ru", "en-en")

    private val lock = Mutex()

    @Volatile
    private var cached: Snapshot? = null

    /** The id of every link of the list in effect, so a log line can name a link without writing it down. */
    @Volatile
    private var labelMap: Map<String, String> = emptyMap()

    /** Whether the online list was asked for in this run of the app. */
    @Volatile
    private var fetched = false

    /** The link of the subscription the app already has, when no list was fetched in this run of the app. */
    @Volatile
    private var adoptedLink: String? = null

    /** Whether [adoptedLink] was already looked up. */
    @Volatile
    private var adoptedLooked = false

    /**
     * The links to use now: the online list the app has, or, while there is none, the link of the subscription the
     * app already has - never a link of the build's own.
     */
    fun current(): List<String> = effective()

    /**
     * The name a link is written under in the logs and the change sheet: the id its publisher gave it ("sub-1"),
     * [MAIN_LABEL] for the online list itself, and its host for a link the list does not hold.
     */
    fun labelOf(url: String): String {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return MAIN_LABEL
        if (trimmed == AppConfig.SUBSCRIPTION_LINKS_URL) return MAIN_LABEL
        labelMap[trimmed]?.let { return it }
        return runCatching { java.net.URI(trimmed).host }.getOrNull()?.takeIf { it.isNotEmpty() } ?: "link"
    }

    /** [text] with every address the app knows replaced by its [labelOf], for the messages that quote a server. */
    fun redact(text: String): String {
        if (text.isEmpty()) return text
        var out = text
        // Longest first: one address can be the beginning of another.
        for ((url, id) in labelMap.entries.sortedByDescending { it.key.length }) out = out.replace(url, id)
        return out.replace(AppConfig.SUBSCRIPTION_LINKS_URL, MAIN_LABEL)
    }

    /** The link the app's single subscription is known by; the other links are only fetched into it. */
    fun primary(): String = effective().firstOrNull().orEmpty()

    /**
     * Whether [url] is the subscription the app creates: every other subscription URL is refused, wherever it comes
     * from. The rest of the links are only fetched into it, so the app always shows one subscription.
     */
    fun isBuiltIn(url: String?): Boolean {
        val trimmed = url?.trim().orEmpty()
        return trimmed.isNotEmpty() && trimmed == primary()
    }

    /** Whether [url] is one of the links the app's subscription is made of. */
    fun contains(url: String?): Boolean {
        val trimmed = url?.trim().orEmpty()
        return trimmed.isNotEmpty() && effective().any { it == trimmed }
    }

    /**
     * Asks the provider for the list - once per run of the app, or on every call with [force] - and returns the links
     * to use. The list has no shelf life: it is a few hundred bytes, and the links it names are what every server is
     * taken by, so a list the provider has already replaced is worth less than the request it costs to ask for it.
     * Only a whole list of a version this build reads replaces the stored one: a request that fails, an answer that is
     * not a list, and a version from the future all leave the last good list in place, which is what keeps the app
     * working while the provider's own address is unreachable. [interactive] lets a Yandex challenge be put to the
     * user, when the caller is acting on their behalf.
     */
    suspend fun refresh(force: Boolean = false, interactive: Boolean = false): List<String> {
        return lock.withLock {
            if (force || !fetched) {
                fetched = true
                fetchAndStore(interactive)
            }
            current()
        }
    }

    /** Asks the provider once and keeps what came in; a failure leaves the list the app has. */
    private suspend fun fetchAndStore(interactive: Boolean) {
        val fresh = try {
            withContext(Dispatchers.IO) { fetch(interactive) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Whatever went wrong, the app keeps the list it has.
            Logs.w("[Subscription] the list could not be fetched: " + redact(e.readableMessage))
            null
        }
        if (fresh != null) store(fresh)
        else Logs.w("[Subscription] the list stays as it was, ${current().size} links")
    }

    /**
     * The provider's link list, tried directly and then through Yandex. If both fail, use the pre-aggregated GitLab
     * subscription as a single source; the normal subscription fetch will validate the actual feed.
     */
    private suspend fun fetch(interactive: Boolean): Snapshot? {
        val url = AppConfig.SUBSCRIPTION_LINKS_URL.trim()
        if (url.isEmpty()) return gitLabAggregateFallback()
        val body = direct(url)
        if (body != null) {
            parse(body)?.let {
                Logs.i("[Subscription] the list came from the provider")
                return it
            }
            Logs.w("[Subscription] the provider's answer is not a list this build reads")
        }
        val translated = try {
            viaYandex(url, interactive)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logs.w("[Subscription] Yandex could not provide the link list: " + redact(e.readableMessage))
            null
        }
        if (translated != null) return translated
        return gitLabAggregateFallback()
    }

    /**
     * The third-stage fallback is not a link-list document: GitLab already hosts the merged server subscription.
     * Keep its raw URL as the built-in group's single source. Do not download the feed here; the regular subscription
     * refresh will fetch it once, avoiding a duplicate full download on every app start.
     */
    private fun gitLabAggregateFallback(): Snapshot? {
        val url = gitLabAggregateUrl
        if (url.isEmpty()) {
            Logs.w("[Subscription] the GitLab fallback URL is not configured")
            return null
        }
        Logs.i("[Subscription] using the pre-aggregated GitLab subscription as the fallback source")
        return Snapshot(
            SUPPORTED_VERSION,
            listOf(url),
            mapOf(url to GITLAB_AGGREGATE_ID),
        )
    }

    /** The provider's own address: the way the list is meant to be fetched. */
    private fun direct(url: String): String? = runCatching {
        // The whole call is capped: a few hundred bytes cannot need more, and a blocked host would otherwise sit on the
        // socket timeouts of its routes for half a minute before the fallback below could even start.
        val client = appHttpClient(viaProxy = serviceConnected(), timeoutSeconds = TIMEOUT_SECONDS)
            .newBuilder().callTimeout(TIMEOUT_SECONDS, java.util.concurrent.TimeUnit.SECONDS).build()
        client.newCall(Request.Builder().url(url).build()).execute().use { response ->
            if (!response.isSuccessful) {
                Logs.w("[Subscription] the provider answered HTTP ${response.code}")
                return@runCatching null
            }
            response.body?.string()
        }
    }.onFailure { Logs.w("[Subscription] the provider cannot be reached: " + redact(it.readableMessage)) }.getOrNull()

    /**
     * The same address through Yandex Translate: the page comes back as text in a `<pre>` block, and the document is
     * taken from it untouched ([YandexTranslate.extract]). A challenge is answered in a WebView and the page is asked
     * for once more; a 429 is waited out once, as ProBela's updater does.
     */
    private suspend fun viaYandex(url: String, interactive: Boolean): Snapshot? {
        // No resolver means no Yandex either: the twelve seconds of a warm-up that cannot connect are not worth the log
        // line they produce.
        if (!YandexTranslate.available()) {
            Logs.w("[Subscription] no DNS for Yandex either, the list is not asked through it")
            return null
        }
        // The session first, on one thread: two parallel requests that both reach for the warm-up would leave one of
        // them without the cookies Yandex wants, and it would come back as a refusal.
        withContext(Dispatchers.IO) { YandexTranslate.prepare() }
        // Both languages at once: they are two requests to the same host, and asking them one after the other was half
        // of the delay when Yandex was slow or unreachable.
        val answers = coroutineScope {
            LANGUAGES.map { lang -> async(Dispatchers.IO) { lang to askYandex(url, lang) } }.awaitAll()
        }
        for ((lang, answer) in answers) {
            document(answer)?.let {
                Logs.i("[Subscription] the list came through Yandex ($lang)")
                return it
            }
            if (!answer.captcha) {
                if (YandexTranslate.refused(answer.body)) {
                    Logs.w("[Subscription] Yandex cannot open this address itself ($lang)")
                } else {
                    Logs.w("[Subscription] Yandex answered without the list ($lang)")
                }
            }
        }
        // A challenge is the only thing left worth a browser, and it is asked for in the first language.
        val lang = LANGUAGES.firstOrNull { l -> answers.any { it.first == l && it.second.captcha } } ?: return null
        val captcha = answers.first { it.first == lang }.second
        val challenge = captcha.captchaUrl ?: YandexTranslate.translateUrl(url, lang)
        if (!YandexCaptchaSolver.solve(challenge, interactive)) {
            Logs.w("[Subscription] the Yandex challenge was not passed")
            return null
        }
        val answer = askYandex(url, lang)
        document(answer)?.let {
            Logs.i("[Subscription] the list came through Yandex after the challenge")
            return it
        }
        if (answer.captcha) Logs.w("[Subscription] Yandex asks for a challenge again")
        return null
    }

    /** One request, and a second one after the pause a 429 named. */
    private suspend fun askYandex(url: String, lang: String): YandexTranslate.Answer {
        var answer = YandexTranslate.get(url, lang)
        if (answer.rateLimited) {
            Logs.w("[Subscription] Yandex asked to wait ${answer.retryAfterMs} ms")
            delay(answer.retryAfterMs)
            answer = YandexTranslate.get(url, lang)
        }
        return answer
    }

    /** The list the page printed, when it printed one. */
    private fun document(answer: YandexTranslate.Answer): Snapshot? =
        answer.body?.let { YandexTranslate.extract(it) }?.let { parse(it) }

    private fun snapshot(): Snapshot {
        cached?.let { return it }
        synchronized(this) {
            cached?.let { return it }
            val loaded = readCache() ?: Snapshot(0, emptyList())
            cached = loaded
            return loaded
        }
    }

    /** The links in force: the list, or, while the app has no list, the link of the subscription it already has. */
    private fun effective(): List<String> {
        val links = snapshot().links
        if (links.isNotEmpty()) return links
        val known = adopted()
        return if (known.isEmpty()) emptyList() else listOf(known)
    }

    /**
     * The link of the subscription the app already has, so that the app keeps updating it when the list cannot be
     * fetched. Looked up once per run of the app: the subscription's link does not change.
     */
    private fun adopted(): String {
        adoptedLink?.let { return it }
        if (adoptedLooked) return ""
        // The table itself, not the repository: this is asked from the screen's thread, and reading must not create
        // the Default group or raise a tab order on the way.
        val found = runCatching {
            SagerDatabase.groupDao.allGroups().firstOrNull { it.isSubscription }?.url.orEmpty().trim()
        }.getOrNull() ?: return ""
        adoptedLink = found
        adoptedLooked = true
        if (found.isNotEmpty()) Logs.i("[Subscription] no list yet, the app keeps the subscription it has")
        return found
    }

    /** Keeps [snapshot] when the app does not have it yet. */
    private fun store(snapshot: Snapshot) {
        val now = System.currentTimeMillis() / 1000
        val known = cached ?: readCache()
        if (known != null && known.version == snapshot.version && known.links == snapshot.links) {
            // The ids of the links come with a newer build of the app, not with a new version of the list: they are
            // taken then as well, so a list kept before them starts naming its links instead of its hosts. The stamp
            // is renewed either way: the document answered, which is what makes it fresh.
            val kept = Snapshot(known.version, known.links, if (known.ids.isEmpty()) snapshot.ids else known.ids, now)
            writeCache(kept)
            cached = kept
            labelMap = kept.ids
            Logs.i("[Subscription] the list is the one the app has, version ${kept.version}")
            return
        }
        val fresh = Snapshot(snapshot.version, snapshot.links, snapshot.ids, now)
        writeCache(fresh)
        cached = fresh
        labelMap = fresh.ids
        Logs.i("[Subscription] ${fresh.links.size} links, version ${fresh.version}")
    }

    /**
     * The list a document holds: the version it names (0 for a document that names none) and the links it carries.
     * Null when it is not a document of this kind, carries no links, or is of a version newer than this build reads.
     */
    private fun parse(text: String): Snapshot? = runCatching {
        val body = text.trim()
        // A bare array of links is read too: the version is then the one the app has, so the list is kept.
        if (body.startsWith("[")) {
            val ids = HashMap<String, String>()
            val links = linksOf(JSONArray(body), ids)
            return@runCatching if (links.isEmpty()) null else Snapshot(0, links, ids)
        }
        val json = JSONObject(body)
        val version = json.optInt(KEY_VERSION, 0)
        if (version < 0 || version > SUPPORTED_VERSION) {
            Logs.w("[Subscription] the list is version $version, and this build reads up to $SUPPORTED_VERSION")
            return@runCatching null
        }
        val ids = HashMap<String, String>()
        val links = linksOf(json.optJSONArray(KEY_SUBSCRIPTIONS) ?: JSONArray(), ids)
        if (links.isEmpty()) null else Snapshot(version, links, ids)
    }.getOrNull()

    /** The enabled links of [array], in the order of their priority; [ids] collects each link's own id. */
    private fun linksOf(array: JSONArray, ids: MutableMap<String, String>): List<String> {
        val links = ArrayList<Pair<Int, String>>(array.length())
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index)
            if (item != null) {
                if (!item.optBoolean(KEY_ENABLED, true)) continue
                val url = item.optString(KEY_URL).trim()
                if (url.isEmpty()) continue
                val id = item.optString(KEY_ID).trim()
                if (id.isNotEmpty()) ids[url] = id
                links.add(item.optInt(KEY_PRIORITY, Int.MAX_VALUE) to url)
            } else {
                val url = array.optString(index).trim()
                if (url.isNotEmpty()) links.add(Int.MAX_VALUE to url)
            }
        }
        // sortedBy keeps the order of the list for links of the same priority.
        return links.sortedBy { it.first }.map { it.second }
    }

    private fun cacheFile(): File = File(app.filesDir, FILE_NAME)

    private fun readCache(): Snapshot? = runCatching {
        val file = cacheFile()
        if (!file.isFile) return@runCatching null
        val json = JSONObject(file.readText(Charsets.UTF_8))
        val array = json.optJSONArray(KEY_LINKS) ?: return@runCatching null
        val links = (0 until array.length()).map { array.optString(it).trim() }.filter { it.isNotEmpty() }
        if (links.isEmpty()) return@runCatching null
        val ids = HashMap<String, String>()
        json.optJSONObject(KEY_IDS)?.let { saved ->
            for (key in saved.keys()) ids[key] = saved.optString(key)
        }
        Snapshot(json.optInt(KEY_VERSION, 0), links, ids, json.optLong(KEY_FETCHED_AT, 0L)).also { labelMap = it.ids }
    }.getOrNull()

    private fun writeCache(snapshot: Snapshot) {
        runCatching {
            val json = JSONObject().put(KEY_VERSION, snapshot.version).put(KEY_LINKS, JSONArray(snapshot.links))
                .put(KEY_FETCHED_AT, snapshot.fetchedAt)
            if (snapshot.ids.isNotEmpty()) json.put(KEY_IDS, JSONObject(snapshot.ids))
            val target = cacheFile()
            val temp = File(target.parentFile, target.name + ".tmp")
            temp.writeText(json.toString(), Charsets.UTF_8)
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
        }.onFailure { Logs.w("[Subscription] the links list cannot be saved: " + redact(it.readableMessage)) }
    }
}
