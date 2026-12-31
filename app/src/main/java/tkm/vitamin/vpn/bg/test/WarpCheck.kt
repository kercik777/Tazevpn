package tkm.vitamin.vpn.bg.test

import app.rawline.core.mobile.Mobile
import app.rawline.core.mobile.URLTestHandler
import tkm.vitamin.vpn.bg.CoreRuntime
import tkm.vitamin.vpn.bg.proto.CoreConfigs
import tkm.vitamin.vpn.bg.proto.TestOverrides
import tkm.vitamin.vpn.database.DataStore
import tkm.vitamin.vpn.database.SagerDatabase
import tkm.vitamin.vpn.ktx.Logs
import tkm.vitamin.vpn.ktx.readableMessage
import tkm.vitamin.vpn.outbound.Outbound
import tkm.vitamin.vpn.outbound.OutboundFactory
import tkm.vitamin.vpn.outbound.json.JsonArray
import tkm.vitamin.vpn.outbound.json.JsonInput
import tkm.vitamin.vpn.outbound.json.JsonObject
import tkm.vitamin.vpn.outbound.json.jsonObjectOf
import tkm.vitamin.vpn.outbound.types.AutoSelector
import tkm.vitamin.vpn.outbound.types.Chain
import tkm.vitamin.vpn.outbound.types.Custom
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * CheckWarp (warp.cpp): opens a page through a WARP that is not saved yet, either directly or behind the saved
 * server [serverId]. The profile is put where [CoreConfigs] looks for its ids ([TestOverrides]) and measured by the
 * same scoped URL test the latency tests use, so nothing is written to the database. Returns
 * {"latency": ms, "error": text}; no error means it connected.
 */
object WarpCheck {

    /** Below [TestOverrides.BASE], so a check id and a hop id never meet. */
    private val nextId = AtomicLong(TestOverrides.BASE)
    private val running = ConcurrentHashMap<String, Running>()

    private class Running(val testId: Long, val warpId: Long) {
        @Volatile var cancelled = false
        @Volatile var task: AutoCloseable? = null

        fun stop() {
            cancelled = true
            try {
                task?.close()
            } catch (e: Exception) {
                Logs.w(e)
            }
        }
    }

    /** Blocks the calling binder thread while the probe runs. */
    fun check(type: String, json: String, serverId: Long, checkId: String): String = try {
        run(type, json, serverId, checkId)
    } catch (e: Throwable) {
        Logs.w(e)
        failed(e.readableMessage)
    }

    /**
     * The same check for many candidates at once (the WARP finder): one test build, one probe box with the profiles
     * as its candidates, so a list of endpoints costs one core start instead of one each. Returns
     * {"results":[{"index": i, "latency": ms, "error": text}]} in the order of the request.
     */
    fun checkMany(requestsJson: String, checkId: String): String {
        try {
            val requests = JsonInput.parseValue(requestsJson) as? JsonArray ?: return failed("no candidates")
            val warps = ArrayList<Outbound>(requests.size)
            for (index in 0 until requests.size) {
                val item = requests[index] as? JsonObject ?: return failed("no candidates")
                val outbound = OutboundFactory.newByType(item.string("type"))
                if (outbound.invalid || !outbound.parseFromJson(item.obj("json"))) return failed("the WARP profile could not be built")
                warps.add(outbound)
            }
            if (warps.isEmpty()) return failed("no candidates")
            val ids = LongArray(warps.size)
            val state = Running(0L, 0L)
            running[checkId] = state
            try {
                warps.forEachIndexed { index, warp ->
                    ids[index] = nextId.decrementAndGet()
                    TestOverrides.put(ids[index], warp)
                }
                return measureMany(state, ids, warps)
            } finally {
                running.remove(checkId)
                ids.forEach { TestOverrides.remove(it) }
            }
        } catch (e: Throwable) {
            Logs.w(e)
            return failed(e.readableMessage)
        }
    }

    fun stop(checkId: String) {
        if (checkId.isEmpty()) return
        running.remove(checkId)?.stop()
    }

    private fun failed(error: String) = jsonObjectOf("error" to error.ifBlank { "no answer" }).toCompact()

    private fun run(type: String, json: String, serverId: Long, checkId: String): String {
        val warp = OutboundFactory.newByType(type)
        if (warp.invalid || !warp.parseFromJson(JsonInput.parseObject(json))) {
            return failed("the WARP profile could not be built")
        }
        val warpId = nextId.decrementAndGet()
        TestOverrides.put(warpId, warp)
        var testId = warpId
        if (serverId > 0) {
            val server = SagerDatabase.proxyDao.getById(serverId)?.outbound
            if (server == null) {
                TestOverrides.remove(warpId)
                return failed("the profile no longer exists")
            }
            if (!testable(server)) {
                TestOverrides.remove(warpId)
                return jsonObjectOf("unsupported" to true).toCompact()
            }
            // The unsaved endpoint behind the saved server: one chain, as the desktop builds it.
            val chain = Chain()
            chain.name = warp.displayName().takeIf { it.isNotBlank() } ?: "WARP"
            chain.list.add(serverId)
            chain.list.add(warpId)
            val chainId = nextId.decrementAndGet()
            TestOverrides.put(chainId, chain)
            testId = chainId
        }
        val state = Running(testId, warpId)
        running[checkId] = state
        try {
            return measure(state, warp)
        } finally {
            running.remove(checkId)
            TestOverrides.remove(testId)
            TestOverrides.remove(warpId)
        }
    }

