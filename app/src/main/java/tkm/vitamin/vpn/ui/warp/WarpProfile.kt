package tkm.vitamin.vpn.ui.warp

import android.content.Context
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import tkm.vitamin.vpn.R
import tkm.vitamin.vpn.database.DataStore
import tkm.vitamin.vpn.database.GroupRepo
import tkm.vitamin.vpn.database.ProfileManager
import tkm.vitamin.vpn.database.ProxyEntity
import tkm.vitamin.vpn.database.SagerDatabase
import tkm.vitamin.vpn.ktx.Logs
import tkm.vitamin.vpn.outbound.types.WireGuard
import tkm.vitamin.vpn.outbound.types.WireGuardPeer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Callable

/**
 * The WARP server the app keeps in the list: a plain WireGuard profile built from the identity the WARP settings
 * hold, named "WARP", listed right after the auto selectors, and out of reach of everything a subscription does to
 * its own servers — the diff and the clearing of an update, the renaming by position, the sorting, the "remove
 * unavailable" and the invalid / duplicate filters. Its own ⋮ menu regenerates, edits and deletes it.
 *
 * It connects straight to Cloudflare with no server of the subscription underneath, which is what makes it a VPN of
 * its own when the subscription's servers are down.
 */
object WarpProfile {

    const val NAME = "WARP"

    /** The type of the row the profile is stored as: a plain WireGuard server. */
    private const val WIREGUARD_TYPE = "wireguard"

    /** The profile type of an auto selector, which the WARP row goes right after. */
    private const val AUTOSELECTOR = "autoselector"

    /** Where the identity goes when Cloudflare hands out no endpoint: the value the WARP hop falls back to. */
    private const val DEFAULT_ENDPOINT = "engage.cloudflareclient.com:2408"

    /** Registration and creation run once at a time: two launches would otherwise register two devices. */
    @Volatile
    private var busy = false

    /** The profile the list treats as WARP, 0 when the app keeps none. Reads the settings only: main-thread safe. */
    fun id(): Long = DataStore.warpProfileId

    fun isWarp(profileId: Long): Boolean = profileId != 0L && profileId == DataStore.warpProfileId

    /** Whether the identity the profile is built from is at hand. Reads the settings only: main-thread safe. */
    fun generated(): Boolean = DataStore.warpPrivateKey.isNotEmpty() && DataStore.warpPublicKey.isNotEmpty() &&
        DataStore.warpEp.isNotEmpty() && DataStore.warpIfcAddrs.isNotEmpty()

    /** Forgets the profile without touching the database (the row went away by itself). */
    fun clear() {
        DataStore.warpProfileId = 0L
    }

    /**
     * The stored row; null when the setting points at a profile that is gone. A row of another type means the id
     * outlived its profile (a restored settings file), so it is forgotten rather than taken for WARP.
     */
    suspend fun profile(): ProxyEntity? = withContext(Dispatchers.IO) {
        val profileId = id()
        if (profileId == 0L) return@withContext null
        val row = SagerDatabase.proxyDao.getById(profileId) ?: return@withContext null
        if (row.type != WIREGUARD_TYPE) {
            clear()
            return@withContext null
        }
        row
    }

    suspend fun exists(): Boolean = profile() != null

    /** The WireGuard profile of the stored identity; null while a field is missing. */
    private fun outbound(): WireGuard? {
        if (!generated()) return null
        val endpoint = splitEndpoint(DataStore.warpEp) ?: return null
        val wireGuard = WireGuard()
        wireGuard.name = NAME
        wireGuard.server = endpoint.first
        wireGuard.serverPort = endpoint.second
        wireGuard.private_key = DataStore.warpPrivateKey
        wireGuard.address = DataStore.warpIfcAddrs.toMutableList()
        // Cloudflare's WARP endpoint takes 1280, the value its own clients use.
        wireGuard.mtu = 1280
        wireGuard.peer = WireGuardPeer().apply {
            public_key = DataStore.warpPublicKey
            address = endpoint.first
            port = endpoint.second
            reserved = DataStore.warpReserved.mapNotNull { it.trim().toIntOrNull() }.toMutableList()
            persistent_keepalive = "10"
        }
        return wireGuard
    }

    /** Keeps what a registration returned as the identity the WARP hop and the profile are built from. */
    fun storeIdentity(identity: WarpClient.Identity) {
        DataStore.warpPrivateKey = identity.privateKey
        DataStore.warpPublicKey = identity.peerPublicKey
        DataStore.warpReserved = identity.reserved
        DataStore.warpEp = identity.endpoint.ifEmpty { DEFAULT_ENDPOINT }
        DataStore.warpIfcAddrs = identity.addresses
    }

