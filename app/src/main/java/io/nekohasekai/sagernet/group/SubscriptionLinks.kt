package tkm.vitamin.vpn.group

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import tkm.vitamin.vpn.config.AppConfig
import tkm.vitamin.vpn.ktx.Logs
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
 * A list that cannot be fetched changes nothing: the last one that was fetched is used, and while there is none the
 * links the build carries ([AppConfig.SUBSCRIPTION_URLS]) are used.
 */
object SubscriptionLinks {

    /** One list as it was read; [version] is the number its publisher bumps when the links change. */
    private class Snapshot(val version: Int, val links: List<String>) {

        /** The link the subscription is known by: the first one of the list. */
        val primary get() = links.firstOrNull().orEmpty()
    }

    private const val FILE_NAME = "subscription-links.json"
    private const val KEY_VERSION = "version"
    private const val KEY_SUBSCRIPTIONS = "subscriptions"
    private const val KEY_URL = "url"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_PRIORITY = "priority"
    private const val KEY_LINKS = "links"

    /** The list is a few hundred bytes and the app is starting while it is asked for, so the request is a short one. */
    private const val TIMEOUT_SECONDS = 8L

    private val lock = Mutex()

    @Volatile
    private var cached: Snapshot? = null

    /** Whether the online list was asked for in this run of the app. */
    @Volatile
    private var fetched = false

    /** The links to use now: the online list the app has, or, while there is none, the ones the build carries. */
    fun current(): List<String> = snapshot().links

    /** The link the app's single subscription is known by; the other links are only fetched into it. */
    fun primary(): String = snapshot().primary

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
        return trimmed.isNotEmpty() && current().any { it == trimmed }
    }

    /**
     * Asks the provider for the list, once per run of the app, and returns the links to use. A list the app already
     * has - the same version and the same links - is not written again; a request that fails leaves the stored list in
     * place.
     */
    suspend fun refresh(): List<String> = lock.withLock {
        if (!fetched) {
            fetched = true
            val url = AppConfig.SUBSCRIPTION_LINKS_URL.trim()
            if (url.isNotEmpty()) {
                val answer = withContext(Dispatchers.IO) { download(url) }
                if (answer != null) store(answer)
            }
        }
        current()
    }

    private fun snapshot(): Snapshot {
        cached?.let { return it }
        synchronized(this) {
            cached?.let { return it }
            val loaded = readCache() ?: builtIn()
            cached = loaded
            return loaded
        }
    }

    private fun builtIn() = Snapshot(
        0,
        AppConfig.SUBSCRIPTION_URLS.map { it.trim() }.filter { it.isNotEmpty() },
    )

    private fun download(url: String): String? = runCatching {
        val client = appHttpClient(viaProxy = serviceConnected(), timeoutSeconds = TIMEOUT_SECONDS)
        client.newCall(Request.Builder().url(url).build()).execute().use { response ->
            if (!response.isSuccessful) {
                Logs.w("[Subscription] the links could not be fetched: HTTP ${response.code}")
                return@runCatching null
            }
            response.body?.string()
        }
    }.onFailure { Logs.w("[Subscription] the links could not be fetched", it) }.getOrNull()

    /** Keeps [text] when it is a list the app does not have yet. */
    private fun store(text: String) {
        val remote = parse(text)
        if (remote == null || remote.links.isEmpty()) {
            Logs.w("[Subscription] the links list could not be read")
            return
        }
        val known = cached ?: readCache()
        if (known != null && known.version == remote.version && known.links == remote.links) {
            Logs.i("[Subscription] the links are unchanged, version ${remote.version}")
            return
        }
        writeCache(remote)
        cached = remote
        Logs.i("[Subscription] ${remote.links.size} links, version ${remote.version}")
    }

    private fun parse(text: String): Snapshot? = runCatching {
        val body = text.trim()
        // A bare array of links is read too: the version is then the one the app has, so the list is kept.
        if (body.startsWith("[")) return@runCatching Snapshot(0, linksOf(JSONArray(body)))
        val json = JSONObject(body)
        Snapshot(json.optInt(KEY_VERSION, 0), linksOf(json.optJSONArray(KEY_SUBSCRIPTIONS) ?: JSONArray()))
    }.getOrNull()

    /** The enabled links of [array], in the order of their priority. */
    private fun linksOf(array: JSONArray): List<String> {
        val links = ArrayList<Pair<Int, String>>(array.length())
        for (index in 0 until array.length()) {
            val item = array.optJSONObject(index)
            if (item != null) {
                if (!item.optBoolean(KEY_ENABLED, true)) continue
                val url = item.optString(KEY_URL).trim()
                if (url.isEmpty()) continue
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
        if (links.isEmpty()) null else Snapshot(json.optInt(KEY_VERSION, 0), links)
    }.getOrNull()

    private fun writeCache(snapshot: Snapshot) {
        runCatching {
            val json = JSONObject().put(KEY_VERSION, snapshot.version).put(KEY_LINKS, JSONArray(snapshot.links))
            val target = cacheFile()
            val temp = File(target.parentFile, target.name + ".tmp")
            temp.writeText(json.toString(), Charsets.UTF_8)
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
        }.onFailure { Logs.w("[Subscription] the links list cannot be saved", it) }
    }
}
