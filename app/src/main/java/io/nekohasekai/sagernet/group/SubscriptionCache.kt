package tkm.vitamin.vpn.group

import tkm.vitamin.vpn.config.AppConfig
import tkm.vitamin.vpn.ktx.Logs
import tkm.vitamin.vpn.ktx.app
import java.io.File

/**
 * The last successful answer of the built-in subscription, kept in the app's files so that the servers stay
 * available when the subscription server cannot be reached. Only [AppConfig.SUBSCRIPTION_URL] is cached.
 */
object SubscriptionCache {

    private val file: File get() = File(app.filesDir, "subscription-cache.bin")

    private fun isBuiltIn(url: String) =
        AppConfig.SUBSCRIPTION_URL.isNotBlank() && url.trim() == AppConfig.SUBSCRIPTION_URL.trim()

    fun load(url: String): String? {
        if (!isBuiltIn(url) || !file.isFile) return null
        return runCatching { file.readText(Charsets.UTF_8) }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    fun save(url: String, body: String) {
        if (!isBuiltIn(url) || body.isBlank()) return
        runCatching {
            val target = file
            val temp = File(target.parentFile, target.name + ".tmp")
            temp.writeText(body, Charsets.UTF_8)
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
        }.onFailure { Logs.w("Cannot save the subscription answer", it) }
    }
}
