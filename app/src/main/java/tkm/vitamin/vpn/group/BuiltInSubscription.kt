package tkm.vitamin.vpn.group

import tkm.vitamin.vpn.R
import tkm.vitamin.vpn.aidl.ISubscriptionCallback
import tkm.vitamin.vpn.bg.CoreServiceClient
import tkm.vitamin.vpn.bg.autoselector.AutoSelectorProfiles
import tkm.vitamin.vpn.database.DataStore
import tkm.vitamin.vpn.database.GroupRepo
import tkm.vitamin.vpn.database.ProfileManager
import tkm.vitamin.vpn.database.SagerDatabase
import tkm.vitamin.vpn.ktx.Logs
import tkm.vitamin.vpn.ktx.app
import tkm.vitamin.vpn.outbound.types.AutoSelector
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The subscription the app keeps: the provider's, not one of the build's own. It is one subscription, created on the
 * first start after activation as soon as the provider's list of links is known, and
 * it carries the servers of every link the provider publishes ([SubscriptionLinks]): the screen and the settings show
 * one subscription, while its list is the list of them all. It is updated when the app's own settings say so (the
 * common period, or the one its server asks for), not on every start.
 */
object BuiltInSubscription {

    private val running = AtomicBoolean(false)
    private val selectorLock = Mutex()

    /** Whether the subscription could not be brought in at all: the screen says so instead of waiting forever. */
    private val failedState = MutableStateFlow(false)
    val failed: StateFlow<Boolean> = failedState.asStateFlow()

    /** The links the last update merged; a link added since is merged at the next start rather than at the next period. */
    private const val KEY_LINKS = "builtinSubscriptionLinks"

    /** When the built-in subscription last came in, in epoch seconds. */
    private const val KEY_LAST_REFRESH = "builtin_last_refresh"
    /**
     * Whether the last [ensure] moved the subscription to a link the list names first now: the provider has replaced
     * the links, so the servers the app holds were taken from links that may be gone. Read by [start] to fetch at once
     * instead of waiting for the period - a person whose provider has just moved is not asked to sit on dead servers.
     */
    @Volatile
    private var movedToNewLink = false

    /** Set once the shipped selector defaults were applied to a selector made by an earlier version. */
    private const val KEY_SELECTOR_DEFAULTS = "builtin_selector_defaults_v2"
    /** Set once a selector made before the per-connection default was switched to it. */
    private const val KEY_SELECTOR_BALANCE_MODE = "builtin_selector_balance_mode_v1"

    private fun linksSignature(): String = SubscriptionLinks.current().joinToString("\n")

    /**
     * The group of the app's subscription, created on first use; 0 when there is none. The group is known by the first
     * link of the list, so a list that puts another link first moves it there instead of starting again: the settings
     * it holds are the user's.
     */
    suspend fun ensure(): Long = withContext(Dispatchers.IO) {
        val links = SubscriptionLinks.current()
        val url = links.firstOrNull().orEmpty()
        if (url.isEmpty()) return@withContext 0L
        // One subscription only: it is made of every link of the list, so a second subscription - one from a restored
        // backup, an older database or an earlier build that made one per link - goes with its servers.
        val subscriptions = GroupRepo.all().filter { it.isSubscription }
        val own = subscriptions.firstOrNull { it.url.trim() == url }
            ?: subscriptions.firstOrNull { it.url.trim() in links }
            // A group left by a link the list no longer has is still the app's own subscription: the app takes no
            // other subscriptions, so the one it finds is the one it made.
            ?: subscriptions.singleOrNull()
        for (group in subscriptions) {
            if (group === own) continue
            Logs.i("[Subscription] removed a subscription that is not the app's own: ${group.displayName()}")
            GroupRepo.delete(group.id)
        }
        if (own != null) {
            if (own.url.trim() != url) {
                Logs.i("[Subscription] the list starts with another link, the subscription follows it")
                own.url = url
                GroupRepo.save(own)
                movedToNewLink = true
            }
            return@withContext own.id
        }
        val id = SubscriptionClient.subscribeUrl(url, app.getString(R.string.builtin_subscription_name), true)
        if (id > 0) GroupRepo.setCurrent(id)
        id
    }

