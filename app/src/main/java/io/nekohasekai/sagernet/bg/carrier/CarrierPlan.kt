package tkm.vitamin.vpn.bg.carrier

import tkm.vitamin.vpn.outbound.types.Qwdtt
import tkm.vitamin.vpn.outbound.types.Socks
import java.net.ServerSocket
import java.net.DatagramSocket
import java.net.InetAddress

/** One generation owns its bridge; no runtime secret is written back to a stored profile. */
class CarrierPlan private constructor(
    val profileId:Long, val kind:CarrierKind, val port:Int, val key:String,
    val tcpOnly: Boolean,
    val credentials:CarrierBridgeCredentials, val privateJson:String,
) {
    fun outbound()=Socks().also {
        it.server="127.0.0.1";it.serverPort=port
        it.username=credentials.username;it.password=credentials.password
    }
    companion object {
        /** The profile as it is launched: its own hashes and token, no account behind it. */
        fun qwdtt(profileId:Long, profile:NativeCarrier):CarrierPlan {
            val identity=(profile as tkm.vitamin.vpn.outbound.Outbound).exportToJson().also { it.remove("name");it.remove("tag") }.toCompact()
            val key=java.security.MessageDigest.getInstance("SHA-256").digest(identity.toByteArray()).joinToString("") { "%02x".format(it.toInt() and 255) }
            CarrierPool.activePlan(key)?.let { return it }
            val runtimeProfile = if(profile is Qwdtt) NativeHashPolicy.runtimeProfile(profile) else profile
            val loopback=InetAddress.getByName("127.0.0.1")
            val credentials=CarrierBridgeCredentials.fresh()
            return ServerSocket(0,1,loopback).use { tcp -> DatagramSocket(0,loopback).use { udp ->
                CarrierPlan(profileId,profile.carrierKind,tcp.localPort,key,profile.isTcpOnlyBridge,credentials,
                    runtimeProfile.privateConfig(tcp.localPort,udp.localPort,credentials).toCompact())
            } }
        }
    }
}