    /** A chain or an auto selector is a plan of its own, and a full Xray config runs as a config: none is a WARP. */
    private fun testable(outbound: Outbound): Boolean {
        if (outbound.invalid || outbound is AutoSelector || outbound is Chain) return false
        return (outbound as? Custom)?.isFullConfig() != true
    }

    private fun measure(state: Running, warp: Outbound): String {
        val generated = CoreConfigs.buildTest(listOf(state.testId))
        if (!generated.ok) return failed(generated.error ?: "the WARP profile could not be built")
        generated.skipped[state.testId]?.let { return failed(it) }
        val probe = TestProbe.plan(generated).firstOrNull() ?: return failed("the WARP profile could not be built")
        val request = probe.request().apply {
            url = DataStore.testUrl.ifBlank { DEFAULT_URL }
            timeoutMs = TIMEOUT_MS
            maxConcurrency = 1
        }
        // A MASQUE endpoint opens its tunnel inside the probe box, so the first request carries the handshake.
        if (warp.isEndpoint()) probe.tagsOf(setOf(state.warpId)).forEach(request::addVPNEndpointTag)
        val latency = AtomicLong(-1L)
        val failure = StringBuilder()
        val done = CountDownLatch(1)
        val handler = object : URLTestHandler {
            override fun onResult(tag: String?, latencyMs: Int, error: String?) {
                if (error.isNullOrEmpty()) latency.set(latencyMs.toLong())
                else if (failure.length == 0) failure.append(error)
            }

            override fun onVPNStatus(tag: String?, connected: Boolean, state: String?, err: String?) = Unit

            override fun onDone() {
                done.countDown()
            }
        }
        val task = Mobile.startScopedURLTest(null, CoreRuntime.platform, request, handler)
        state.task = AutoCloseable { task.cancel() }
        if (!done.await((TIMEOUT_MS + START_ALLOWANCE_MS).toLong(), TimeUnit.MILLISECONDS)) {
            state.stop()
            if (state.cancelled) return failed("the check was stopped")
            return failed("no answer")
        }
        if (state.cancelled) return failed("the check was stopped")
        if (latency.get() < 0) return failed(failure.toString().ifBlank { "no answer" })
        return jsonObjectOf("latency" to latency.get()).toCompact()
    }

    private fun measureMany(state: Running, ids: LongArray, warps: List<Outbound>): String {
        val generated = CoreConfigs.buildTest(ids.toList())
        if (!generated.ok) return failed(generated.error ?: "the WARP profiles could not be built")
        val probe = TestProbe.plan(generated).firstOrNull() ?: return failed("the WARP profiles could not be built")
        val request = probe.request().apply {
            url = DataStore.testUrl.ifBlank { DEFAULT_URL }
            timeoutMs = TIMEOUT_MS
            maxConcurrency = ids.size.coerceIn(1, MAX_PARALLEL)
        }
        warps.forEachIndexed { index, warp ->
            if (warp.isEndpoint()) probe.tagsOf(setOf(ids[index])).forEach(request::addVPNEndpointTag)
        }
        val results = ConcurrentHashMap<Long, ProbeResult>()
        val done = CountDownLatch(1)
        val handler = object : URLTestHandler {
            override fun onResult(tag: String?, latencyMs: Int, error: String?) {
                val id = probe.profileOf(tag) ?: return
                results[id] = ProbeResult(id, latency = latencyMs, error = error.orEmpty())
            }

            override fun onVPNStatus(tag: String?, connected: Boolean, state: String?, err: String?) = Unit

            override fun onDone() {
                done.countDown()
            }
        }
        val task = Mobile.startScopedURLTest(null, CoreRuntime.platform, request, handler)
        state.task = AutoCloseable { task.cancel() }
        if (!done.await((TIMEOUT_MS + START_ALLOWANCE_MS).toLong(), TimeUnit.MILLISECONDS)) {
            state.stop()
            return failed(if (state.cancelled) "the check was stopped" else "no answer")
        }
        val array = JsonArray()
        ids.forEachIndexed { index, id ->
            val result = results[id]
            array.add(
                if (result == null) jsonObjectOf("index" to index, "error" to "no answer")
                else jsonObjectOf("index" to index, "latency" to result.latency, "error" to result.error)
            )
        }
        return jsonObjectOf("results" to array).toCompact()
    }

    private const val DEFAULT_URL = "https://www.gstatic.com/generate_204"
    private const val TIMEOUT_MS = 8_000
    private const val START_ALLOWANCE_MS = 10_000

    /** The finder's candidates run in one box, like a test batch. */
    private const val MAX_PARALLEL = 16
}
