package tkm.vitamin.vpn.config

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
     * The address itself is kept scrambled ([LINKS_URL_HEX]) and put together at runtime, so neither a `strings` of
     * the APK nor a search through the sources shows it. This is not secrecy from someone who reads the code - a
     * client always carries what it needs to reach the list - only the difference between an address lying in the
     * open and one that has to be deliberately decoded.
     */
    val SUBSCRIPTION_LINKS_URL: String by lazy(LazyThreadSafetyMode.NONE) { decodeLinksUrl() }

    /** The address above, XORed with [LINKS_KEY] and written as hexadecimal. */
    private const val LINKS_URL_HEX =
        "3e1d00111e5341022e08171912400b070b01780e1d15051c0c03250641081c435459551935061a07040e40473f0600"

    private const val LINKS_KEY = "Vitamin-Links-2026"

    private fun decodeLinksUrl(): String {
        val hex = LINKS_URL_HEX
        val text = StringBuilder(hex.length / 2)
        var index = 0
        while (index + 1 < hex.length) {
            val value = hex.substring(index, index + 2).toInt(16) xor LINKS_KEY[index / 2 % LINKS_KEY.length].code
            text.append(value.toChar())
            index += 2
        }
        return text.toString()
    }

    /**
     * Where "Обновления" asks what the newest build is and where to get it: the provider's own document, a version and
     * one address per place the file lives (see [tkm.vitamin.vpn.update.AppUpdates]). It is asked directly first and
     * through Yandex Translate when that address does not answer, the way the subscription's list is. An empty value
     * hides the check, and the screen only shows the installed version.
     */
    const val UPDATE_JSON_URL = "https://bayram9797.github.io/config/update.json"

    /**
     * Public key of the KeyGen app: Base64 of the X.509 ECDSA P-256 key, exactly as KeyGen shows it
     * ("Скопировать публичный ключ"). Only keys signed by the matching private key are accepted.
     */
    const val PUBLIC_KEY_BASE64 =
        "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEagl0Q+HnDjYDgIThd7bEmin+WSwyI4nNatosSGpWI5ixHJsxfEW5o6QYv1AG6J1zv+GzvODMIn7ZLgeAdVhPUQ=="

    // The developer's contacts moved to DeveloperContacts.kt, next to this file: one class to edit, and both the
    // activation screen and "Связаться с разработчиком" read it.
}
