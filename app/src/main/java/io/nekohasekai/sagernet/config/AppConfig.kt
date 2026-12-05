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
     * The links the app's subscription is made of, all from the same provider. One search of the whole panel is one
     * subscription: its servers are the servers of all these links, so its settings hold for every one of them.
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

    /** The link the app's single subscription is known by; the rest of [SUBSCRIPTION_URLS] are its other links. */
    val SUBSCRIPTION_URL get() = SUBSCRIPTION_URLS.first()

    /** Whether [url] is one of the links the app's subscription is made of. */
    fun isAppSubscriptionUrl(url: String?): Boolean {
        val trimmed = url?.trim().orEmpty()
        return trimmed.isNotEmpty() && SUBSCRIPTION_URLS.any { it == trimmed }
    }

    /**
     * The subscription the app creates: every other subscription URL is refused, wherever it comes from. The rest of
     * the links are only fetched into it, so the app always shows one subscription.
     */
    fun isBuiltInSubscription(url: String?): Boolean {
        val trimmed = url?.trim().orEmpty()
        return trimmed.isNotEmpty() && trimmed == SUBSCRIPTION_URL.trim()
    }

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
