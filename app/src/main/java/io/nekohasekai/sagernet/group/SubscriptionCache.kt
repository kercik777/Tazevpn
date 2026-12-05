package tkm.vitamin.vpn.group

import tkm.vitamin.vpn.config.AppConfig
import tkm.vitamin.vpn.ktx.Logs
import tkm.vitamin.vpn.ktx.app
import java.io.File

/**
 * The last successful answer of a built-in subscription, kept in the app's files so that the servers stay
 * available when the subscription server cannot be reached. Only the app's own subscriptions are cached, each
 * in its own file.
 */
object SubscriptionCache {

    private fun file(url: String): File {
        val key = url.trim().hashCode().toUInt().toString(16)
        return File(app.filesDir, "subscription-cache-$key.bin")
    }

    private fun isBuiltIn(url: String) = AppConfig.isBuiltInSubscription(url)

    fun load(url: String): String? {
        if (!isBuiltIn(url)) return null
        val target = file(url)
        if (!target.isFile) return null
        return runCatching { target.readText(Charsets.UTF_8) }.getOrNull()?.takeIf { it.isNotBlank() }
    }

    fun save(url: String, body: String) {
        if (!isBuiltIn(url) || body.isBlank()) return
        runCatching {
            val target = file(url)
            val temp = File(target.parentFile, target.name + ".tmp")
            temp.writeText(body, Charsets.UTF_8)
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
        }.onFailure { Logs.w("Cannot save the subscription answer", it) }
    }
}