    /**
     * The start of the app: the subscription is created, downloaded when it has no servers yet or when its automatic
     * update is due, and its auto selector is put in place. "Update on open" is [tkm.vitamin.vpn.ui.SubscriptionStartup]'s.
     */
    suspend fun start(force: Boolean = false) {
        failedState.value = false
        movedToNewLink = false
        try {
            // The group as the last known list makes it, so that the screen has its subscription at once...
            ensure()
            // ...and then the list itself: it decides which links the subscription is made of, and a group that is known
            // by another link now follows it. The app is on the screen here, so a Yandex challenge may be put to the user.
            SubscriptionLinks.refresh(force = force, interactive = true)
            val id = ensure()
            if (id <= 0) {
                Logs.w("[Subscription] there is no subscription yet: no list of links has been fetched")
                failedState.value = true
                return
            }
            val group = withContext(Dispatchers.IO) { GroupRepo.get(id) }
            if (group == null) {
                failedState.value = true
                return
            }
            // The period from the settings is the only reason to fetch again: opening the app does not override it, and
            // neither does a link list that merely looks different - the merge waits for the period like everything else.
            // A subscription without servers is fetched at once, and with no period at all the "update on open" switch
            // is the gate.
            val interval = SubscriptionScheduler.interval(group)
            // The row's own stamp, plus a second one in the cache in case the row was rewritten by an older build.
            val last = maxOf(group.subLastUpdate, DataStore.profileCacheStore.getLong(KEY_LAST_REFRESH, 0L))
            val due = if (interval > 0L) last <= 0L || System.currentTimeMillis() / 1000 - last >= interval
            else DataStore.subUpdateOnOpen
            // A subscription that has just moved to another link is fetched at once: its servers came from the links the
            // provider has replaced, and the period was counted for those.
            if (!hasServers(id) || due || movedToNewLink) {
                refresh()
            } else {
                val selectorId = ensureAutoSelector(id)
                applySelectorDefaults(selectorId)
                applySelectorBalanceMode(selectorId)
                selectFirstProfile(id, selectorId)
            }
            // Vitamin 1, 2, 3...: a list stored before the renaming, or one an interrupted update left behind, is named here.
            SubscriptionRenamer.rename(id)
            // A subscription without servers is one that did not come in; the screen offers another try.
            failedState.value = !hasServers(id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logs.w("[Subscription] the first update failed", e)
            failedState.value = true
        }
    }

    /** Downloads and parses the subscription again; false when it is already being refreshed. */
    suspend fun refresh(): Boolean {
        if (!running.compareAndSet(false, true)) return false
        try {
            val id = ensure()
            if (id <= 0) {
                failedState.value = true
                return false
            }
            val updated = refreshAndWait(id)
            if (updated) {
                // The links of the list are all in it now, and the period counts from this fetch.
                DataStore.profileCacheStore.putString(KEY_LINKS, linksSignature())
                DataStore.profileCacheStore.putLong(KEY_LAST_REFRESH, System.currentTimeMillis() / 1000)
            }
            // After the import, never before it: the import must not meet a selector it did not load.
            val selectorId = ensureAutoSelector(id)
            applySelectorDefaults(selectorId)
            applySelectorBalanceMode(selectorId)
            selectFirstProfile(id, selectorId)
            failedState.value = !hasServers(id)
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

    /**
     * A selector an earlier version made still carries that version's numbers: three ready profiles, watched every
     * 15 s. The app ships six and 5 s now, and a stored value never picks a new default up by itself, so the old
     * pair is replaced once. Anything the user tuned to another value is left alone.
     */
    private suspend fun applySelectorDefaults(selectorId: Long) = withContext(Dispatchers.IO) {
        val store = DataStore.profileCacheStore
        if (store.getBoolean(KEY_SELECTOR_DEFAULTS, false)) return@withContext
        val selector = AutoSelectorProfiles.load(selectorId)
        if (selector != null) {
            var changed = false
            if (selector.expected == 3) { selector.expected = 6; changed = true }
            if (selector.watchIntervalSec == 15) { selector.watchIntervalSec = 5; changed = true }
            if (changed) AutoSelectorProfiles.save(selectorId, selector)
        }
        store.putBoolean(KEY_SELECTOR_DEFAULTS, true)
    }

    /**
     * The balancer spreads per connection now: "rotate on a timer" pins whole sessions to one server, which is the
     * opposite of what the switch beside it promises. A selector made by an earlier version has "rotate" stored, and a
     * stored value never picks a new default up by itself, so it is switched once. From then on the mode is the user's.
     */
    private suspend fun applySelectorBalanceMode(selectorId: Long) = withContext(Dispatchers.IO) {
        val store = DataStore.profileCacheStore
        if (store.getBoolean(KEY_SELECTOR_BALANCE_MODE, false)) return@withContext
        val selector = AutoSelectorProfiles.load(selectorId)
        if (selector != null && selector.balanceMode != "connection") {
            selector.balanceMode = "connection"
            AutoSelectorProfiles.save(selectorId, selector)
            Logs.i("[Subscription] the auto selector now spreads per connection")
        }
        store.putBoolean(KEY_SELECTOR_BALANCE_MODE, true)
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
