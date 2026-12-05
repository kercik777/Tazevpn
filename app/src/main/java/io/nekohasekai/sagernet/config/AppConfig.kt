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
     * The list replaces [SUBSCRIPTION_URLS] once it is fetched, so a link added, removed or reordered there reaches
     * the app without a new build. A version the app already has is used as it is.
     */
    const val SUBSCRIPTION_LINKS_URL = "https://config-6nr.pages.dev/config.json"

    /**
     * The links the build carries, used until [SUBSCRIPTION_LINKS_URL] answers and whenever it cannot be reached. The
     * order is the order of the list: the first link is the one the subscription is known by.
     */
    val SUBSCRIPTION_URLS = listOf(
        "https://pozor.bond/sub/ry2627uz9cp7",
        "https://pozor.bond/sub/h29399r90wnq",
        "https://pozor.bond/sub/utcwry9vug6k",
        "https://pozor.bond/sub/fdxvhj7zoh",
        "https://pozor.bond/sub/5qsbui9cf4",
        "https://pozor.bond/sub/6i9dnv37cudz",
        "https://pozor.bond/sub/vzal49dpeu1f",
    )

    /**
     * Where "Обновления" looks for a newer version: the latest release of the public repository, as GitHub's API
     * describes it. An empty value hides the check, and the screen only shows the installed version.
     */
    const val UPDATE_RELEASES_URL = "https://api.github.com/repos/kercik777/Tazevpn/releases/latest"

    /**
     * Public key of the KeyGen app: Base64 of the X.509 ECDSA P-256 key, exactly as KeyGen shows it
     * ("Скопировать публичный ключ"). Only keys signed by the matching private key are accepted.
     */
    const val PUBLIC_KEY_BASE64 =
        "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEagl0Q+HnDjYDgIThd7bEmin+WSwyI4nNatosSGpWI5ixHJsxfEW5o6QYv1AG6J1zv+GzvODMIn7ZLgeAdVhPUQ=="

    // Developer contacts shown on the activation screen. An empty value hides its button.
    /** e.g. "https://t.me/username" */
    const val TELEGRAM_URL = ""
    /** e.g. "https://imo.im/username" */
    const val IMO_URL = ""
    /** e.g. "https://wa.me/79991234567" */
    const val WHATSAPP_URL = ""
    /** e.g. "dev@example.com" */
    const val EMAIL = ""
}
