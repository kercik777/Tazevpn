package tkm.vitamin.vpn.scan

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.security.SecureRandom
import tkm.vitamin.vpn.database.ProfileManager
import tkm.vitamin.vpn.outbound.BuildContext
import tkm.vitamin.vpn.outbound.types.Dnstt
import tkm.vitamin.vpn.outbound.types.MasterDns
import tkm.vitamin.vpn.outbound.types.XrayVless

/**
 * Runs resumable, bounded probes against a frozen IP-list snapshot through the active core: TCP reachability, a DNS
 * tunnelling profile's own handshake, or the WARP WireGuard handshake of the stored identity.
 */
object IpScanRunner {
    private const val PAGE_ENTRIES = 128
    private const val DEFAULT_CHUNK_TARGETS = 128
    private const val DEFAULT_TIMEOUT_MS = 2_000L
    private const val DEFAULT_DNS_TIMEOUT_MS = 5_000L
    private const val DEFAULT_WARP_TIMEOUT_MS = 1_500L

    /** Handshakes one endpoint gets, the core's default: a WARP edge that drops the first initiation often answers. */
    private const val WARP_ATTEMPTS = 3

    class Outcome(@JvmField val status: IpScan.Status, @JvmField val cursor: Long, @JvmField val total: Long, @JvmField val error: String = "")

