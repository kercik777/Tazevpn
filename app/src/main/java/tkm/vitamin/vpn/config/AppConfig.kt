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
     * The document lives on GitHub Pages, which the phone reaches directly and Yandex Translate can open too; the
     * Cloudflare host it was on before is closed in Russia for both of them.
     *
     * The address itself is kept as a secret: Base64 of the text XORed with a key of its own and cut into pieces (see
     * [SecretStrings]), so neither a `strings` of the APK nor a search through the sources shows it. This is not
     * secrecy from someone who reads the code — a client always carries what it needs to reach the list — only the
     * difference between an address lying in the open and one that has to be deliberately decoded.
     */
    val SUBSCRIPTION_LINKS_URL: String by lazy(LazyThreadSafetyMode.NONE) { secret(LINKS_SECRET) }

    /**
     * Where "Обновления" asks what the newest build is and where to get it: the provider's own document, a version and
     * one address per place the file lives (see [tkm.vitamin.vpn.update.AppUpdates]). It is asked directly first and
     * through Yandex Translate when that address does not answer, the way the subscription's list is. Kept the same
     * way as the list's address ([SecretStrings]); an empty one hides the check, and the screen only shows the
     * installed version.
     */
    val UPDATE_JSON_URL: String by lazy(LazyThreadSafetyMode.NONE) { secret(UPDATE_SECRET) }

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

    // The block KeyGen writes: one entry per address, a random key of its own, the text cut into pieces. Replacing
    // these two maps replaces every address the app carries, and nothing else has to change.
    private val SECRET_KEYS: Map<String, ByteArray> = mapOf(
        "LINKS_URL" to byteArrayOf(17, 80, 36, -82, 5, 67, 14, -93, 126, 43, -124, 75, -57, 78, 22, -69),
        "UPDATE_URL" to byteArrayOf(83, 103, -10, 104, -64, 27, -58, 18, -51, 52, -19, 69, 41, -52, -1, 74)
    )

    private val SECRET_PARTS: Map<String, Array<String>> = mapOf(
        "LINKS_URL" to arrayOf("eSRQ3nZ5IYwcS", "v05piMvjChnCs", "lsN2bWHAXtJOg", "tedV3OUOBZixg", "xRdMqiG0IXg="),
        "UPDATE_URL" to arrayOf("OxOCGLMh6T2vV", "ZQ3SKHGfWpQ2A", "+pb65nrxqEKga", "vkCQ1DpFHtWui", "c7lRwy9ao5E=")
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
