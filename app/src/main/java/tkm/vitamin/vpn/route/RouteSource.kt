package tkm.vitamin.vpn.route

import tkm.vitamin.vpn.database.DataStore
import tkm.vitamin.vpn.database.ProxyGroup
import tkm.vitamin.vpn.database.RouteManager
import tkm.vitamin.vpn.group.ProviderApps
import tkm.vitamin.vpn.outbound.json.JsonInput

/**
 * Which routing a server of [ProxyGroup] runs with, in the order CoreConfigs.buildMainWith decides it: the group's own
 * routing profile, else the subscription's Happ / Incy routing, else the global routing profile. The apps the
 * subscription sends ([ProviderApps]) apply whichever routing it is.
 */
object RouteSource {
    enum class Kind { GROUP, PROVIDER, PROVIDER_OFF, CLIENT }

    /** [provider] is the subscription's available routing even when it is currently turned off. */
    data class Info(val kind: Kind, val name: String, val apps: ProviderApps?, val provider: String? = null) {
        /** The client's routing profiles cannot be chosen for this group while the provider's routing is on. */
        val providerLocked: Boolean get() = kind == Kind.PROVIDER || kind == Kind.PROVIDER_OFF
    }

    fun of(group: ProxyGroup?): Info {
        // Rows without their rules: the home screen asks this for every card on each refresh.
        val global = RouteManager.header(DataStore.currentRouteId)?.takeUnless { it.isRaw }
            ?: RouteManager.current().let { RouteManager.header(it.id) } ?: return Info(Kind.CLIENT, "", null)
        if (group == null) return Info(Kind.CLIENT, global.name, null)
        val options = group.subOptions
        val apps = options.takeUnless { it.providerIgnoreImport || !it.providerRoutingEnabled || !ProviderRouting.IMPORT_ALLOWED }
            ?.providerApps?.let { ProviderApps.fromJson(it) }
        // A raw group profile is skipped by buildMainWith (RouteManager.routeFor), so it does not decide the routing either.
        val own = RouteManager.groupRouteId(group).takeIf { it > 0L && it != global.id }?.let { RouteManager.header(it) }?.takeUnless { it.isRaw }
        if (own != null) return Info(Kind.GROUP, own.name, apps)
        return kind(options.routingProvider, options.providerRoutingEnabled, options.providerRouting, global.name, apps)
    }

    internal fun kind(provider: String, enabled: Boolean, routing: String, globalName: String, apps: ProviderApps?): Info {
        if (!ProviderRouting.IMPORT_ALLOWED || provider.isBlank()) return Info(Kind.CLIENT, globalName, apps)
        val name = JsonInput.parseObjectOrNull(routing)?.string("Name").orEmpty().ifBlank { provider }
        if (!enabled) return Info(Kind.CLIENT, globalName, apps, name.takeIf { routing.isNotBlank() && routing != "off" })
        if (routing == "off") return Info(Kind.PROVIDER_OFF, provider, apps, provider)
        return Info(Kind.PROVIDER, name, apps, name)
    }
}
