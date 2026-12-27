package tkm.vitamin.vpn.update

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Request
import tkm.vitamin.vpn.R
import tkm.vitamin.vpn.config.AppConfig
import tkm.vitamin.vpn.group.YandexTranslate
import tkm.vitamin.vpn.ktx.Logs
import tkm.vitamin.vpn.ktx.app
import tkm.vitamin.vpn.ktx.appHttpClient
import tkm.vitamin.vpn.ktx.readableMessage
import tkm.vitamin.vpn.ktx.serviceConnected
import java.util.concurrent.TimeUnit

/**
 * What the provider says about the newest build: a small document with the version it offers and one address per place
 * the file lives, so the same build is downloaded from wherever it is convenient.
 *
 * The document is asked directly first, then through Yandex Translate. If both fail, the configured GitLab document is
 * tried as the third source. The keys are what the screen shows, so a provider who renames a place, or adds one this
 * build never heard of, is followed without a new build; a key with an empty value is left out entirely.
 *
 * `version` is what the screen compares: the version the installed APK carries is read from the package itself, and a
 * larger number in the document means there is a newer build to download.
 *
 * ```json
 * { "version": "1.1.9", "Через Яндекс": "https://...", "Через Mailru": "", "Через GitHub": "https://..." }
 * ```
 */
object AppUpdates {

    /** One place the new build can be downloaded from; [label] is the document's key, as the provider wrote it. */
    class Source(@JvmField val label: String, @JvmField val url: String)

    /** The offered version and the places it can be taken from, in the document's own order. */
    class Release(@JvmField val version: String, @JvmField val sources: List<Source>)

    /** How the answer came, for the log; [release] is null when neither road had a document. */
    class Answer(
        @JvmField val release: Release?,
        @JvmField val throughYandex: Boolean,
        @JvmField val error: String?,
        @JvmField val fromCache: Boolean = false,
    )

    /** A few hundred bytes cannot need more; a blocked host would otherwise sit here for half a minute. */
    private const val TIMEOUT_SECONDS = 8L
    private const val CHECK_INTERVAL_MS = 3 * 60 * 60 * 1000L
    private const val PREFS_NAME = "app_update_check_cache"
    private const val KEY_LAST_CHECK_MS = "last_check_ms"
    private const val KEY_RELEASE_JSON = "release_json"
    private val checkLock = Mutex()

    /** Yandex translates to Russian by default; the pair only names the page it renders. */
    private val LANGUAGES = listOf("en-ru", "en-en")

    /** The key that carries the version itself, which the provider may write in either language. */
    private val VERSION_KEYS = listOf("version", "версия")

    /** `"key": "value"` as a hand-written document has it, the value quoted or a bare token like a version number. */
    private val MEMBER = Regex("\"((?:[^\"\\\\]|\\\\.)*)\"\\s*:\\s*(\"(?:[^\"\\\\]|\\\\.)*\"|[^,}\\s]+)")

    /**
     * Automatic check: consults the saved release first and contacts the network at most once per three hours.
     * A newer cached release is returned even when the app is offline, until the installed version catches up.
     */
    suspend fun check(url: String, installedVersion: String, force: Boolean = false): Answer =
        withContext(Dispatchers.IO) {
            checkLock.withLock {
                val prefs = app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                val cached = readCachedRelease(prefs)
                val lastCheck = prefs.getLong(KEY_LAST_CHECK_MS, 0L)
                if (!force && !checkDue(System.currentTimeMillis(), lastCheck)) {
                    return@withLock Answer(cached, false, null, fromCache = true)
                }

                val answer = fetch(url)
                val editor = prefs.edit().putLong(KEY_LAST_CHECK_MS, System.currentTimeMillis())
                if (answer.release != null) {
                    editor.putString(KEY_RELEASE_JSON, serialize(answer.release))
                }
                editor.apply()

                if (answer.release != null) return@withLock answer
                if (cached != null && isNewer(cached.version, installedVersion)) {
                    Logs.i("[Update] network check failed; keeping cached version ${cached.version}")
                    return@withLock Answer(cached, false, answer.error, fromCache = true)
                }
                answer
            }
        }

    internal fun checkDue(nowMillis: Long, lastCheckMillis: Long): Boolean =
        lastCheckMillis <= 0L || nowMillis < lastCheckMillis || nowMillis - lastCheckMillis >= CHECK_INTERVAL_MS

