package tkm.vitamin.vpn.ui.warp

import tkm.vitamin.vpn.database.DataStore
import tkm.vitamin.vpn.database.GroupRepo
import tkm.vitamin.vpn.database.ProfileManager
import tkm.vitamin.vpn.database.ProxyEntity
import tkm.vitamin.vpn.database.ProxyGroup
import tkm.vitamin.vpn.outbound.Outbound
import tkm.vitamin.vpn.outbound.config.WarpHop
import tkm.vitamin.vpn.outbound.types.Masque
import tkm.vitamin.vpn.outbound.types.WireGuard
import tkm.vitamin.vpn.outbound.types.WireGuardPeer

/** Independently registered WARP profiles, stored as ordinary profiles so chains and routing can use them. */
object WarpProfiles {

    const val GROUP_NAME = "WARP"

    /** Build a regular sing-box outbound from a fresh Cloudflare registration. */
    fun outbound(mode: String, name: String, identity: WarpClient.Identity, packets: List<String> = emptyList()): Outbound {
        if (mode == WarpClient.TUNNEL_MASQUE) return Masque().apply {
            this.name = name.trim()
            val (host, port) = WarpHop.splitEndpoint(identity.endpoint, 443)
            server = host
            serverPort = port
            private_key = identity.privateKey.trim()
            peer_public_key = identity.peerPublicKey.trim()
            address = identity.addresses.toMutableList()
            mtu = 1280
        }
        return WireGuard().apply {
            this.name = name.trim()
            val (host, port) = WarpHop.splitEndpoint(identity.endpoint, 2408)
            server = host
            serverPort = port
            private_key = identity.privateKey.trim()
            address = identity.addresses.toMutableList()
            mtu = 1280
            peer = WireGuardPeer().apply {
                public_key = identity.peerPublicKey.trim()
                address = host
                this.port = port
                reserved = identity.reserved.mapNotNull { it.trim().toIntOrNull() }.toMutableList()
                persistent_keepalive = "10"
            }
            if (mode == WarpClient.MODE_AMNEZIA) WarpHop.applyCamouflage(this, packets)
        }
    }

    fun mode(outbound: Outbound): String = when (outbound) {
        is Masque -> WarpClient.TUNNEL_MASQUE
        is WireGuard -> if (outbound.enable_amnezia) WarpClient.MODE_AMNEZIA else WarpClient.TUNNEL_WIREGUARD
        else -> WarpClient.TUNNEL_WIREGUARD
    }

    /** Names new profiles sequentially without colliding with existing members of the WARP group. */
    fun nextName(existing: Collection<String>): String =
        generateSequence(1) { it + 1 }.map { "WARP $it" }.first { it !in existing }

    /** The active dedicated WARP group, if it has been created. */
    fun groupId(): Long? {
        val stored = DataStore.warpProfilesGroupId.takeIf { it > 0 }?.let { GroupRepo.get(it) }
        if (stored != null && !stored.archive && !stored.isSubscription) return stored.id
        val named = GroupRepo.all().firstOrNull { !it.archive && !it.isSubscription && it.name == GROUP_NAME } ?: return null
        DataStore.warpProfilesGroupId = named.id
        return named.id
    }

    /** Profiles held in the dedicated WARP group. */
    fun all(): List<ProxyEntity> {
        val groupId = groupId() ?: return emptyList()
        return ProfileManager.members(groupId).filter { it.type == "wireguard" || it.type == "masque" }
    }

    /** Used by cleanup actions so a failed WARP profile is not deleted as if it were an ordinary subscription node. */
    fun isWarp(profile: ProxyEntity, warpGroupId: Long? = groupId()): Boolean =
        warpGroupId != null && profile.groupId == warpGroupId && (profile.type == "wireguard" || profile.type == "masque")

    /** Save to a non-subscription group, creating the dedicated tab on first use. */
    suspend fun save(outbound: Outbound): ProxyEntity {
        val group = groupId()?.let { GroupRepo.get(it) }
            ?: GroupRepo.add(ProxyGroup(name = GROUP_NAME))
        DataStore.warpProfilesGroupId = group.id
        return ProfileManager.createProfile(group.id, outbound)
    }
}
