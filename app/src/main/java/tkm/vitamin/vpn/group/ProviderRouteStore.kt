package tkm.vitamin.vpn.group

import tkm.vitamin.vpn.database.*
import tkm.vitamin.vpn.route.ProviderRouting
import tkm.vitamin.vpn.route.ProviderRouteProfiles
import tkm.vitamin.vpn.outbound.json.*

object ProviderRouteStore {
    /**
     * Drops what an earlier version imported from the subscription: the routing document, the geo source list, the
     * per-app list, the switch that used them, and the group's own copy of the subscription's rules when that copy is
     * what the group routes with. The profile itself stays in the list: it is the user's now, and deleting it is his
     * decision, not a side effect of an update. With nothing of the provider's left, the app's own routing profile is
     * what runs, and no geo file of the provider is fetched - not on a refresh and not on a connect.
     */
    private fun clear(gid: Long) = SagerDatabase.instance.runInTransaction {
        val group = GroupRepo.get(gid) ?: return@runInTransaction
        val options = group.subOptions
        // The routing profile the subscription's rules became, while it is the one this group routes with.
        val imported = group.routeId.takeIf { it > 0L }?.let { RouteManager.get(it) }
            ?.takeIf { it.source_gid == gid && ProviderRouting.stored(it) != null }
        val clean = options.providerRouting.isEmpty() && options.routingProvider.isEmpty() &&
            options.providerApps.isEmpty() && options.providerRoutingProfiles.replace("[", "").replace("]", "").isBlank() &&
            options.providerIgnoreImport && !options.providerRoutingEnabled && imported == null && !group.importSubRoute
        if (clean) return@runInTransaction
        options.providerRouting = ""
        options.routingProvider = ""
        options.providerApps = ""
        options.providerRoutingProfiles = "[]"
        options.providerIgnoreImport = true
        options.providerRoutingEnabled = false
        group.importSubRoute = false
        if (imported != null) group.routeId = -1L
        SagerDatabase.groupDao.update(group)
        tkm.vitamin.vpn.ktx.Logs.i("[Routing] ${group.displayName()}: the provider routing is no longer imported, the app's own profile applies" +
            if (imported != null) " (the group's own copy of its rules stays in the routing list)" else "")
    }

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
        // The provider's routing is never imported: nothing is stored and no geo file is downloaded, and what an
        // earlier version kept is dropped, so it is not applied any more either.
        if (!ProviderRouting.IMPORT_ALLOWED) { clear(gid); return }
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
