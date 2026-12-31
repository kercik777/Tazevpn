package tkm.vitamin.vpn.bg.proto

import tkm.vitamin.vpn.database.DataStore
import tkm.vitamin.vpn.database.ProxyEntity
import tkm.vitamin.vpn.database.ProxyGroup
import tkm.vitamin.vpn.database.RouteManager
import tkm.vitamin.vpn.database.SagerDatabase
import tkm.vitamin.vpn.database.SettingsMapper
import tkm.vitamin.vpn.outbound.Outbound
import tkm.vitamin.vpn.outbound.config.ChainStepBuild
import tkm.vitamin.vpn.outbound.config.ConfigGenerator
import tkm.vitamin.vpn.outbound.config.GeneratedConfig
import tkm.vitamin.vpn.outbound.config.GeneratorSettings
import tkm.vitamin.vpn.outbound.config.PortLease
import tkm.vitamin.vpn.outbound.config.ProfileProvider
import tkm.vitamin.vpn.outbound.config.RoutingInput
import tkm.vitamin.vpn.outbound.config.TestCandidate
import tkm.vitamin.vpn.route.RouteDns
import tkm.vitamin.vpn.route.RouteProfile
import tkm.vitamin.vpn.bg.BundledRuleSets

/**
 * The config generator wired to the app: profiles come from the profile table, the settings and the build-time
 * globals from DataStore through [SettingsMapper], the route profile of the profile's group and the rule-set list from
 * RouteManager (main configs only; test configs read only the current profile's own DNS), the landing / front proxy
 * from the profile's group.
 */
object CoreConfigs {

    /** Stored profiles by id, each row parsed once per generation; group pairs resolved once per profile id too. */
    private class DatabaseProfiles(private val geoFallback: tkm.vitamin.vpn.outbound.json.JsonObject = tkm.vitamin.vpn.outbound.json.JsonObject(),
                                   private val forTest: Boolean = false, private val diagnostic: Boolean = false) : ProfileProvider {
        private val cache = HashMap<Long, Outbound?>()
        private val groupCache = HashMap<Long, Pair<Long, Long>>()
        override fun get(id: Long): Outbound? = if (tkm.vitamin.vpn.outbound.types.EmbeddedHops.contains(id)) {
            // A hop an import embedded in its chain: it never had a row of its own.
            tkm.vitamin.vpn.outbound.types.EmbeddedHops.outbound(id)
        } else if (id <= TestOverrides.BASE) {
            // A profile that exists only for the running check (an unsaved WARP endpoint or a chain through it).
            TestOverrides.get(id)
        } else cache.getOrPut(id) {
            SagerDatabase.proxyDao.getById(id)?.let {
                if (diagnostic) it.outbound else prepareOutbound(it, geoFallback, forTest)
            }
        }
        override fun groupProxies(profileId: Long): Pair<Long, Long> = groupCache.getOrPut(profileId) {
            val groupId = SagerDatabase.proxyDao.getById(profileId)?.groupId ?: -1L
            if (groupId > 0) CoreConfigs.groupProxies(groupId).let { it.first to it.second } else -1L to -1L
        }
    }

    /** Geo sources belong to the subscription even when its routing switch is off. */
    fun prepareOutbound(profile: ProxyEntity, fallback: tkm.vitamin.vpn.outbound.json.JsonObject = tkm.vitamin.vpn.outbound.json.JsonObject(),
                        forTest: Boolean = false): Outbound {
        val outbound = profile.outbound
        if (outbound !is tkm.vitamin.vpn.outbound.types.Custom || !outbound.isXrayFullConfig()) return outbound
        val options = SagerDatabase.groupDao.getById(profile.groupId)?.subOptions
        val document = options?.takeIf {
            it.routingProvider.isNotBlank() && tkm.vitamin.vpn.route.ProviderRouting.IMPORT_ALLOWED
        }?.let {
            tkm.vitamin.vpn.route.ProviderRouteProfiles.sourceDocument(it.providerRouting, it.providerRoutingProfiles)
        }?.takeIf { it.isNotEmpty() } ?: fallback
        return tkm.vitamin.vpn.outbound.types.Custom().apply {
            parseFromJson(outbound.exportToJson())
            config = tkm.vitamin.vpn.route.ProviderGeoAssets.xrayConfig(document, config, forTest)
        }
    }

    /** [dns]: the routing profile's own DNS, null for the global one; [settings] must be mapped with the same. */
    fun generator(
        routing: RoutingInput = RoutingInput.DEFAULT,
        settings: GeneratorSettings = SettingsMapper.generatorSettings(),
        dns: RouteDns? = null,
    ): ConfigGenerator = ConfigGenerator(DatabaseProfiles(), settings, SettingsMapper.buildContext(dns), routing)

