package tkm.vitamin.vpn.ui

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.repeatOnLifecycle
import tkm.vitamin.vpn.bg.test.TestSpec
import tkm.vitamin.vpn.database.DataStore
import tkm.vitamin.vpn.database.GroupRepo
import tkm.vitamin.vpn.database.GroupSort
import tkm.vitamin.vpn.database.GroupSortAction
import tkm.vitamin.vpn.database.GroupSortMethod
import tkm.vitamin.vpn.database.ProfileManager
import tkm.vitamin.vpn.database.ProxyGroup
import tkm.vitamin.vpn.database.ServerSortRule
import tkm.vitamin.vpn.ktx.Logs
import tkm.vitamin.vpn.ktx.app
import tkm.vitamin.vpn.ui.test.TestSessionClient
import tkm.vitamin.vpn.utils.ForeignVpn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Retain in-flight startup actions across rotation; connect through the currently resumed activity. */
internal object SubscriptionStartup {
    fun run(activity: MainActivity) {
        val coordinator = ViewModelProvider(activity)[SubscriptionStartupViewModel::class.java]
        coordinator.start()
        activity.lifecycleScope.launch {
            activity.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                coordinator.pendingConnection.collect { id ->
                    if (id <= 0) return@collect
                    coordinator.consumeConnection()
                    if (!DataStore.serviceState.canStop) {
                        DataStore.selectedProxy = id
                        activity.toggleService()
                    }
                }
            }
        }
    }
}

class SubscriptionStartupViewModel : ViewModel() {
    val pendingConnection = MutableStateFlow(0L)
    private var started = false

    fun consumeConnection() { pendingConnection.value = 0L }

    fun start() {
        if (started) return
        started = true
        if (!DataStore.subUpdateOnOpen && !DataStore.subPingOnOpen && !DataStore.subConnectOnOpen) return
        viewModelScope.launch {
            try {
                val groups = withContext(Dispatchers.IO) {
                    // The subscription in use alone: the app brings several, and updating or testing them all on
                    // every start would spend the network on lists nothing is connecting through.
                    val current = GroupRepo.currentId()
                    GroupRepo.all().filter { it.isSubscription && !it.archive && it.id == current }
                }
                // The subscription itself is not refreshed here: BuiltInSubscription.start() decides that from the
                // period in the settings, so opening the app never overrides it. Only the ping and the connection
                // below act on the "on open" switches.
                // Opening the app must not displace an external VPN with an automatic measurement session.
                val foreignVpnActive = ForeignVpn.active(app)
                if (DataStore.subPingOnOpen && !foreignVpnActive && !TestSessionClient.state.value.running) {
                    val ids = withContext(Dispatchers.IO) { groups.flatMap { ProfileManager.memberIds(it.id) } }
                    if (ids.isNotEmpty() && TestSessionClient.start(TestSpec(TestSpec.KIND_URL, ids.toLongArray()))) {
                        val result = TestSessionClient.state.first { !it.running }
                        if (!result.cancelled) withContext(Dispatchers.IO) {
                            for (group in groups) {
                                if (GroupRepo.get(group.id)?.subOptions?.effectiveSortRule == ServerSortRule.PING)
                                    GroupSort.sortProfiles(group.id, GroupSortAction(GroupSortMethod.BY_LATENCY))
                            }
                        }
                    }
                }
                // Do not take Android's single VPN slot automatically on app launch; connecting remains a user action.
                if (DataStore.subConnectOnOpen && !foreignVpnActive && !DataStore.serviceState.canStop) {
                    val target = withContext(Dispatchers.IO) {
                        val requested = if (DataStore.subConnectTarget == "last") DataStore.currentProfile else DataStore.selectedProxy
                        ProfileManager.getProfile(requested) ?: ProfileManager.getProfile(DataStore.selectedProxy)
                    }
                    if (target != null && !DataStore.serviceState.canStop) {
                        pendingConnection.value = target.id
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logs.w("Subscription startup failed", e)
            }
        }
    }
}
