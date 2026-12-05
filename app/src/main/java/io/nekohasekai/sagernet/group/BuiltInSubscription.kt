package tkm.vitamin.vpn.group

import tkm.vitamin.vpn.R
import tkm.vitamin.vpn.aidl.ISubscriptionCallback
import tkm.vitamin.vpn.bg.CoreServiceClient
import tkm.vitamin.vpn.config.AppConfig
import tkm.vitamin.vpn.database.DataStore
import tkm.vitamin.vpn.database.GroupRepo
import tkm.vitamin.vpn.database.ProfileManager
import tkm.vitamin.vpn.database.SagerDatabase
import tkm.vitamin.vpn.ktx.Logs
import tkm.vitamin.vpn.ktx.app
import tkm.vitamin.vpn.outbound.types.AutoSelector
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The subscriptions that ship with the app, from [AppConfig.SUBSCRIPTION_URLS]. They are created on the first start
 * after activation and then behave like any other subscription: they are updated when the app's own settings say so
 * (the common period, or the one their server asks for), not on every start. The one in use is the only one updated
 * with the app.
 */
object BuiltInSubscription {

    private val running = AtomicBoolean(false)
    private val selectorLock = Mutex()

    /** The groups of the app's own subscriptions, created on first use; empty when there are none. */
    suspend fun ensure(): List<Long> = withContext(Dispatchers.IO) {
        val urls = AppConfig.SUBSCRIPTION_URLS.map { it.trim() }.filter { it.isNotEmpty() }
        if (urls.isEmpty()) return@withContext emptyList()
        // The app brings its own subscriptions: one that came with a restored backup or an older database goes with
        // its servers.
        for (group in GroupRepo.all()) {
            if (group.isSubscription && group.url.trim() !in urls) {
                Logs.i("[Subscription] removed a subscription that is not one of the built-in ones: ${group.displayName()}")
                GroupRepo.delete(group.id)
            }
        }
        val known = GroupRepo.all()
        val ids = urls.mapIndexedNotNull { index, url ->
            known.firstOrNull { it.url.trim() == url }?.id
                ?: SubscriptionClient.subscribeUrl(url, builtInName(index), true).takeIf { it > 0 }
        }
        if (ids.isEmpty()) return@withContext emptyList()
        if (GroupRepo.currentId() !in ids) GroupRepo.setCurrent(ids.first())
        ids
    }

    /** "Подписка" for the first of them and "Подписка 2"... for the rest: they all come from the same provider. */
    private fun builtInName(index: Int): String =
        app.getString(R.string.builtin_subscription_name) + if (index == 0) "" else " ${index + 1}"

    /** The group in use among [ids], or the first of them. */
    private suspend fun currentOf(ids: List<Long>): Long = withContext(Dispatchers.IO) {
        val current = GroupRepo.currentId()
        ids.firstOrNull { it == current } ?: ids.first()
    }

    /**
     * The start of the app: the subscription is created, downloaded when it has no servers yet or when its automatic
     * update is due, and its auto selector is put in place. "Update on open" is [tkm.vitamin.vpn.ui.SubscriptionStartup]'s.
     */
    suspend fun start() {
        val ids = ensure()
        if (ids.isEmpty()) return
        val id = currentOf(ids)
        val group = withContext(Dispatchers.IO) { GroupRepo.get(id) } ?: return
        if (!hasServers(id) || (!DataStore.subUpdateOnOpen && SubscriptionScheduler.isDue(group))) {
            refresh()
        } else {
            selectFirstProfile(id, ensureAutoSelector(id))
        }
        // Vitamin 1, 2, 3...: a list stored before the renaming, or one an interrupted update left behind, is named here.
        SubscriptionRenamer.rename(id)
    }

