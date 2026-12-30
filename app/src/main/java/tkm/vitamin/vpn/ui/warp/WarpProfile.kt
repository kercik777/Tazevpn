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
import tkm.vitamin.vpn.outbound.Outbound
import tkm.vitamin.vpn.outbound.config.WarpHop
import tkm.vitamin.vpn.outbound.types.Masque
import tkm.vitamin.vpn.outbound.types.WireGuard
import tkm.vitamin.vpn.outbound.types.WireGuardPeer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.Callable

/**
 * The WARP server the app keeps in the list: the profile built from the identity the WARP settings hold for the
 * active warp_mode - a plain WireGuard server, the same in AmneziaWG clothing, or a MASQUE endpoint (the transport
 * Usque uses: HTTP/3 over UDP with a fallback to HTTP/2 over TCP, so it survives a network that drops WireGuard's
 * UDP port). Named "WARP", listed right after the auto selectors, and out of reach of everything a subscription does
 * to its own servers - the diff and the clearing of an update, the renaming by position, the sorting, the "remove
 * unavailable" and the invalid / duplicate filters. Its own ⋮ menu regenerates, edits and deletes it.
 *
 * It connects straight to Cloudflare with no server of the subscription underneath, which is what makes it a VPN of
 * its own when the subscription's servers are down.
 */
object WarpProfile {

    const val NAME = "WARP"

    /** The type of the row a WireGuard profile (plain or AmneziaWG) is stored as. */
    private const val WIREGUARD_TYPE = "wireguard"

    /** The type of the row a MASQUE endpoint is stored as. */
    private const val MASQUE_TYPE = "masque"

    /** The profile type of an auto selector, which the WARP row goes right after. */
    private const val AUTOSELECTOR = "autoselector"

    /** Where the identity goes when Cloudflare hands out no endpoint: the value the WARP hop falls back to. */
    private const val DEFAULT_ENDPOINT = "engage.cloudflareclient.com:2408"

    /** The MASQUE endpoint: an address of its own, since the API's own one is a plain CDN edge on TCP. */
    private const val DEFAULT_MASQUE_ENDPOINT = "162.159.198.2:443"

    /** Registration and creation run once at a time: two launches would otherwise register two devices. */
    @Volatile
    private var busy = false

    /** A row the user deleted stays deleted for the rest of the process; the next launch builds it again. */
    @Volatile
    private var removed = false

    /** The profile the list treats as WARP, 0 when the app keeps none. Reads the settings only: main-thread safe. */
    fun id(): Long = DataStore.warpProfileId

    fun isWarp(profileId: Long): Boolean = profileId != 0L && profileId == DataStore.warpProfileId

    /**
     * Whether the list should offer the row that brings the WARP server back: the identity is at hand (the row was
     * deleted by hand, so one tap restores it) or a registration already failed. A fresh install shows nothing until
     * the app has had its own try. Reads the settings only: main-thread safe.
     */
    fun needsGenerateRow(): Boolean = id() == 0L && (generated() || DataStore.warpAutoCreateFailed)

