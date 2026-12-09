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
    val SUBSCRIPTION_LINKS_URL: String by lazy(LazyThreadSafetyMode.NONE) {
        // A block that does not decode leaves no address rather than a crash: the app still opens, with no servers.
        SecretStrings.decode(LINKS_URL_KEY, LINKS_URL_P1, LINKS_URL_P2, LINKS_URL_P3, LINKS_URL_P4).orEmpty()
    }

    // Base64(XOR(адрес, ключ)), разрезанное на четыре части: ни один литерал APK не держит адрес целиком.
    // Блок целиком выдаёт экран «Секреты» в KeyGen — его и вставлять сюда, вместе с ключом.
    private val LINKS_URL_KEY = byteArrayOf(-42, -114, -39, -124, 77, -38, 87, -89, 84, 91, -9, -34, -12, -126, -25, 51)
    private const val LINKS_URL_P1 = "vvqt9D7geIg2Oo6s"
    private const val LINKS_URL_P2 = "le/eBO+59+Mkrj/S"
    private const val LINKS_URL_P3 = "NnWesdvhiF2w576r"
    private const val LINKS_URL_P4 = "LrU5wT082bSH7Yk="

    /**
     * Where "Обновления" asks what the newest build is and where to get it: the provider's own document, a version and
     * one address per place the file lives (see [tkm.vitamin.vpn.update.AppUpdates]). It is asked directly first and
     * through Yandex Translate when that address does not answer, the way the subscription's list is. Kept the same
     * way as the list's address ([SecretStrings]); an empty one hides the check, and the screen only shows the
     * installed version.
     */
    val UPDATE_JSON_URL: String by lazy(LazyThreadSafetyMode.NONE) {
        SecretStrings.decode(UPDATE_URL_KEY, UPDATE_URL_P1, UPDATE_URL_P2, UPDATE_URL_P3, UPDATE_URL_P4).orEmpty()
    }

    // Тот же способ, свой ключ: см. LINKS_URL_KEY выше.
    private val UPDATE_URL_KEY = byteArrayOf(-35, -86, -103, -97, -50, 11, -4, -92, -124, -34, 121, -75, -124, 9, 21, -18)
    private const val UPDATE_URL_P1 = "td7t770x04vmvwDH"
    private const val UPDATE_URL_P2 = "5WQs2eSdt/inf5TR"
    private const val UPDATE_URL_P3 = "5vAQ2qtqeoC7w/6w"
    private const val UPDATE_URL_P4 = "u3uYxfC7V9/3Zns="

    /**
     * Public key of the KeyGen app: Base64 of the X.509 ECDSA P-256 key, exactly as KeyGen shows it
     * ("Скопировать публичный ключ"). Only keys signed by the matching private key are accepted.
     */
    const val PUBLIC_KEY_BASE64 =
        "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEagl0Q+HnDjYDgIThd7bEmin+WSwyI4nNatosSGpWI5ixHJsxfEW5o6QYv1AG6J1zv+GzvODMIn7ZLgeAdVhPUQ=="

    // The developer's contacts moved to DeveloperContacts.kt, next to this file: one class to edit, and both the
    // activation screen and "Связаться с разработчиком" read it.
}