    /**
     * The main config of [profile]; throws with the generator's message when it cannot be built. [deferRuleSets]
     * is GeneratorSettings.deferRuleSets, for a start the user let go without its rule-sets. A config that will run
     * leases its bridge ports to [ports] (ConfigGenerator.build). [route] is the routing profile of the profile's group.
     */
    fun buildMain(
        profile: ProxyEntity,
        deferRuleSets: Boolean = false,
        ports: PortLease? = null,
        route: RouteProfile = RouteManager.routeFor(profile.groupId),
    ): GeneratedConfig {
        val group = SagerDatabase.groupDao.getById(profile.groupId)
        val options = group?.subOptions
        if (options != null && options.routingProvider.isNotBlank() && options.providerRoutingEnabled &&
            tkm.vitamin.vpn.route.ProviderRouting.IMPORT_ALLOWED && route.id == RouteManager.current().id) {
            try {
                return buildMainWith(profile, deferRuleSets, ports, route)
            } catch (e: Exception) {
                // A provider profile that cannot be used must not cost the connection: the subscription's own
                // routing goes off and the client's takes over, as when it was never enabled. Kept on when the
                // profile fails anyway, as the provider's routing was not the cause then.
                group.subOptions = options.copy(providerRoutingEnabled = false)
                SagerDatabase.groupDao.update(group)
                val fallback = runCatching { buildMainWith(profile, deferRuleSets, ports, route) }
                if (fallback.isFailure) {
                    group.subOptions = options
                    SagerDatabase.groupDao.update(group)
                    throw e
                }
                moe.matsuri.nb4a.utils.CoreLog.write("[Warning] Happ / Incy routing of \"${group.name}\" is unavailable (${e.message}); turned off, the client's routing is used")
                return fallback.getOrThrow()
            }
        }
        return buildMainWith(profile, deferRuleSets, ports, route)
    }

    fun buildRuleTest(profile: ProxyEntity, route: RouteProfile, inbound: String): GeneratedConfig =
        buildMainWith(profile, deferRuleSets = false, ports = null, groupRoute = route, diagnostic = true, diagnosticInbound = inbound)