    private fun readCachedRelease(prefs: android.content.SharedPreferences): Release? = runCatching {
        val encoded = prefs.getString(KEY_RELEASE_JSON, null)
        if (encoded.isNullOrBlank()) return@runCatching null
        val json = org.json.JSONObject(encoded)
        val version = json.optString("version").trim()
        if (version.isEmpty()) return@runCatching null
        val sourcesJson = json.optJSONArray("sources") ?: org.json.JSONArray()
        val sources = (0 until sourcesJson.length()).mapNotNull { index ->
            val source = sourcesJson.optJSONObject(index) ?: return@mapNotNull null
            val label = source.optString("label").trim()
            val url = source.optString("url").trim()
            if (label.isEmpty() || url.isEmpty()) null else Source(label, url)
        }
        Release(version, sources)
    }.onFailure { Logs.w("[Update] cached release could not be read: " + it.readableMessage) }.getOrNull()

    private fun serialize(release: Release): String {
        val sources = org.json.JSONArray()
        release.sources.forEach { source ->
            sources.put(org.json.JSONObject().put("label", source.label).put("url", source.url))
        }
        return org.json.JSONObject().put("version", release.version).put("sources", sources).toString()
    }

    /** Asks the document from [url]: the provider's own address first, then Yandex Translate. Blocking: IO thread. */
    suspend fun fetch(url: String): Answer = withContext(Dispatchers.IO) {
        val address = url.trim()
        if (address.isEmpty()) return@withContext Answer(null, false, "")
        val direct = direct(address)
        if (direct != null) {
            val release = parse(direct)
            if (release != null) {
                Logs.i("[Update] the provider named version ${release.version}, ${release.sources.size} places to get it")
                return@withContext Answer(release, false, null)
            }
            Logs.w("[Update] the provider's answer is not an update document")
        }
        val translated = try {
            viaYandex(address)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logs.w("[Update] Yandex failed: " + e.readableMessage)
            null
        }
        if (translated != null) {
            val release = parse(translated)
            if (release != null) {
                Logs.i("[Update] the document came through Yandex: version ${release.version}, ${release.sources.size} places")
                return@withContext Answer(release, true, null)
            }
            Logs.w("[Update] Yandex's answer is not an update document")
        }
        val gitLabUrl = AppConfig.UPDATE_URL_GITLAB.trim()
        if (gitLabUrl.isNotEmpty() && gitLabUrl != address) {
            val mirrored = direct(gitLabUrl)
            if (mirrored != null) {
                val release = parse(mirrored)
                if (release != null) {
                    Logs.i("[Update] the document came from the GitLab fallback: version ${release.version}, ${release.sources.size} places")
                    return@withContext Answer(release, false, null)
                }
                Logs.w("[Update] the GitLab fallback is not an update document")
            }
        }
        Answer(null, translated != null, app.getString(R.string.qmobile_updates_failed))
    }

    /** The document from the provider's own address; null when it does not answer with one. */
    private fun direct(url: String): String? = runCatching {
        val client = appHttpClient(viaProxy = serviceConnected(), timeoutSeconds = TIMEOUT_SECONDS)
            .newBuilder().callTimeout(TIMEOUT_SECONDS, TimeUnit.SECONDS).build()
        client.newCall(Request.Builder().url(url).build()).execute().use { response ->
            if (!response.isSuccessful) {
                Logs.w("[Update] the provider answered HTTP ${response.code}")
                return@runCatching null
            }
            response.body?.string()
        }
    }.onFailure { Logs.w("[Update] the provider cannot be reached: " + it.readableMessage) }.getOrNull()

    /** The same address through Yandex Translate, whose answer holds the page as text. */
    private fun viaYandex(url: String): String? {
        // No resolver means no Yandex either: the warm-up that cannot connect only spends its timeout.
        if (!YandexTranslate.available()) {
            Logs.w("[Update] no DNS for Yandex either, the document is not asked through it")
            return null
        }
        // The session first, on this thread: the request below carries the cookies it sets.
        YandexTranslate.prepare()
        for (language in LANGUAGES) {
            val answer = runCatching { YandexTranslate.get(url, language) }.getOrElse {
                Logs.w("[Update] Yandex failed: " + it.readableMessage)
                return null
            }
            val text = answer.body?.let(YandexTranslate::extract)
            if (!text.isNullOrBlank()) return text
        }
        return null
    }

