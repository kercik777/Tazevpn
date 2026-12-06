package tkm.vitamin.vpn.bg.carrier
import tkm.vitamin.vpn.outbound.json.JsonObject
interface NativeCarrier {
    val carrierKind:CarrierKind
    val isTcpOnlyBridge: Boolean get() = carrierKind.tcpOnly
    fun privateConfig(port:Int,udpPort:Int,credentials:CarrierBridgeCredentials):JsonObject
}