    /**
     * Stores the identity and puts the profile into [groupId] right after its auto selectors; a profile that is
     * already there takes the new identity instead of a second row. False when there is no identity to build it
     * from or the group is gone.
     */
    suspend fun create(groupId: Long): Boolean = withContext(Dispatchers.IO) {
        val wireGuard = outbound() ?: return@withContext false
        val existing = profile()
        if (existing != null) {
            val stored = existing.copy().putOutbound(wireGuard)
            SagerDatabase.proxyDao.updateOutbound(stored.id, stored.type, stored.name, stored.outboundJson)
            ProfileManager.clearTestResults(listOf(stored.id))
            pin(stored.groupId)
            GroupRepo.postReload(stored.groupId)
            return@withContext true
        }
        val gid = if (groupId > 0) groupId else GroupRepo.currentId()
        if (GroupRepo.get(gid) == null) return@withContext false
        val dao = SagerDatabase.proxyDao
        val row = SagerDatabase.instance.runInTransaction(Callable {
            val order = dao.countOfType(gid, AUTOSELECTOR)
            dao.openGap(gid, order)
            val entity = ProxyEntity(groupId = gid, userOrder = order).putOutbound(wireGuard)
            entity.id = dao.addProxy(entity)
            entity
        })
        DataStore.warpProfileId = row.id
        GroupRepo.postReload(gid)
        true
    }

    /**
     * Moves the profile back to the place after the group's auto selectors, where the list always shows it. Only a
     * row that drifted (dragged, or left behind by an older position) moves: the others keep their order.
     */
    suspend fun pin(groupId: Long) = withContext(Dispatchers.IO) {
        val profileId = id()
        if (profileId == 0L) return@withContext
        val gid = if (groupId > 0) groupId else GroupRepo.currentId()
        val dao = SagerDatabase.proxyDao
        val moved = SagerDatabase.instance.runInTransaction(Callable {
            val order = dao.orderInGroup(profileId, gid) ?: return@Callable false
            val target = dao.countOfType(gid, AUTOSELECTOR)
            if (order <= target) return@Callable false
            // The rows the profile passes move one place down and the profile takes its own: still 0..n-1.
            dao.shiftOrdersBetween(gid, target, order)
            dao.setUserOrder(profileId, target)
            true
        })
        if (moved) GroupRepo.postReload(gid)
    }

    /** Deletes the row and forgets it; the next launch builds it again from the stored identity. */
    suspend fun remove() = withContext(Dispatchers.IO) {
        val entity = profile()
        clear()
        if (entity != null) ProfileManager.deleteProfile(entity.groupId, entity.id)
    }

    /** A new identity in place of the old one: same row, same place, and its old test results are cleared. */
    suspend fun regenerate(groupId: Long): Boolean {
        val identity = try {
            WarpClient.register(WarpClient.TUNNEL_WIREGUARD)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logs.w(e)
            return false
        }
        storeIdentity(identity)
        return create(if (groupId > 0) groupId else GroupRepo.currentId())
    }

    /**
     * Every launch: the profile is missing (a fresh install, or it was deleted) — the stored identity builds it, and
     * without one a registration fills the gap once the terms are accepted. The terms are the only dialog: what the
     * switch in the routing settings does by hand, this does on its own.
     */
    fun ensure(owner: LifecycleOwner, context: Context) {
        if (busy) return
        // Only a group that follows a subscription gets one of its own accord: elsewhere the user adds what he wants.
        if (GroupRepo.get(GroupRepo.currentId())?.isSubscription != true) return
        busy = true
        owner.lifecycleScope.launch {
            try {
                val ready = withContext(Dispatchers.IO) {
                    if (profile() != null) {
                        pin(0)
                        true
                    } else if (generated()) {
                        create(GroupRepo.currentId())
                    } else {
                        false
                    }
                }
                if (!ready) WarpGenerate.confirmTerms(context) { register(owner, context) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logs.w(e)
            } finally {
                busy = false
            }
        }
    }

    /**
     * Registers the WireGuard identity off the main thread, then stores the profile; a failure stays in the log and
     * says so on the screen, where the list otherwise just stays without the row.
     */
    private fun register(owner: LifecycleOwner, context: Context) {
        busy = true
        owner.lifecycleScope.launch {
            try {
                val identity = WarpClient.register(WarpClient.TUNNEL_WIREGUARD)
                storeIdentity(identity)
                create(GroupRepo.currentId())
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logs.w(e)
                android.widget.Toast.makeText(context.applicationContext, R.string.warp_identity_failed,
                    android.widget.Toast.LENGTH_LONG).show()
            } finally {
                busy = false
            }
        }
    }

    /** "host:port" or "[v6]:port" as the profile keeps it; null without a port. */
    private fun splitEndpoint(endpoint: String): Pair<String, Int>? {
        val separator = endpoint.lastIndexOf(':')
        if (separator <= 0) return null
        var host = endpoint.substring(0, separator)
        if (host.startsWith('[') && host.endsWith(']')) host = host.substring(1, host.length - 1)
        if (host.isEmpty()) return null
        val port = endpoint.substring(separator + 1).toIntOrNull() ?: return null
        return host to port
    }
}