    /**
     * The document as the provider writes it, or null when the text is not one. A value that is empty, or not a string
     * at all, is left out: an address the provider has not filled in yet is not a place to download from.
     */
    fun parse(text: String): Release? {
        val start = text.indexOf('{')
        if (start < 0) return null
        val end = text.lastIndexOf('}')
        val body = if (end > start) text.substring(start, end + 1) else text.substring(start)
        val members = linkedMapOf<String, String>()
        val parsed = runCatching { org.json.JSONObject(body) }.getOrNull()
        if (parsed != null) {
            // Android's JSONObject keeps the members in the order the document lists them.
            for (key in parsed.keys()) {
                // A version written without quotes ("version": 1.2) arrives as a number.
                val value = when (val raw = parsed.opt(key)) {
                    is String -> raw
                    is Number -> raw.toString()
                    else -> continue
                }
                members[key] = value
            }
        } else {
            // A hand-written document can carry a bare number as the version ("version": 1.1.9), which strict JSON
            // refuses; the pairs are read as they stand, and the order is the document's.
            for (match in MEMBER.findAll(body)) {
                members[unescape(match.groupValues[1])] = unescape(match.groupValues[2].trim().trim('"'))
            }
        }
        if (members.isEmpty()) return null
        val version = members.entries.firstOrNull { entry -> VERSION_KEYS.any { entry.key.equals(it, true) } }
            ?.value?.trim().orEmpty()
        if (version.isEmpty()) return null
        val sources = members.entries
            .filterNot { entry -> VERSION_KEYS.any { entry.key.equals(it, true) } }
            .map { entry -> Source(entry.key.trim(), entry.value.trim()) }
            .filter { it.label.isNotEmpty() && it.url.isNotEmpty() }
        return Release(version, sources)
    }

    /**
     * A key or a value as the document means it: `\"`, `\\`, `\/`, `\b`, `\f`, `\n`, `\r`, `\t` and `\uXXXX` become the
     * characters they stand for, a surrogate pair being just two of the last kind in a row. An escape this reader does
     * not know is left exactly as it stands, backslash included: the document is hand-written, so a backslash there is
     * more likely a part of the text than a mistake to be silently dropped.
     */
    private fun unescape(value: String): String {
        if (!value.contains('\\')) return value
        val text = StringBuilder(value.length)
        var index = 0
        while (index < value.length) {
            val char = value[index]
            if (char != '\\' || index + 1 >= value.length) {
                text.append(char)
                index++
                continue
            }
            when (val escaped = value[index + 1]) {
                '"', '\\', '/' -> {
                    text.append(escaped)
                    index += 2
                }
                'b' -> {
                    text.append('\b')
                    index += 2
                }
                'f' -> {
                    text.append('\u000C')
                    index += 2
                }
                'n' -> {
                    text.append('\n')
                    index += 2
                }
                'r' -> {
                    text.append('\r')
                    index += 2
                }
                't' -> {
                    text.append('\t')
                    index += 2
                }
                'u' -> {
                    // Exactly four hex digits; anything else is not an escape and stays as it was written.
                    val end = index + 6
                    val hex = if (end <= value.length) value.substring(index + 2, end) else ""
                    val code = hex.takeIf { digits -> digits.all { digit -> isHexDigit(digit) } }?.toIntOrNull(16)
                    if (code != null) {
                        text.append(code.toChar())
                        index = end
                    } else {
                        text.append(char)
                        index++
                    }
                }
                else -> {
                    text.append(char)
                    index++
                }
            }
        }
        return text.toString()
    }

    private fun isHexDigit(char: Char) = char in '0'..'9' || char in 'a'..'f' || char in 'A'..'F'

    /**
     * Whether [candidate] names a newer build than [installed]: "1.10" is newer than "1.9", the parts compared as
     * numbers and the missing ones read as zero. A tag such as "v1.2.3" is read for its numbers.
     */
    fun isNewer(candidate: String, installed: String): Boolean {
        val left = versionParts(candidate)
        val right = versionParts(installed)
        for (index in 0 until maxOf(left.size, right.size)) {
            val candidatePart = left.getOrElse(index) { 0 }
            val installedPart = right.getOrElse(index) { 0 }
            if (candidatePart != installedPart) return candidatePart > installedPart
        }
        return false
    }

    private fun versionParts(value: String): List<Int> = value.substringBefore('-').split('.')
        .map { part -> part.filter { it.isDigit() }.toIntOrNull() ?: 0 }
}