    private fun buildMainWith(profile: ProxyEntity, deferRuleSets: Boolean, ports: PortLease?, groupRoute: RouteProfile,
                              diagnostic: Boolean = false, diagnosticInbound: String = ""): GeneratedConfig {
        val (landing, front, groupName) = groupProxies(profile.groupId)
        val options = SagerDatabase.groupDao.getById(profile.groupId)?.subOptions
        // The group's own routing profile wins over the provider's routing; the global one gives way to it.
        val chosenRoute = groupRoute.takeIf { it.id != RouteManager.current().id && !it.is_raw }
        val bound = options?.takeIf {
            it.routingProvider.isNotBlank() && it.providerRoutingEnabled && tkm.vitamin.vpn.route.ProviderRouting.IMPORT_ALLOWED
        }
        val route = when {
            diagnostic -> groupRoute.copy()
            chosenRoute != null -> chosenRoute.copy()
            bound?.providerRouting == "off" -> tkm.vitamin.vpn.route.RouteProfile.defaultProfile()
            bound != null -> tkm.vitamin.vpn.route.ProviderRouting.profile(
                tkm.vitamin.vpn.outbound.json.JsonInput.parseObjectOrNull(bound.providerRouting) ?: tkm.vitamin.vpn.outbound.json.JsonObject(), bound.routingProvider)
            else -> RouteManager.current().copy()
        }
        // Provider routing below still wins over the routing profile's own DNS, which wins over Settings > DNS.
        val dns = route.activeDns()
        var settings = SettingsMapper.generatorSettings(dns).copy(
            deferRuleSets = deferRuleSets,
            // Only a config that will run has bridge ports to lease.
            bundledRuleSets = if (ports != null) BundledRuleSets.install() else emptySet(),
        )
        settings = when (diagnosticInbound) {
            "tun-in" -> settings.copy(vpnMode = true)
            "mixed-in", "http-in" -> settings.copy(vpnMode = false, mixedInboundEnabled = true)
            else -> settings
        }
        // The subscription's own apps (per-app-proxy) replace the user's app mode while its server runs.
        options?.takeUnless { it.providerIgnoreImport || !tkm.vitamin.vpn.route.ProviderRouting.IMPORT_ALLOWED }
            ?.providerApps?.let { tkm.vitamin.vpn.group.ProviderApps.fromJson(it) }?.let { apps ->
            settings = settings.copy(
                perAppEnabled = !apps.off, perAppBypass = apps.bypass, perAppPackages = apps.packages,
                perAppAllowedUids = if (apps.off) emptyList() else tkm.vitamin.vpn.outbound.config.VpnAppGuard.allowedUids(
                    tkm.vitamin.vpn.utils.PackageCache.snapshot().uidMap, apps.packages.toSet(), apps.bypass),
            )
        }
        var routing = SettingsMapper.routingInput(route)
        val fullJson = profile.outbound.isXrayFullConfig()
        val providerRouting=tkm.vitamin.vpn.route.ProviderRouting.stored(route)
        if (!diagnostic) tkm.vitamin.vpn.route.ProviderGeoAssets.dropInstalledCopies()
        val profiles = DatabaseProfiles(providerRouting?.second ?: tkm.vitamin.vpn.outbound.json.JsonObject(), diagnostic = diagnostic)
        providerRouting?.let { (_, document) ->
            if (fullJson) {
                val tunnel = tkm.vitamin.vpn.route.ProviderRouting.settings(document,settings)
                settings = settings.copy(remoteDns = tunnel.remoteDns, dnsPredefinedRules = tunnel.dnsPredefinedRules, fakeDns = false)
                routing = SettingsMapper.routingInput(tkm.vitamin.vpn.route.RouteProfile.defaultProfile())
            } else {
                // Geo resolution may switch a direct default to proxy when lost geo rules would leak traffic.
                val catalog = tkm.vitamin.vpn.route.ProviderGeoAssets.resolve(route, document, routing.catalog, localOnly = diagnostic)
                settings = tkm.vitamin.vpn.route.ProviderRouting.settings(document, settings)
                routing = RoutingInput(route, catalog, routing.selectors, routing.memberCheck)
            }
        }
        var context = SettingsMapper.buildContext(dns)
        moe.matsuri.nb4a.utils.CoreLog.write("[Info] "+DnsDiagnostics.summary(settings,providerRouting!=null))
        val generated = ConfigGenerator(profiles, settings, context, routing).build(profile.id, landing, front, ports, groupName)
        if (!generated.ok) error(generated.error ?: "config generation failed")
        return generated
    }

    /** One test config for every candidate at once, each under its own group's landing / front proxy. */
    fun buildTest(profileIds: List<Long>, ports: PortLease? = null): GeneratedConfig {
        val groups = HashMap<Long, Triple<Long, Long, String>>()
        val candidates = profileIds.map { id ->
            val groupId = SagerDatabase.proxyDao.getById(id)?.groupId ?: -1L
            val (landing, front, groupName) = groups.getOrPut(groupId) { groupProxies(groupId) }
            TestCandidate(id, landing, front, groupName)
        }
        val dns = RouteManager.customDns(DataStore.currentRouteId)
        val fallback = tkm.vitamin.vpn.route.ProviderRouting.stored(RouteManager.current())?.second
            ?: tkm.vitamin.vpn.outbound.json.JsonObject()
        return ConfigGenerator(DatabaseProfiles(fallback, forTest = true), SettingsMapper.generatorSettings(dns), SettingsMapper.buildContext(dns)).buildTest(candidates, ports)
    }

    fun buildChainStepTest(hops: List<Long>, groupId: Long, ports: PortLease): ChainStepBuild {
        val (landing, front, _) = groupProxies(groupId)
        val dns = RouteManager.customDns(DataStore.currentRouteId)
        val fallback = tkm.vitamin.vpn.route.ProviderRouting.stored(RouteManager.current())?.second
            ?: tkm.vitamin.vpn.outbound.json.JsonObject()
        return ConfigGenerator(
            DatabaseProfiles(fallback, forTest = true),
            SettingsMapper.generatorSettings(dns),
            SettingsMapper.buildContext(dns),
        ).buildChainStepTest(hops, landing, front, ports)
    }

    /** (landing_proxy_id, front_proxy_id, name) of a group, -1 when unset (any id <= 0 is "none"). */
    private fun groupProxies(groupId: Long): Triple<Long, Long, String> {
        val group: ProxyGroup = (if (groupId > 0) SagerDatabase.groupDao.getById(groupId) else null) ?: return Triple(-1L, -1L, "")
        val landing = group.landingProxyId.takeIf { it > 0 } ?: -1L
        val front = group.frontProxyId.takeIf { it > 0 } ?: -1L
        return Triple(landing, front, group.displayName())
    }
}