    /** Downloads and parses the subscription again; false when it is already being refreshed. */
    suspend fun refresh(): Boolean {
        if (!running.compareAndSet(false, true)) return false
        try {
            val ids = ensure()
            if (ids.isEmpty()) return false
            val id = currentOf(ids)
            val updated = refreshAndWait(id)
            // After the import, never before it: the import must not meet a selector it did not load.
            selectFirstProfile(id, ensureAutoSelector(id))
            return updated
        } finally {
            running.set(false)
        }
    }

    /** Whether the subscription holds servers; its own auto selector is not one. */
    private suspend fun hasServers(groupId: Long): Boolean = withContext(Dispatchers.IO) {
        SagerDatabase.proxyDao.getNamesByGroup(groupId).any { it.type != SubscriptionRefresh.AUTOSELECTOR }
    }

    /**
     * The :bg queue's update of [gid], awaited: the list is touched only after the import has finished. The queue
     * answers a registration with the state of what is already waiting, so the end of a refresh is the first idle
     * state after a busy one. False when the request failed or the queue stayed silent.
     */
    private suspend fun refreshAndWait(gid: Long): Boolean = withContext(Dispatchers.IO) {
        val done = CompletableDeferred<Unit>()
        val lock = Any()
        var busy = false
        val callback = object : ISubscriptionCallback.Stub() {
            override fun onState(id: Long, state: Int) = synchronized(lock) {
                if (id == gid) {
                    if (state == SubscriptionQueue.STATE_IDLE) {
                        if (busy) done.complete(Unit)
                    } else {
                        busy = true
                    }
                }
                Unit
            }
            override fun onReport(id: Long, title: String?, text: String?, popup: Boolean) = Unit
            override fun onError(id: Long, message: String?) = Unit
            override fun onReloadNeeded(id: Long) = Unit
        }
        try {
            withTimeout((DataStore.subRequestTimeoutSeconds * 2L + 120L) * 1000L) {
                CoreServiceClient.call { service ->
                    service.registerSubscriptionCallback(callback)
                    try {
                        service.refreshGroup(gid, false)
                        done.await()
                    } finally {
                        runCatching { service.unregisterSubscriptionCallback(callback) }
                    }
                }
            }
            true
        } catch (e: Exception) {
            Logs.w("The built-in subscription was not updated", e)
            false
        }
    }

    /**
     * The auto selector of the built-in subscription: it picks the fastest working server among the subscription's own
     * servers and leads the list. An update leaves it alone (SubscriptionRefresh keeps selectors out of its diff), a
     * kept sort keeps it first (GroupSort), and a user who deleted it gets it back with the next start. Its other
     * settings stay the user's to change. Returns its id.
     */
    private suspend fun ensureAutoSelector(groupId: Long): Long = selectorLock.withLock {
        withContext(Dispatchers.IO) {
            val rows = SagerDatabase.proxyDao.getNamesByGroup(groupId)
            val existing = rows.firstOrNull { it.type == SubscriptionRefresh.AUTOSELECTOR }
            val id = existing?.id ?: ProfileManager.addProfile(AutoSelector().apply {
                name = app.getString(R.string.action_auto_selector)
                gids = arrayListOf(groupId)
                // A test result is trusted for an hour; an older one is measured again.
                resultValidityMins = 60
            }, groupId).id
            if (existing == null) Logs.i("[Subscription] the auto selector was added to the built-in subscription")
            if (rows.firstOrNull()?.id != id) {
                val order = ProfileManager.memberIds(groupId).toMutableList()
                order.remove(id)
                order.add(0, id)
                ProfileManager.setOrder(groupId, order)
            }
            id
        }
    }

    /** Once the subscription has servers, the auto selector is the one to connect with unless another is selected. */
    private suspend fun selectFirstProfile(groupId: Long, selectorId: Long) = withContext(Dispatchers.IO) {
        if (ProfileManager.memberIds(groupId).none { it != selectorId }) {
            Logs.w("The built-in subscription has no servers yet")
            return@withContext
        }
        if (ProfileManager.getProfile(DataStore.selectedProxy) == null) DataStore.selectedProxy = selectorId
    }
}
