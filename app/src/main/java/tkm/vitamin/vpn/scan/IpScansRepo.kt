package tkm.vitamin.vpn.scan

import tkm.vitamin.vpn.database.IpScanEntity
import tkm.vitamin.vpn.database.SagerDatabase
import tkm.vitamin.vpn.ktx.Logs
import tkm.vitamin.vpn.outbound.json.JsonInput
import java.util.concurrent.Callable

/** Persistence operations for saved IP scans; execution stays in the scan runner, not this repository. */
object IpScansRepo {
    private val dao get() = SagerDatabase.ipScanDao
    private val listDao get() = SagerDatabase.ipListDao

    private inline fun <T> guard(op: String, fallback: T, body: () -> T): T = try {
        body()
    } catch (e: Exception) {
        Logs.e("IpScansRepo.$op", e)
        fallback
    }

    private fun IpScanEntity.toModel(): IpScan {
        val scanConfig = ScanConfig()
        scanConfig.fromJson(JsonInput.parseObject(configJson))
        return IpScan(
            id = id,
            name = name,
            kind = IpScan.Kind.entries.firstOrNull { it.code == kind } ?: IpScan.Kind.Warp,
            baseListId = baseListId,
            resultListId = resultListId,
            config = scanConfig,
            status = IpScan.Status.of(status),
            mode = IpScan.Mode.of(mode),
            snapshotListId = snapshotListId,
            seed = seed,
            cursor = cursor,
            total = total,
            specHash = specHash,
            rescanSnapshotListId = rescanSnapshotListId,
            rescanCursor = rescanCursor,
            rescanTotal = rescanTotal,
            found = found,
            removed = removed,
            lastError = lastError,
            startedAt = startedAt,
            finishedAt = finishedAt,
        )
    }

    fun getAll(): List<IpScan> = guard("getAll", emptyList()) { dao.all().map { it.toModel() } }

    fun get(id: Long): IpScan? = guard("get", null) { dao.get(id)?.toModel() }

    /** Insert a new saved scan. Existing/progress-bearing scans must be updated through their narrow DAO operations. */
    fun create(scan: IpScan): Boolean {
        if (scan.id >= 0 || scan.name.isBlank()) return false
        return guard("create", false) {
            val now = System.currentTimeMillis() / 1000L
            val inserted = SagerDatabase.instance.runInTransaction(Callable {
                val order = dao.all().size + 1
                dao.insert(
                    IpScanEntity(
                        name = scan.name.trim(),
                        kind = scan.kind.code,
                        sortOrder = order,
                        baseListId = scan.baseListId,
                        resultListId = scan.resultListId,
                        configJson = scan.config.toJson().toCompact(),
                        status = scan.status.code,
                        mode = scan.mode.code,
                        snapshotListId = scan.snapshotListId,
                        seed = scan.seed,
                        cursor = scan.cursor,
                        total = scan.total,
                        specHash = scan.specHash,
                        rescanSnapshotListId = scan.rescanSnapshotListId,
                        rescanCursor = scan.rescanCursor,
                        rescanTotal = scan.rescanTotal,
                        found = scan.found,
                        removed = scan.removed,
                        lastError = scan.lastError,
                        startedAt = scan.startedAt,
                        finishedAt = scan.finishedAt,
                        createdAt = now,
                        updatedAt = now,
                    )
                )
            })
            if (inserted <= 0) false else {
                scan.id = inserted
                true
            }
        }
    }

    /** Rename does not write progress, so it is safe while another process is running the scan. */
    fun rename(id: Long, name: String): Boolean =
        id >= 0 && name.isNotBlank() && guard("rename", false) { dao.rename(id, name.trim()) > 0 }

    fun setResultList(id: Long, resultListId: Long): Boolean =
        id >= 0 && guard("setResultList", false) { dao.setResultList(id, resultListId) > 0 }

    fun saveInitialProgress(scan: IpScan): Boolean =
        scan.id >= 0 && guard("saveInitialProgress", false) {
            dao.saveInitialProgress(scan.id, scan.mode.code, scan.cursor, scan.total, scan.found, scan.removed) > 0
        }

    fun saveRescanProgress(scan: IpScan): Boolean =
        scan.id >= 0 && guard("saveRescanProgress", false) {
            dao.saveRescanProgress(scan.id, scan.mode.code, scan.rescanCursor, scan.rescanTotal, scan.found, scan.removed) > 0
        }

    fun saveStatus(id: Long, status: IpScan.Status, error: String = ""): Boolean =
        id >= 0 && guard("saveStatus", false) { dao.saveStatus(id, status.code, error) > 0 }

    fun beginInitial(id: Long, snapshotId: Long, resultListId: Long, seed: Long, total: Long, specHash: String): Boolean =
        id >= 0 && snapshotId >= 0 && resultListId >= 0 && guard("beginInitial", false) {
            dao.beginInitial(id, snapshotId, resultListId, seed, total, specHash, System.currentTimeMillis() / 1000L) > 0
        }

    fun finish(id: Long, status: IpScan.Status, error: String = ""): Boolean =
        id >= 0 && guard("finish", false) {
            dao.finish(id, status.code, error, if (status == IpScan.Status.Completed || status == IpScan.Status.Failed) System.currentTimeMillis() / 1000L else 0L) > 0
        }

    /** Update the stable order shown by a future scan-management screen. */
    fun updateOrder(idsInOrder: List<Long>) = guard("updateOrder", Unit) {
        if (idsInOrder.isNotEmpty()) {
            SagerDatabase.instance.runInTransaction {
                idsInOrder.forEachIndexed { index, id -> if (id >= 0) dao.setSortOrder(id, index + 1) }
            }
        }
    }

    /** Call once when a process takes ownership; stale Running records become resumable Paused records. */
    fun normalizeInterrupted() = guard("normalizeInterrupted", Unit) { dao.normalizeInterrupted() }

    /** Delete the scan and then reclaim only snapshots that are still detached after the DB transaction. */
    fun delete(id: Long): Boolean {
        if (id < 0) return false
        return guard("delete", false) {
            val (deleted, orphaned) = SagerDatabase.instance.runInTransaction(Callable {
                val exists = dao.get(id) != null
                if (exists) dao.delete(id)
                exists to if (exists) listDao.orphanedSnapshots() else emptyList()
            })
            orphaned.forEach { IpListsRepo.deleteIpList(it, onlyIfDetached = true) }
            deleted
        }
    }
}