    /** Initial pass only. Rescan and WARP-specific handshake policy are handled by separate flows. */
    suspend fun runInitial(
        scanId: Long,
        sessionId: String,
        chunkTargets: Int = DEFAULT_CHUNK_TARGETS,
        timeoutMs: Long = 0L,
        fallbackPort: Int? = null,
    ): Outcome = withContext(Dispatchers.IO) {
        var scan = IpScansRepo.get(scanId) ?: return@withContext Outcome(IpScan.Status.Failed, 0, 0, "scan no longer exists")
        if (scanId < 0 || sessionId.isBlank()) return@withContext Outcome(IpScan.Status.Failed, scan.cursor, scan.total, "invalid scan request")
        if (scan.status == IpScan.Status.Running) return@withContext Outcome(scan.status, scan.cursor, scan.total, "scan is already running")
        if (scan.status == IpScan.Status.Completed) return@withContext Outcome(scan.status, scan.cursor, scan.total, "scan is already complete")
        val warpIdentity = if (scan.kind == IpScan.Kind.Warp) {
            WarpScanIdentity.current()
                ?: return@withContext fail(scan, "the WARP handshake scan needs a complete WireGuard WARP identity; generate or switch WARP to WireGuard first")
        } else null
        val dnsSettings = if (scan.kind == IpScan.Kind.Resolver) {
            try {
                resolverDnsSettings(scan)
            } catch (e: Exception) {
                return@withContext fail(scan, e.message ?: "could not prepare the resolver probe")
            }
        } else null
        val effectiveTimeoutMs = if (timeoutMs > 0) {
            timeoutMs
        } else when {
            dnsSettings != null -> DEFAULT_DNS_TIMEOUT_MS
            warpIdentity != null -> DEFAULT_WARP_TIMEOUT_MS
            else -> DEFAULT_TIMEOUT_MS
        }
        val warpSettings = warpIdentity?.let {
            IpScanProbe.WarpSettings(it.json, it.digest, it.port, WARP_ATTEMPTS, effectiveTimeoutMs)
        }
        val effectiveFallbackPort = fallbackPort ?: when {
            dnsSettings != null -> 53
            warpIdentity != null -> warpIdentity.port
            else -> 443
        }
        val probeFingerprint = "${dnsSettings?.protocol.orEmpty()}|${dnsSettings?.level.orEmpty()}|${dnsSettings?.configJson.orEmpty()}|$effectiveFallbackPort|${effectiveTimeoutMs.coerceIn(100, 60_000)}|${warpSettings?.digest.orEmpty()}"
        val specHash = scan.config.targetSpecHash(scan.baseListId, scan.kind.code, probeFingerprint)
        val resume = (scan.status == IpScan.Status.Paused || scan.status == IpScan.Status.Failed) && scan.snapshotListId >= 0 &&
            scan.resultListId >= 0 && scan.mode == IpScan.Mode.Initial && scan.specHash == specHash && scan.cursor >= 0 &&
            (scan.total == 0L || scan.cursor < scan.total) &&
            IpListsRepo.getIpListHeader(scan.snapshotListId) != null && IpListsRepo.getIpListHeader(scan.resultListId) != null

        if (!resume) {
            if (scan.status != IpScan.Status.Idle && scan.status != IpScan.Status.Failed) {
                return@withContext Outcome(scan.status, scan.cursor, scan.total, "scan cannot be restarted from its current state")
            }
            if (IpListsRepo.getIpListHeader(scan.baseListId) == null) {
                return@withContext fail(scan, "base IP list no longer exists")
            }
            val previousSnapshotId = scan.snapshotListId
            val previousResultId = scan.resultListId
            val snapshot = IpListsRepo.createScanSnapshot(scan.baseListId, scan.id, "${scan.name} snapshot")
                ?: return@withContext fail(scan, "could not create a stable scan snapshot")
            val result = IpListsRepo.createScanResult(scan.id, "${scan.name} results")
            if (result == null) {
                IpListsRepo.detachIpList(snapshot.id)
                IpListsRepo.deleteIpList(snapshot.id, onlyIfDetached = true)
                return@withContext fail(scan, "could not create scan result list")
            }
            val seed = if (scan.seed == 0L) SecureRandom().nextLong() else scan.seed
            scan.seed = seed
            scan.mode = IpScan.Mode.Initial
            scan.specHash = specHash
            scan.snapshotListId = snapshot.id
            scan.resultListId = result.id
            scan.total = 0
            if (!IpScansRepo.beginInitial(scan.id, snapshot.id, result.id, seed, 0L, specHash)) {
                IpListsRepo.detachIpList(snapshot.id)
                IpListsRepo.deleteIpList(snapshot.id, onlyIfDetached = true)
                IpListsRepo.detachIpList(result.id)
                IpListsRepo.deleteIpList(result.id, onlyIfDetached = true)
                return@withContext fail(scan, "could not persist initial scan state")
            }
            listOf(previousSnapshotId, previousResultId)
                .filter { it >= 0 && it != snapshot.id && it != result.id }
                .distinct()
                .forEach { oldId ->
                    IpListsRepo.detachIpList(oldId)
                    IpListsRepo.deleteIpList(oldId, onlyIfDetached = true)
                }
            scan.status = IpScan.Status.Running
            scan.cursor = 0
            scan.total = 0
            scan.found = 0
            scan.startedAt = System.currentTimeMillis() / 1000L
        } else {
            scan.status = IpScan.Status.Running
            if (!IpScansRepo.saveStatus(scan.id, IpScan.Status.Running)) {
                return@withContext Outcome(IpScan.Status.Paused, scan.cursor, scan.total, "could not resume scan")
            }
        }

        try {
            val snapshotHeader = IpListsRepo.getIpListHeader(scan.snapshotListId)
                ?: return@withContext fail(scan, "scan snapshot no longer exists")
            val snapshotEntries = snapshotHeader.entryCount
            if (IpListsRepo.entryCount(scan.snapshotListId) != snapshotEntries) {
                return@withContext fail(scan, "could not read the complete scan snapshot")
            }
            val pageCount = (snapshotEntries.toLong() + PAGE_ENTRIES - 1) / PAGE_ENTRIES
            val pages = ArrayList<Pair<Int, Long>>(minOf(pageCount, 4096L).toInt())
            var total = 0L
            for (page in 0 until pageCount) {
                currentCoroutineContext().ensureActive()
                val entryOffset = (page * PAGE_ENTRIES).toInt()
                val expectedEntries = minOf(PAGE_ENTRIES, snapshotEntries - entryOffset)
                val entries = IpListsRepo.getEntries(scan.snapshotListId, entryOffset, PAGE_ENTRIES)
                if (entries.size != expectedEntries) return@withContext fail(scan, "could not read the complete scan snapshot")
                val countRequest = IpScanProbe.request(scan, entries, 0, 0, effectiveTimeoutMs, effectiveFallbackPort, dnsSettings, warpSettings)
                val counted = IpScanProbe.probe(sessionId, countRequest)
                if (counted.error.isNotEmpty()) return@withContext fail(scan, counted.error)
                if (counted.total > Long.MAX_VALUE - total) return@withContext fail(scan, "scan target count exceeds the database limit")
                pages.add(entryOffset to counted.total)
                total += counted.total
            }
            if (scan.cursor > total) return@withContext fail(scan, "saved scan cursor exceeds its target set")
            scan.total = total
            if (scan.cursor == 0L && !IpScansRepo.saveInitialProgress(scan.apply { this.total = total })) {
                return@withContext fail(scan, "could not save scan target count")
            }

            val stopAfter = scan.config.stopAfter.coerceAtLeast(0)
            val initialResultHeader = IpListsRepo.getIpListHeader(scan.resultListId)
                ?: return@withContext fail(scan, "scan result list no longer exists")
            scan.found = initialResultHeader.entryCount
            if (stopAfter > 0 && scan.found >= stopAfter) {
                if (!IpScansRepo.saveInitialProgress(scan)) {
                    return@withContext pause(scan, sessionId, "could not save scan progress")
                }
                if (!IpScansRepo.finish(scan.id, IpScan.Status.Completed)) {
                    return@withContext pause(scan, sessionId, "could not save completed scan status")
                }
                scan.status = IpScan.Status.Completed
                return@withContext Outcome(scan.status, scan.cursor, scan.total)
            }

            var pageStart = 0L
            for ((entryOffset, pageTotal) in pages) {
                currentCoroutineContext().ensureActive()
                val pageEnd = pageStart + pageTotal
                if (scan.cursor >= pageEnd) {
                    pageStart = pageEnd
                    continue
                }
                val entries = IpListsRepo.getEntries(scan.snapshotListId, entryOffset, PAGE_ENTRIES)
                val expectedEntries = minOf(PAGE_ENTRIES, snapshotEntries - entryOffset)
                if (entries.size != expectedEntries) return@withContext pause(scan, sessionId, "could not read the complete scan snapshot")
                var pageCursor = (scan.cursor - pageStart).coerceAtLeast(0)
                while (pageCursor < pageTotal) {
                    currentCoroutineContext().ensureActive()
                    val requestedChunk = chunkTargets.coerceIn(1, 4096).toLong()
                    val remainingHits = if (stopAfter > 0) (stopAfter - scan.found).coerceAtLeast(1).toLong() else Long.MAX_VALUE
                    val amount = minOf(requestedChunk, pageTotal - pageCursor, remainingHits).toInt()
                    val request = IpScanProbe.request(scan, entries, pageCursor, amount, effectiveTimeoutMs, effectiveFallbackPort, dnsSettings, warpSettings)
                    val batch = IpScanProbe.probe(sessionId, request)
                    if (batch.error.isNotEmpty()) return@withContext pause(scan, sessionId, batch.error)
                    val chunkEnd = pageCursor + amount
                    if (batch.aborted || batch.nextCursor <= pageCursor) {
                        return@withContext pause(scan, sessionId, "scan probe stopped before the chunk completed")
                    }
                    if (batch.nextCursor > pageTotal || batch.nextCursor > chunkEnd ||
                        batch.results.size.toLong() != batch.nextCursor - pageCursor
                    ) {
                        return@withContext pause(scan, sessionId, "scan probe returned an invalid cursor or result count")
                    }
                    val hits = batch.results.asSequence()
                        .filter { it.passed && it.address.isNotEmpty() }
                        .map { IpListEntry(it.address, if (it.port > 0) it.port else it.probePort, it.latencyMs, -1) }
                        .toList()
                    var appended = 0
                    if (hits.isNotEmpty()) {
                        val resultHeader = IpListsRepo.getIpListHeader(scan.resultListId)
                            ?: return@withContext fail(scan, "scan result list no longer exists")
                        appended = IpListsRepo.upsertEntries(scan.resultListId, hits)
                        if (appended < 0 || appended > Int.MAX_VALUE - scan.found) {
                            return@withContext pause(scan, sessionId, "scan hit count exceeds the database limit")
                        }
                        val afterWrite = IpListsRepo.getIpListHeader(scan.resultListId)
                        if (afterWrite == null || afterWrite.entryCount - resultHeader.entryCount != appended) {
                            return@withContext pause(scan, sessionId, "could not persist scan results")
                        }
                        // The list is the durable unique-result ledger. Deriving found from its row count makes a
                        // crash after result insertion but before cursor checkpoint safe to replay.
                        scan.found = afterWrite.entryCount
                    }
                    pageCursor = batch.nextCursor
                    scan.cursor = pageStart + pageCursor
                    scan.total = total
                    if (!IpScansRepo.saveInitialProgress(scan)) return@withContext pause(scan, sessionId, "could not save scan progress")
                    if (stopAfter > 0 && scan.found >= stopAfter) {
                        if (!IpScansRepo.finish(scan.id, IpScan.Status.Completed)) {
                            return@withContext pause(scan, sessionId, "could not save completed scan status")
                        }
                        scan.status = IpScan.Status.Completed
                        return@withContext Outcome(scan.status, scan.cursor, scan.total)
                    }
                }
                pageStart = pageEnd
            }
            if (!IpScansRepo.finish(scan.id, IpScan.Status.Completed)) {
                return@withContext pause(scan, sessionId, "could not save completed scan status")
            }
            scan.status = IpScan.Status.Completed
            Outcome(scan.status, scan.cursor, scan.total)
        } catch (e: CancellationException) {
            withContext(NonCancellable + Dispatchers.IO) {
                try {
                    IpScanProbe.stop(sessionId)
                } catch (_: Exception) {
                    // The :bg bridge may already be gone; checkpointing Paused is still the durable recovery path.
                }
                IpScansRepo.finish(scan.id, IpScan.Status.Paused, "scan paused")
            }
            throw e
        } catch (e: Exception) {
            pause(scan, sessionId, e.message ?: "scan failed")
        }
    }

