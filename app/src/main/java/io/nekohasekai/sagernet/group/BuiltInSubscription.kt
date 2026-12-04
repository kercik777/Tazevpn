package tkm.vitamin.vpn.group

import tkm.vitamin.vpn.R
import tkm.vitamin.vpn.config.AppConfig
import tkm.vitamin.vpn.database.DataStore
import tkm.vitamin.vpn.database.GroupRepo
import tkm.vitamin.vpn.database.ProfileManager
import tkm.vitamin.vpn.ktx.Logs
import tkm.vitamin.vpn.ktx.app
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The subscription that ships with the app, from [AppConfig.SUBSCRIPTION_URL]. It is created on the first start
 * after activation and downloaded at start and on "Обновить".
 */
object BuiltInSubscription {

    private val running = AtomicBoolean(false)

    /** The group of the built-in subscription, created on first use; 0 when there is none. */
    suspend fun ensure(): Long = withContext(Dispatchers.IO) {
        val url = AppConfig.SUBSCRIPTION_URL.trim()
        if (url.isEmpty()) return@withContext 0L
        // It is the only subscription: one that came with a restored backup or an older database goes with its servers.
        for (group in GroupRepo.all()) {
            if (group.isSubscription && group.url.trim() != url) {
                Logs.i("[Subscription] removed a subscription that is not the built-in one: ${group.displayName()}")
                GroupRepo.delete(group.id)
            }
        }
        GroupRepo.all().firstOrNull { it.url.trim() == url }?.let { return@withContext it.id }
        val id = SubscriptionClient.subscribeUrl(url, app.getString(R.string.builtin_subscription_name), true)
        if (id > 0) GroupRepo.setCurrent(id)
        id
    }

    /** Downloads and parses the subscription again; false when it is already being refreshed. */
    suspend fun refresh(): Boolean {
        if (!running.compareAndSet(false, true)) return false
        try {
            return withContext(Dispatchers.IO) {
                val id = ensure()
                if (id <= 0) return@withContext false
                val sent = runCatching { SubscriptionClient.refreshGroup(id, false) }.isSuccess
                selectFirstProfile(id)
                sent
            }
        } finally {
            running.set(false)
        }
    }

    /** The import runs in the background; once it has servers, one of them is selected if none is. */
    private suspend fun selectFirstProfile(groupId: Long) {
        repeat(180) {
            val members = ProfileManager.memberIds(groupId)
            if (members.isNotEmpty()) {
                if (ProfileManager.getProfile(DataStore.selectedProxy) == null) {
                    DataStore.selectedProxy = members.first()
                }
                return
            }
            delay(500)
        }
        Logs.w("The built-in subscription has no servers yet")
    }
}