    /** Whether the identity the profile is built from is at hand. Reads the settings only: main-thread safe. */
    fun generated(): Boolean =
        if (DataStore.warpMode == WarpClient.TUNNEL_MASQUE) {
            DataStore.warpMasquePrivateKey.isNotEmpty() && DataStore.warpMasquePeerPublicKey.isNotEmpty() &&
                DataStore.warpMasqueEp.isNotEmpty() && DataStore.warpMasqueIfcAddrs.isNotEmpty()
        } else {
            DataStore.warpPrivateKey.isNotEmpty() && DataStore.warpPublicKey.isNotEmpty() &&
                DataStore.warpEp.isNotEmpty() && DataStore.warpIfcAddrs.isNotEmpty() &&
                (DataStore.warpMode != WarpClient.MODE_AMNEZIA || DataStore.warpAmneziaPackets.isNotEmpty())
        }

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
        if (row.type != WIREGUARD_TYPE && row.type != MASQUE_TYPE) {
            clear()
            return@withContext null
        }
        row
    }

    suspend fun exists(): Boolean = profile() != null

    /** The outbound of the stored identity, following warp_mode the way the WARP hop does (WarpHop.outbound). */
    private fun outbound(): Outbound? =
        if (DataStore.warpMode == WarpClient.TUNNEL_MASQUE) masque() else wireGuard()

    /** The WireGuard profile of the stored identity; null while a field is missing. */
    private fun wireGuard(): WireGuard? {
        if (!generated()) return null
        val endpoint = WarpHop.splitEndpoint(DataStore.warpEp, 2408)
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
        if (DataStore.warpMode == WarpClient.MODE_AMNEZIA) {
            val packets = DataStore.warpAmneziaPackets
            wireGuard.enable_amnezia = true
            wireGuard.jc = 4
            wireGuard.jmin = 40
            wireGuard.jmax = 70
            // Cloudflare expects the standard WireGuard headers.
            wireGuard.h1 = "1"
            wireGuard.h2 = "2"
            wireGuard.h3 = "3"
            wireGuard.h4 = "4"
            wireGuard.i1 = packets.getOrElse(0) { "" }
            wireGuard.i2 = packets.getOrElse(1) { "" }
            wireGuard.i3 = packets.getOrElse(2) { "" }
            wireGuard.i4 = packets.getOrElse(3) { "" }
            wireGuard.i5 = packets.getOrElse(4) { "" }
        }
        return wireGuard
    }

    /** The MASQUE endpoint of the stored identity; null while a field is missing. */
    private fun masque(): Masque? {
        if (!generated()) return null
        val masque = Masque()
        masque.name = NAME
        val (host, port) = WarpHop.splitEndpoint(DataStore.warpMasqueEp, 443)
        masque.server = host
        masque.serverPort = port
        masque.private_key = DataStore.warpMasquePrivateKey
        // Same rule as WarpHop: a CDN name is verified by the key the API returned, a cloudflareclient.com one by name.
        if (DataStore.warpMasqueSni.isNotEmpty() && "cloudflareclient.com" !in DataStore.warpMasqueSni) {
            masque.peer_public_key = DataStore.warpMasquePeerPublicKey
        }
        masque.address = DataStore.warpMasqueIfcAddrs.toMutableList()
        masque.mtu = 1280
        // Same as WarpHop: usque's name, never the service's own one DPI filters by.
        masque.tls.server_name = DataStore.warpMasqueSni.ifEmpty { WarpHop.DEFAULT_MASQUE_SNI }
        // Same as WarpHop: the handshake is Chrome's, the one usque presents to the same edge.
        masque.tls.utls.enabled = true
        masque.tls.utls.fingerPrint = "chrome"
        when (DataStore.warpMasqueHttpMode) {
            1 -> {
                masque.http_version = 3
                masque.disable_version_fallback = true
            }

            2 -> masque.http_version = 2
        }
        return masque
    }

    /** Keeps what a registration returned as the identity the WARP hop and the profile are built from. */
    fun storeIdentity(identity: WarpClient.Identity) {
        if (DataStore.warpMode == WarpClient.TUNNEL_MASQUE) {
            DataStore.warpMasquePrivateKey = identity.privateKey
            DataStore.warpMasquePeerPublicKey = identity.peerPublicKey
            DataStore.warpMasqueEp = identity.endpoint.ifEmpty { DEFAULT_MASQUE_ENDPOINT }
            DataStore.warpMasqueIfcAddrs = identity.addresses
            return
        }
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
        val outbound = outbound() ?: return@withContext false
        // The transport is the first thing to look at when the row connects but no traffic passes.
        Logs.i("WARP profile: ${outbound.type} as \"$NAME\", endpoint ${outbound.server}:${outbound.serverPort}")
        removed = false
        val existing = profile()
        if (existing != null) {
            val stored = existing.copy().putOutbound(outbound)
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
            val entity = ProxyEntity(groupId = gid, userOrder = order).putOutbound(outbound)
            entity.id = dao.addProxy(entity)
            entity
        })
        DataStore.warpProfileId = row.id
        GroupRepo.postReload(gid)
        true
    }

    /**
     * Whether the stored row no longer matches the settings: a build that adds something to the transport (a uTLS
     * fingerprint, a new fallback) leaves a row behind that still carries the old one, and the settings win here.
     */
    private suspend fun outdated(): Boolean = withContext(Dispatchers.IO) {
        val existing = profile() ?: return@withContext false
        val outbound = outbound() ?: return@withContext false
        existing.copy().putOutbound(outbound).outboundJson != existing.outboundJson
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
        removed = true
        if (entity != null) ProfileManager.deleteProfile(entity.groupId, entity.id)
    }

    /** A new identity of the active warp_mode in place of the old one: same row, same place, old test results gone. */
    suspend fun regenerate(groupId: Long): Boolean {
        val tunnel = if (DataStore.warpMode == WarpClient.TUNNEL_MASQUE) {
            WarpClient.TUNNEL_MASQUE
        } else {
            WarpClient.TUNNEL_WIREGUARD
        }
        val identity = try {
            WarpClient.register(tunnel)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logs.w(e)
            return false
        }
        storeIdentity(identity)
        if (DataStore.warpMode == WarpClient.MODE_AMNEZIA) generateAmneziaPackets()
        return create(if (groupId > 0) groupId else GroupRepo.currentId())
    }

    /** AmneziaWG's camouflage packets are part of the identity: without them the mode cannot build a profile. */
    private suspend fun generateAmneziaPackets() {
        WarpClient.generateCamouflage().onSuccess { DataStore.warpAmneziaPackets = it }
            .onFailure { Logs.w(it) }
    }

    /**
     * Every launch: the profile is missing (a fresh install, or it was deleted) - the stored identity builds it, and
     * without one a registration fills the gap once the terms are accepted. The terms are the only dialog: what the
     * switch in the routing settings does by hand, this does on its own.
     */
    fun ensure(owner: LifecycleOwner, context: Context) {
        if (busy) return
        // Registration is independent of a subscription: a failed/slow subscription update must not suppress WARP.
        // A row deleted by hand stays gone until the user asks for it again (generate), at most until the next launch.
        if (removed) return
        busy = true
        owner.lifecycleScope.launch {
            try {
                val ready = withContext(Dispatchers.IO) {
                    if (profile() != null) {
                        pin(0)
                        // A row written by an older build keeps the transport it was built with; this is what
                        // carries a change of the settings (the handshake, the fallback) into it.
                        if (outdated()) create(0) else true
                    } else if (generated()) {
                        create(GroupRepo.currentId())
                    } else {
                        false
                    }
                }
                // No dialog on a fresh install: the app registers its own WARP server by itself. Registering a
                // device is what the terms consent to, and the row asks by hand only when that failed.
                if (!ready) {
                    DataStore.warpTosAccepted = true
                    register(context)
                }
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
     * The "Generate WARP" row of a list whose WARP server is gone: the stored identity builds the profile again, and
     * without one the terms are accepted and a registration runs.
     */
    fun generate(owner: LifecycleOwner, context: Context, groupId: Long, onReady: (() -> Unit)? = null) {
        if (busy) return
        busy = true
        owner.lifecycleScope.launch {
            try {
                val ready = withContext(Dispatchers.IO) { create(if (groupId > 0) groupId else GroupRepo.currentId()) }
                // The caller says the row is back: a tap on the row must not end in a screen that says nothing.
                if (ready) {
                    onReady?.invoke()
                } else {
                    // The confirmation is asynchronous: release this operation's lock while it is on screen.
                    busy = false
                    WarpGenerate.confirmTerms(context) { startRegistration(owner, context, announce = true) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logs.w(e)
            } finally {
                busy = false
            }
        }
    }

    /** Starts a user-confirmed registration without letting another generation race it. */
    private fun startRegistration(owner: LifecycleOwner, context: Context, announce: Boolean) {
        if (busy) return
        busy = true
        owner.lifecycleScope.launch {
            try {
                register(context, announce)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Logs.w(e)
            } finally {
                busy = false
            }
        }
    }

    /** Performs registration in the caller's coroutine, keeping the generation lock until it really finishes. */
    private suspend fun register(context: Context, announce: Boolean = false) {
        val tunnel = if (DataStore.warpMode == WarpClient.TUNNEL_MASQUE) {
            WarpClient.TUNNEL_MASQUE
        } else {
            WarpClient.TUNNEL_WIREGUARD
        }
        try {
            Logs.i("WARP auto-generation: registration started, transport=$tunnel")
            val identity = WarpClient.register(tunnel)
            storeIdentity(identity)
            if (DataStore.warpMode == WarpClient.MODE_AMNEZIA) generateAmneziaPackets()
            val created = create(GroupRepo.currentId())
            DataStore.warpAutoCreateFailed = !created
            if (created && announce) {
                android.widget.Toast.makeText(context.applicationContext, R.string.warp_regenerated,
                    android.widget.Toast.LENGTH_SHORT).show()
            }
            Logs.i("WARP auto-generation: finished, profileCreated=$created")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Logs.w("WARP auto-generation failed", e)
            DataStore.warpAutoCreateFailed = true
            runCatching { GroupRepo.postReload(GroupRepo.currentId()) }
            android.widget.Toast.makeText(context.applicationContext, R.string.warp_identity_failed,
                android.widget.Toast.LENGTH_LONG).show()
        }
    }

}