    private fun resolverDnsSettings(scan: IpScan): IpScanProbe.DnsSettings {
        val profileId = scan.config.resolverProfileId
        require(profileId > 0) { "choose a DNS tunnel profile for this resolver scan" }
        val profile = ProfileManager.getProfile(profileId) ?: error("resolver profile no longer exists")
        return when (val outbound = profile.outbound) {
            is Dnstt -> {
                require(!outbound.resolvers.hasIpList()) { "resolver scans do not support profile resolver IP lists yet" }
                val built = outbound.build(BuildContext.DEFAULT)
                check(built.ok) { built.error.ifBlank { "could not build resolver profile" } }
                IpScanProbe.DnsSettings("dnstt", built.json.toCompact(), "handshake")
            }
            is MasterDns -> {
                require(!outbound.resolvers.hasIpList()) { "resolver scans do not support profile resolver IP lists yet" }
                val built = outbound.build(BuildContext.DEFAULT)
                check(built.ok) { built.error.ifBlank { "could not build resolver profile" } }
                IpScanProbe.DnsSettings("masterdns", built.json.toCompact(), "quick")
            }
            is XrayVless -> {
                val stream = outbound.streamSetting
                require(stream.isXdns()) { "selected Xray profile does not use XDNS" }
                require(!stream.xdnsResolvers.hasIpList()) { "resolver scans do not support XDNS resolver IP lists yet" }
                IpScanProbe.DnsSettings("xdns", IpScanProbe.xdnsConfig(stream.finalmask), "poll")
            }
            else -> error("resolver scans support DNSTT, VayDNS, MasterDNS, and XDNS profiles")
        }
    }

    private suspend fun fail(scan: IpScan, message: String): Outcome {
        IpScansRepo.finish(scan.id, IpScan.Status.Failed, message)
        return Outcome(IpScan.Status.Failed, scan.cursor, scan.total, message)
    }

    private suspend fun pause(scan: IpScan, sessionId: String, message: String): Outcome {
        runCatching { IpScanProbe.stop(sessionId) }
        IpScansRepo.finish(scan.id, IpScan.Status.Paused, message)
        return Outcome(IpScan.Status.Paused, scan.cursor, scan.total, message)
    }
}
