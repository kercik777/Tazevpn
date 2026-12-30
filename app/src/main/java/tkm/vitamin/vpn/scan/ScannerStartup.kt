package tkm.vitamin.vpn.scan

import tkm.vitamin.vpn.database.MarkerEntity
import tkm.vitamin.vpn.database.SagerDatabase
import tkm.vitamin.vpn.ktx.Logs
import tkm.vitamin.vpn.ktx.runOnIoDispatcher

/**
 * The scanner's part of app start in the main process: IpListsRepo's leftover purge, initDB's default lists and their
 * migrations (Configs.cpp), then the list updater.
 */
object ScannerStartup {

    // MarkersRepo.h: "migration.*" marks a data migration as applied.
    const val MARKER_DEFAULT_IP_LISTS = "migration.default_ip_lists"
    const val MARKER_DEFAULT_RESOLVER_LISTS = "migration.default_resolver_lists"
    const val MARKER_WARP_MASQUE_RANGES = "migration.warp_masque_ranges"
    const val MARKER_LIST_SEEDS_NOV_2026 = "migration.list_seeds_2026_11"

    @JvmStatic
    fun start() {
        runOnIoDispatcher {
            try {
                ensureDefaults()
            } catch (e: Exception) {
                Logs.w("ScannerStartup", e)
            }
            IpListUpdater.schedule()
        }
    }

    private fun marked(key: String): Boolean = SagerDatabase.markerDao.get(key) != null

    private fun mark(key: String) {
        if (!marked(key)) SagerDatabase.markerDao.put(MarkerEntity(key, System.currentTimeMillis() / 1000))
    }

    /** Idempotent and blocking. */
    @JvmStatic
    fun ensureDefaults() {
        IpListsRepo.purgeLeftovers()
        // Once only, so lists the user deleted stay deleted.
        if (!marked(MARKER_DEFAULT_IP_LISTS)) {
            DefaultIpLists.ensureAll()
            mark(MARKER_DEFAULT_IP_LISTS)
            mark(MARKER_DEFAULT_RESOLVER_LISTS)
            mark(MARKER_WARP_MASQUE_RANGES)
            mark(MARKER_LIST_SEEDS_NOV_2026)
            return
        }
        if (!marked(MARKER_DEFAULT_RESOLVER_LISTS)) {
            DefaultIpLists.ensure(DefaultIpLists.IRAN_RESOLVERS_NAME)
            DefaultIpLists.ensure(DefaultIpLists.RUSSIA_RESOLVERS_NAME)
            mark(MARKER_DEFAULT_RESOLVER_LISTS)
        }
        if (!marked(MARKER_WARP_MASQUE_RANGES) && DefaultIpLists.migrateWarpMasqueRanges()) {
            mark(MARKER_WARP_MASQUE_RANGES)
        }
        if (!marked(MARKER_LIST_SEEDS_NOV_2026) && DefaultIpLists.migrateListSeedsNov2026()) {
            mark(MARKER_LIST_SEEDS_NOV_2026)
        }
    }
}
