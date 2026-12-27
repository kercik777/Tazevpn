package tkm.vitamin.vpn.config

import tkm.vitamin.license.SecretStrings

/**
 * Everything an owner of the build has to set, in one place.
 *
 * After changing [PUBLIC_KEY_BASE64] (and the contacts, if any), run the "Build" workflow again.
 * The package name and the applicationId are in nb4a.properties (PACKAGE_NAME) and in the sources' package,
 * which scripts/port_rename.py rewrites.
 */
object AppConfig {

    /**
     * The online list of the links the app's subscription is made of: a version and the links themselves, all from
     * the same provider, each with an `enabled` flag and a `priority`. One search of the whole panel is one
     * subscription: its servers are the servers of all these links, so its settings hold for every one of them.
     *
     * The list is the only place the links come from: nothing is built into the app, so a link added, removed or
     * reordered there reaches every installation without a new build, and a build never carries a subscription of its
     * own. The fetched list is kept with its version (see [tkm.vitamin.vpn.group.SubscriptionLinks]).
     *
     * The document lives on GitHub Pages and is fetched directly first, then through Yandex Translate. If both routes
     * fail, SubscriptionLinks uses the pre-aggregated GitLab Raw feed as a single-source fallback for networks where
     * GitLab remains reachable (for example, the configured mirror for Turkmenistan).
     *
     * The address itself is kept as a secret: Base64 of the text XORed with a key of its own and cut into pieces (see
     * [SecretStrings]), so neither a `strings` of the APK nor a search through the sources shows it. This is not
     * secrecy from someone who reads the code — a client always carries what it needs to reach the list — only the
     * difference between an address lying in the open and one that has to be deliberately decoded.
     */
    val SUBSCRIPTION_LINKS_URL: String by lazy(LazyThreadSafetyMode.NONE) { secret(LINKS_SECRET) }

    /** The pre-aggregated GitLab feed, tried only after the link list and its Yandex fallback both fail. */
    val GITLAB_SUBSCRIPTION_URL: String by lazy(LazyThreadSafetyMode.NONE) { secret(GITLAB_SECRET) }

    /**
     * Where "Обновления" asks what the newest build is and where to get it: the provider's own document, a version and
     * one address per place the file lives (see [tkm.vitamin.vpn.update.AppUpdates]). It is asked directly first and
     * through Yandex Translate when that address does not answer. The GitLab mirror is the final fallback. Kept the same
     * way as the list's address ([SecretStrings]); an empty one hides the check, and the screen only shows the
     * installed version.
     */
    val UPDATE_JSON_URL: String by lazy(LazyThreadSafetyMode.NONE) { secret(UPDATE_SECRET) }

    /** GitLab mirror of the update metadata, used only after the primary document and Yandex fallback fail. */
    val UPDATE_URL_GITLAB: String by lazy(LazyThreadSafetyMode.NONE) { secret(UPDATE_GITLAB_SECRET) }

    /**
     * The address [name] stands for: its key and the pieces of its text, as the KeyGen screen «Секреты» wrote them.
     * An empty string when the block has no such entry or the pieces do not decode — a broken secret costs the app its
     * address, never its start.
     */
    private fun secret(name: String): String {
        val key = SECRET_KEYS[name] ?: return ""
        val parts = SECRET_PARTS[name] ?: return ""
        return SecretStrings.decode(key, *parts).orEmpty()
    }

    /** The names the app asks for: what the KeyGen screen offers as ready-made entries. */
    private const val LINKS_SECRET = "LINKS_URL"
    private const val UPDATE_SECRET = "UPDATE_URL"
    private const val GITLAB_SECRET = "GITLAB_SUBSCRIPTION_URL"
    private const val UPDATE_GITLAB_SECRET = "UPDATE_URL_GITLAB"

    // The block KeyGen writes: one entry per address, a random key of its own, the text cut into pieces. Replacing
    // these maps replaces every address the app carries, and nothing else has to change.
    private val SECRET_KEYS: Map<String, ByteArray> = mapOf(
        "LINKS_URL" to byteArrayOf(-54, -73, 28, 120, -98, 79, 59, -82, 63, -10, 105, -38, -25, -54, 93, -95),
        "UPDATE_URL" to byteArrayOf(27, -40, -25, -97, 31, 103, 104, 14, 40, 51, -66, 16, -78, -21, 17, 122),
        "GITLAB_SUBSCRIPTION_URL" to byteArrayOf(12, 80, -33, 7, -54, -127, -7, 5, 116, -47, 84, -96, 121, -124, -46, -109),
        "UPDATE_URL_GITLAB" to byteArrayOf(8, 60, -42, -86, 80, 30, 92, 9, 27, -70, 31, -70, -70, -27, -77, -108)
    )

    private val SECRET_PARTS: Map<String, Array<String>> = mapOf(
        "LINKS_URL" to arrayOf("osNoCO11FIFdl", "xCohqdklvOAMh", "/3O1PbXdgAtci", "pMs+s3ntX/SBV", "yFaRR7CUpTM="),
        "UPDATE_URL" to arrayOf("c6yT72xdRyFKU", "sdi04YoTSLvyf", "h2EwB7Sh3Xf52", "IfhR9sYCwahcM", "b1xWkHrBhH8="),
        "GITLAB_SUBSCRIPTION_URL" to arrayOf("ZCSrd7m71ioTuCDMGOb", "88GM98GWr+ItkGaI1zh", "j+s+FjJ7Rmoe6KPEP+", "N88X4rv0I33wdav21m", "gVuDqPD/S8vXgoqw=="),
        "UPDATE_URL_GITLAB" to arrayOf("YEii2iMkcyZ802vW24ed", "92dR+cgxZy5odsl+1Nu", "f0uZnS73LO3EvMCyVfN", "XUg9rzJxH52DFpc2R60", "3GVz5XX9XxZ+MAjcTI=")
    )

    /**
     * Public key of the KeyGen app: Base64 of the X.509 ECDSA P-256 key, exactly as KeyGen shows it
     * ("Скопировать публичный ключ"). Only keys signed by the matching private key are accepted.
     */
    const val PUBLIC_KEY_BASE64 =
        "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEagl0Q+HnDjYDgIThd7bEmin+WSwyI4nNatosSGpWI5ixHJsxfEW5o6QYv1AG6J1zv+GzvODMIn7ZLgeAdVhPUQ=="

    // The developer's contacts moved to DeveloperContacts.kt, next to this file: one class to edit, and both the
    // activation screen and "Связаться с разработчиком" read it.
}
