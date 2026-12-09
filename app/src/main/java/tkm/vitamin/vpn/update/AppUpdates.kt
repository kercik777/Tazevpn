package tkm.vitamin.vpn.update

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Request
import tkm.vitamin.vpn.R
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
 * The document is asked for the way the subscription's list is: its own address first, then Yandex Translate, which
 * fetches the page from its own network. The keys are what the screen shows, so a provider who renames a place, or adds
 * one this build never heard of, is followed without a new build; a key with an empty value is left out entirely.
 *
 * What says "there is a newer build" is either form of the document, and the app reads its own side by itself:
 *
 * - `version`: compared with the version the installed APK carries ([android.content.pm.PackageInfo.versionName]);
 * - `updated`: the moment the build was published, compared with the moment this phone installed its copy. The owner
 *   of the build then edits one file per release and never keeps a version number in two places.
 *
 * ```json
 * { "updated": "2026-12-15T10:30:00Z", "Через Яндекс": "https://...", "Через Mailru": "", "Через GitHub": "https://..." }
 * ```
 */
object AppUpdates {

    /** One place the new build can be downloaded from; [label] is the document's key, as the provider wrote it. */
    class Source(@JvmField val label: String, @JvmField val url: String)

    /**
     * What the document offers: the version it names (null when it names only a date), the moment it was published
     * (0 when it names no date) and the places the build can be taken from, in the document's own order.
     */
    class Release(
        @JvmField val version: String?,
        @JvmField val updatedAt: Long,
        @JvmField val sources: List<Source>,
    )

    /** How the answer came, for the log; [release] is null when neither road had a document. */
    class Answer(@JvmField val release: Release?, @JvmField val throughYandex: Boolean, @JvmField val error: String?)

    /** A few hundred bytes cannot need more; a blocked host would otherwise sit here for half a minute. */
    private const val TIMEOUT_SECONDS = 8L

    /** Yandex translates to Russian by default; the pair only names the page it renders. */
    private val LANGUAGES = listOf("en-ru", "en-en")

    /** The key that carries the version itself, which the provider may write in either language. */
    private val VERSION_KEYS = listOf("version", "версия")

    /** The key that carries the moment the build was published, for a document that keeps no version at all. */
    private val DATE_KEYS = listOf("updated", "обновлено", "date", "дата")

    /** How a published moment is written: an ISO stamp with or without seconds, a date and time, or a bare date. */
    private val DATE_PATTERNS = listOf(
        "yyyy-MM-dd'T'HH:mm:ss.SSS'Z'",
        "yyyy-MM-dd'T'HH:mm:ss'Z'",
        "yyyy-MM-dd'T'HH:mm:ss",
        "yyyy-MM-dd HH:mm:ss",
        "yyyy-MM-dd HH:mm",
        "yyyy-MM-dd",
    )

    /** `"key": "value"` as a hand-written document has it, the value quoted or a bare token like a version number. */
    private val MEMBER = Regex("\"((?:[^\"\\\\]|\\\\.)*)\"\\s*:\\s*(\"(?:[^\"\\\\]|\\\\.)*\"|[^,}\\s]+)")

    /** Asks the document from [url]: the provider's own address first, then Yandex Translate. Blocking: IO thread. */
    suspend fun fetch(url: String): Answer = withContext(Dispatchers.IO) {
        val address = url.trim()
        if (address.isEmpty()) return@withContext Answer(null, false, "")
        val direct = direct(address)
        if (direct != null) {
            val release = parse(direct)
            if (release != null) {
                Logs.i("[Update] the provider answered: " + describe(release))
                return@withContext Answer(release, false, null)
            }
            Logs.w("[Update] the provider's answer is not an update document")
        }
        val translated = viaYandex(address)
        if (translated != null) {
            val release = parse(translated)
            if (release != null) {
                Logs.i("[Update] the document came through Yandex: " + describe(release))
                return@withContext Answer(release, true, null)
            }
            Logs.w("[Update] Yandex's answer is not an update document")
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
        fun valueOf(keys: List<String>) = members.entries
            .firstOrNull { entry -> keys.any { entry.key.equals(it, true) } }
            ?.value?.trim().orEmpty()
        val version = valueOf(VERSION_KEYS).takeIf { it.isNotEmpty() }
        val updatedAt = parseDate(valueOf(DATE_KEYS))
        if (version == null && updatedAt <= 0L) return null
        val sources = members.entries
            .filterNot { entry -> VERSION_KEYS.any { entry.key.equals(it, true) } }
            .filterNot { entry -> DATE_KEYS.any { entry.key.equals(it, true) } }
            .map { entry -> Source(entry.key.trim(), entry.value.trim()) }
            .filter { it.label.isNotEmpty() && it.url.isNotEmpty() }
        return Release(version, updatedAt, sources)
    }

    /** A moment as the document writes it, in milliseconds; 0 when the text is not a moment this build reads. */
    private fun parseDate(value: String): Long {
        if (value.isBlank()) return 0L
        val text = value.trim()
        for (pattern in DATE_PATTERNS) {
            val format = java.text.SimpleDateFormat(pattern, java.util.Locale.US)
            // A bare date is taken as midnight UTC, and nothing is guessed around it.
            format.isLenient = false
            format.timeZone = java.util.TimeZone.getTimeZone("UTC")
            val moment = runCatching { format.parse(text) }.getOrNull() ?: continue
            return moment.time
        }
        return 0L
    }

    /** `dd.MM.yyyy` as this phone writes dates, for a document that names a moment instead of a version. */
    fun dateLabel(millis: Long): String =
        if (millis <= 0L) "" else java.text.SimpleDateFormat("dd.MM.yyyy", java.util.Locale.getDefault()).format(java.util.Date(millis))

    /** One line for the log: what the document offered, in whichever form it offered it. */
    private fun describe(release: Release): String {
        val what = release.version?.let { "version $it" } ?: "the build of ${dateLabel(release.updatedAt)}"
        return "$what, ${release.sources.size} places to get it"
    }

    /** `\"`, `\/`, `\\` and `\uXXXX` as the characters they stand for. */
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
                'u' -> {
                    val hex = value.substring(index + 2, (index + 6).coerceAtMost(value.length))
                    val code = hex.toIntOrNull(16)
                    if (code != null && hex.length == 4) {
                        text.append(code.toChar())
                        index += 6
                    } else {
                        text.append(escaped)
                        index += 2
                    }
                }
                'n' -> { text.append('\n'); index += 2 }
                't' -> { text.append('\t'); index += 2 }
                'r' -> { text.append('\r'); index += 2 }
                else -> { text.append(escaped); index += 2 }
            }
        }
        return text.toString()
    }

    /**
     * Whether the document offers a build newer than the one this phone runs: a named version is compared with
     * [installedVersion], and a document that names only a moment is compared with [installedAtMillis], the moment the
     * package was installed. Neither one present means there is nothing to offer.
     */
    fun isNewer(release: Release, installedVersion: String, installedAtMillis: Long): Boolean {
        val version = release.version
        return when {
            !version.isNullOrBlank() -> isNewer(version, installedVersion)
            release.updatedAt > 0L -> installedAtMillis <= 0L || release.updatedAt > installedAtMillis
            else -> false
        }
    }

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
