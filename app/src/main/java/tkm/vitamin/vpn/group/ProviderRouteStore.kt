package tkm.vitamin.vpn.group

import tkm.vitamin.vpn.database.*
import tkm.vitamin.vpn.route.ProviderRouting
import tkm.vitamin.vpn.route.ProviderRouteProfiles
import tkm.vitamin.vpn.outbound.json.*

object ProviderRouteStore {
    /** Every refresh replaces the stored apps, so a provider that stops sending them gives the user's settings back. */
    fun applyApps(gid: Long, apps: String) = SagerDatabase.instance.runInTransaction {
        // Provider routing is never taken from a subscription ([ProviderRouting.IMPORT_ALLOWED]).
        if (!ProviderRouting.IMPORT_ALLOWED) return@runInTransaction
        val group = GroupRepo.get(gid) ?: return@runInTransaction
        val value = if (group.subOptions.providerIgnoreImport) "" else apps
        if (group.subOptions.providerApps == value) return@runInTransaction
        group.subOptions.providerApps = value
        SagerDatabase.groupDao.update(group)
    }

    fun apply(gid: Long, commands: List<ProviderRouting.Command>, fullJson: Boolean = false) {
        // The provider's routing is never imported: nothing is stored and no geo file (geoip.dat, geosite.dat) is
        // downloaded, so the servers of a refresh are not held back by it.
        if (!ProviderRouting.IMPORT_ALLOWED) return
        if (commands.isEmpty()) return
        if (GroupRepo.get(gid)?.subOptions?.providerIgnoreImport == true) return
        // A failed geo download shows on the status card and is retried on connect; the routing is saved regardless.
        for (command in commands) command.document?.let {
            runCatching { tkm.vitamin.vpn.route.ProviderGeoAssets.prepare(gid,it) }
                .onFailure { error -> tkm.vitamin.vpn.ktx.Logs.w("Provider geo files", error) }
        }
        SagerDatabase.instance.runInTransaction {
            val group = GroupRepo.get(gid) ?: return@runInTransaction
            val options = group.subOptions
            if (options.providerIgnoreImport) return@runInTransaction
            val profiles = (JsonInput.parseValue(options.providerRoutingProfiles) as? JsonArray)?.filterIsInstance<JsonObject>().orEmpty()
            for (command in commands) {
                val document = command.document ?: continue
                ProviderRouting.profile(document, command.provider)
            }
            val merged=ProviderRouteProfiles.merge(profiles,options.providerRouting,options.routingProvider,commands,options.providerRoutingManual)
            options.providerRouting=merged.selected;options.routingProvider=merged.provider
            options.providerRoutingProfiles = JsonArray().apply { merged.profiles.forEach { add(it) } }.toCompact()
            SagerDatabase.groupDao.update(group)
        }
    }
}
