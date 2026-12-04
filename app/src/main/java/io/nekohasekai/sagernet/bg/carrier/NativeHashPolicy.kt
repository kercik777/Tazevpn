package tkm.vitamin.vpn.bg.carrier

import tkm.vitamin.vpn.outbound.types.Qwdtt
import tkm.vitamin.vpn.outbound.types.WdttPlus
import tkm.vitamin.vpn.outbound.types.Csqtt
import tkm.vitamin.vpn.outbound.types.Mrtt
import tkm.vitamin.vpn.outbound.OutboundFactory

object NativeHashPolicy {
    /** The clients that could take their call hashes from an account. */
    fun supportsAutomatic(profile: Qwdtt) = profile.type in listOf("qwdtt", "csqtt", "mrtt", "wdttplus")

    /**
     * The profile as it is launched. No account is bound any more, so a profile that asked one for hashes or a token
     * must carry its own: "auto" becomes "manual" with the hashes it has, and a missing one stops the launch with a
     * message instead of a sign-in.
     */
    fun runtimeProfile(profile: Qwdtt): Qwdtt {
        if (!supportsAutomatic(profile)) return profile
        // Jitsi has no call hashes.
        if(profile is Mrtt && profile.transport!="vk") return profile
        if(profile.hashSource=="auto_js") {
            val token = when(profile) { is Mrtt -> profile.vkAccessToken; is Csqtt -> profile.vkAccessToken; else -> "" }
            check(token.isNotBlank()) { "Профиль ждёт токен от аккаунта VK, а привязка аккаунта удалена: укажите токен в профиле" }
            return profile
        }
        if (profile.hashSource != "auto") return profile
        check(profile.hashes.isNotEmpty()) { "Профиль ждёт хеши звонков от аккаунта VK, а привязка аккаунта удалена: укажите хеши в профиле" }
        val copy = OutboundFactory.newByType(profile.type) as Qwdtt
        check(copy.parseFromJson(profile.exportToJson()))
        copy.hashSource = "manual"
        return copy
    }

    fun subscriptionIdentity(profile: Qwdtt): String = profile.exportIdentity().also {
        it.remove("hashes")
        it.remove("workers")
    }.toCompact()
    fun defaultDeviceId(hwid: String): String = java.util.UUID.nameUUIDFromBytes(
        ("Rawline-native:"+hwid).toByteArray(Charsets.UTF_8)).toString()
    fun preserve(incoming: Qwdtt, previous: List<Qwdtt>) {
        val sameType = previous.filter { it.type == incoming.type }
        val named = if(incoming.name.isNotBlank()) sameType.filter { it.name == incoming.name } else emptyList()
        val matches = if(named.size == 1) named else sameType.filter {
            it.server == incoming.server && it.serverPort == incoming.serverPort && it.password == incoming.password
        }
        matches.singleOrNull()?.let {
            incoming.deviceId=it.deviceId
            incoming.deviceIdProvided=true
            incoming.hashSource = it.hashSource; incoming.hashSourceChosen = true
            incoming.manualHashesOverride = it.manualHashesOverride
            // Slots the user edited stay as they are; otherwise the subscription owns its leading slots
            // and local trailing slots survive until replaced.
            if (it.hashSource == "manual") incoming.hashes = if (it.manualHashesOverride) it.hashes
                else mergeSlots(incoming.hashes,it.hashes,it.hashSlots)
            // Everything below is the user's choice, kept like hashes and workers.
            incoming.mode=it.mode
            incoming.turnTcp=it.turnTcp
            incoming.captchaMode=it.captchaMode
            if(incoming.type=="qwdtt") {
                incoming.obfs=it.obfs;incoming.vkAnonPath=it.vkAnonPath;incoming.goDns=it.goDns
                if(!incoming.rawPortProvided) incoming.rawPort=it.rawPort
                if(!incoming.directPortProvided) incoming.directPort=it.directPort
                if(!incoming.customTurnIpsProvided) incoming.customTurnIps=it.customTurnIps
                if(incoming.diagKey.isBlank()) incoming.diagKey=it.diagKey
            }
            if(incoming is Csqtt && it is Csqtt) {
                incoming.turnTransport=it.turnTransport;incoming.srtpMode=it.srtpMode;incoming.obfs=it.obfs
                incoming.vkAnonPath=it.vkAnonPath;incoming.fingerprint=it.fingerprint;incoming.clientIds=it.clientIds
                incoming.customTurnIps=it.customTurnIps;incoming.version=it.version
                // An updated token in the subscription wins; a locally entered one survives an absent one.
                if(incoming.vkAccessToken.isBlank()) incoming.vkAccessToken=it.vkAccessToken
            }
            if(incoming is Mrtt && it is Mrtt) {
                incoming.turnTransport=it.turnTransport;incoming.srtpMode=it.srtpMode;incoming.vkAnonPath=it.vkAnonPath
                incoming.fingerprint=it.fingerprint;incoming.clientIds=it.clientIds;incoming.customTurnIps=it.customTurnIps
                incoming.mtu=it.mtu;incoming.jitsiWorkers=it.jitsiWorkers;incoming.transport=it.transport
                if(incoming.vkAccessToken.isBlank()) incoming.vkAccessToken=it.vkAccessToken
            }
            if(incoming is WdttPlus && it is WdttPlus) {
                incoming.tcpOnly=it.tcpOnly;incoming.turnSni=it.turnSni;incoming.rtMasque=it.rtMasque
                incoming.rtMasqueServerBootstrap=it.rtMasqueServerBootstrap;incoming.fingerprint=it.fingerprint
                incoming.clientIds=it.clientIds;incoming.vkCallsPreflight=it.vkCallsPreflight
                incoming.engine=it.engine;incoming.rawPort=it.rawPort
            }
            incoming.workers=when(incoming) {
                is Csqtt -> Csqtt.normalizeWorkers(it.workers)
                is Mrtt -> Mrtt.normalizeWorkers(it.workers,incoming.hashes.size,incoming.hashSource!="manual" || incoming.transport=="max")
                is WdttPlus -> WdttPlus.normalizeWorkers(it.workers,incoming.maxWorkers)
                else -> preservedWorkers(it.workers,workerLimit(incoming))
            }
        }
    }
    fun workerLimit(profile:Qwdtt):Int {
        if(profile is Csqtt) return 100
        if(profile is Mrtt) return Mrtt.maxWorkers(profile.hashes.size,profile.hashSource!="manual" || profile.transport=="max")
        val slots=if(profile is WdttPlus) 4 else Qwdtt.MAX_HASHES
        val hashes=if(profile.hashSource=="auto") slots else profile.hashes.size.coerceIn(1,slots)
        // WDTT Plus groups 9 workers each up to 108 whatever the hash count.
        if(profile is WdttPlus) return (profile.maxWorkers / 9 * 9).takeIf { it >= 9 }?.coerceAtMost(108) ?: 108
        return (hashes*27).coerceAtMost(Qwdtt.MAX_WORKERS)
    }
    /** The user's count stays; it only drops when the new hash slots no longer allow it. */
    fun preservedWorkers(previous:Int,currentLimit:Int):Int = previous.coerceIn(9,currentLimit)/9*9
    fun mergeSlots(subscription:List<String>, previous:List<String>,limit:Int):List<String> {
        val prefix=subscription.take(limit)
        return (prefix+previous.drop(prefix.size)).distinct().take(limit)
    }
}
