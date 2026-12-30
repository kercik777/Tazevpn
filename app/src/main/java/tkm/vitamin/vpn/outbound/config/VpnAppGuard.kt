package tkm.vitamin.vpn.outbound.config

import tkm.vitamin.vpn.ktx.Logs
import tkm.vitamin.vpn.outbound.json.*

/**
 * Enforce app selection inside the core as well as Android's routing policy.
 *
 * The rule this adds is a wall: everything from the tunnel whose owner is known and not in the list is dropped, not
 * sent direct. That makes the list itself a piece of safety equipment - an empty list, or one that allows nothing but
 * this app, walls the tunnel off for the whole phone, and the person sees "connected, no internet". A listing that has
 * not loaded produces exactly that, so a list that does not look like the phone's is not enforced at all: Android's
 * own per-app routing still keeps the selection, and a tunnel that works is worth more than a guard that overreaches.
 */
object VpnAppGuard {

    /**
     * "Everything except the listed apps" leaves dozens of apps allowed on any real phone. Three or fewer means the
     * listing did not load, and the rule would reject every app but those few.
     */
    private const val MIN_BYPASS_ALLOWED = 3

    fun allowedUids(packages: Map<Int,List<String>>, selected: Set<String>, bypass: Boolean): List<Int> =
        packages.filter { (uid,names) -> uid>=0 && names.isNotEmpty() &&
            if(bypass) names.none { it in selected } else names.any { it in selected }
        }.keys.sorted()

    /** Whether the list describes the phone rather than a listing that has not loaded yet. */
    fun enforceable(allowedUids: List<Int>, ownUid: Int, bypass: Boolean): Boolean {
        val others = allowedUids.count { it != ownUid }
        if (others <= 0) return false
        return !bypass || others >= MIN_BYPASS_ALLOWED
    }

    fun apply(config: JsonObject, allowedUids: List<Int>, bypass: Boolean) {
        val ownUid = android.os.Process.myUid()
        if (!enforceable(allowedUids, ownUid, bypass)) {
            Logs.w("[VPN] per-app guard skipped: ${allowedUids.size} allowed uids, own $ownUid, bypass=$bypass")
            return
        }
        Logs.i("[VPN] per-app guard: ${allowedUids.size} allowed uids, bypass=$bypass, own $ownUid")
        val tunTags=config.array("inbounds").filterIsInstance<JsonObject>()
            .filter { it.string("type")=="tun" }.map { it.string("tag") }
        require(tunTags.none { it.isEmpty() }) { "Per-app VPN requires tagged TUN inbounds" }
        val route=config.obj("route").copy()
        val rules=JsonArray()
        for(tag in tunTags) {
            // Only a connection whose owner is known (every found owner has a package name) and is not chosen:
            // Android routes just the chosen apps into the tunnel anyway, while what has no owner at all (forwarded
            // VPN Hotspot clients, flows Android cannot attribute) must pass, or sharing and calls broke.
            rules.add(jsonObjectOf("type" to "logical","mode" to "and","rules" to JsonArray.of(
                jsonObjectOf("inbound" to tag),
                jsonObjectOf("package_name_regex" to JsonArray.of(".*")),
                jsonObjectOf("user_id" to JsonArray.of(*allowedUids.toTypedArray()),"invert" to true)
            ),"action" to "reject"))
        }
        for(rule in route.array("rules")) rules.add(rule)
        route["rules"]=rules
        route["find_process"]=true
        config["route"]=route
    }
}
