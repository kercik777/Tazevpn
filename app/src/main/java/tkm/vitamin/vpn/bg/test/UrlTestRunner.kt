package tkm.vitamin.vpn.bg.test

import tkm.vitamin.vpn.bg.CoreRuntime
import tkm.vitamin.vpn.bg.proto.CoreConfig
import tkm.vitamin.vpn.bg.proto.exitsThroughVpn
import tkm.vitamin.vpn.database.ProfileManager
import tkm.vitamin.vpn.database.DataStore
import tkm.vitamin.vpn.database.ProxyEntity
import tkm.vitamin.vpn.ktx.readableMessage
import tkm.vitamin.vpn.ktx.Logs
import app.rawline.core.mobile.Mobile
import app.rawline.core.mobile.TestRequest
import app.rawline.core.mobile.URLTestHandler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicBoolean

/**
 * URL latency tests (runUrlProbe, TestRunner.cpp:159-232): results stream as the core reports them, then a failed
 * OpenVPN/OpenConnect profile whose tunnel the core reports up is reported again as Connect OK.
 */
internal class UrlTestRunner(session: TestSession) : LatencySweep(session) {

    override suspend fun run(profiles:List<ProxyEntity>) = coroutineScope {
        val (native,regular)=profiles.partition { it.type in NATIVE_TYPES }
        launch {
            // Ordinary profiles share a test build of up to TEST_BATCH_SIZE and the core probes them
            // `test_concurrent` at a time, as the desktop's kTestBatchSize does (TestRunner.cpp:21). A build
            // per profile made a large subscription a core start per server, hours long and one lane wide.
            super.run(regular)
        }
        // Each carrier gets its own HTTP probe: one slow start cannot stall a batch,
        // and one unreachable carrier cannot fail the shared box of its neighbours.
        runIndependentProbes(native,MAX_PARALLEL_PROBES,{ session.cancelled }) { profile ->
            runRelay(profile)
        }
    }

    private val relayTimeoutMs = DataStore.relayTestTimeoutMs.toLong()

    /** What a MASQUE endpoint needs on top of the URL timeout: the QUIC or TCP handshake, the CONNECT-IP stream and the first request. */
    private val ENDPOINT_START_ALLOWANCE_MS = 12_000

    /** A batch is at least as wide as the user's concurrency, so a setting of 300 runs 300 profiles at once. */
    override val batchSize: Int get() = session.options.concurrency.coerceIn(TEST_BATCH_SIZE, MAX_TEST_CONCURRENCY)

    private suspend fun runRelay(profile: ProxyEntity) {
        val completed = withTimeoutOrNull(relayTimeoutMs) {
            super.run(listOf(profile))
            true
        }
        if (completed == null) report(listOf(ProbeResult(profile.id, error = "Relay test timed out")))
    }

    override suspend fun measure(probe: TestProbe, batch: List<ProxyEntity>, emit: (ProbeResult) -> Unit) {
        // One plain profile gets a second, independent HTTP try after a transient DNS or connection failure. Account
        // negotiation is never repeated, and a successful dial is never turned into a latency result by the retry.
        if (probe.profileIds.size == 1 && probe.carrierPlans.isEmpty() && batch.none { it.isVpnProfile() }) {
            val first = AtomicReference<ProbeResult?>(null)
            measureOnce(probe, batch) { first.set(it) }
            val result = first.get() ?: return
            if (!session.cancelled && retryUrlFailure(result.error)) {
                delay(250)
                if (!session.cancelled) measureOnce(probe, batch) { first.set(it) }
            }
            if (!session.cancelled) emit(first.get() ?: result)
            return
        }
        measureOnce(probe, batch, emit)
    }

    private suspend fun measureOnce(probe: TestProbe, batch: List<ProxyEntity>, emit: (ProbeResult) -> Unit) {
        val accepting = AtomicBoolean(true)
        val timeout = session.options.timeoutMs
        try {
            awaitScopedUrlProbe(urlProbeBudgetMs(probe.profileIds.size, session.options.concurrency, timeout)) { done ->
                startScoped(probe, batch, { if (accepting.get()) emit(it) }, done)
            }
        } catch (_: ProbeDeadlineExceeded) {
            accepting.set(false)
            Logs.w("HTTP probe deadline exceeded for ${probe.profileIds.size} profiles")
            probe.profileIds.forEach { emit(ProbeResult(it, error = "HTTP test timed out")) }
        } finally {
            accepting.set(false)
        }
    }

    override fun start(probe: TestProbe, batch: List<ProxyEntity>, emit: (ProbeResult) -> Unit, done: () -> Unit) {
        startScoped(probe, batch, emit, done)
    }

    private fun startScoped(probe: TestProbe, batch: List<ProxyEntity>, emit: (ProbeResult) -> Unit, done: () -> Unit): AutoCloseable {
        val request = probe.request().apply {
            url = session.options.url
            // As on the desktop: the configured timeout, and the core gives the unmeasured first request 5 s more for the tunnel.
            // An endpoint profile (MASQUE) opens its whole tunnel inside the probe box on that first request, so the
            // plain URL timeout measures the handshake too and is raised by what a MASQUE start costs.
            val endpointAllowance = if (batch.any { it.isEndpoint() }) ENDPOINT_START_ALLOWANCE_MS else 0
            timeoutMs = if (probe.carrierPlans.isNotEmpty()) relayTimeoutMs.toInt()
                else session.options.timeoutMs + endpointAllowance
            maxConcurrency = session.options.concurrency
        }
        // The probe box closes with the test, so the verdict is asked for up front (TestRunner.cpp:171-176).
        probe.tagsOf(batch.filter { it.isVpnProfile() }.mapTo(HashSet()) { it.id }).forEach(request::addVPNEndpointTag)
        val task = Mobile.startScopedURLTest(null, CoreRuntime.platform, request, Handler(probe::profileOf, emit, done))
        return AutoCloseable { task.cancel() }
    }

    override fun report(results: List<ProbeResult>) = session.reportUrl(results)

    /** BuildTestConfig marks it SetLatency(-1): a failed test with the generator's reason. */
    override fun invalid(profileId: Long, reason: String) = ProbeResult(profileId, error = reason)

    /** url_test_current (mainwindow_view.cpp:405-433): the running instance's `proxy` exit, shown and never stored. */
    suspend fun runCurrent(running: CoreRuntime.RunningCore?) {
        if (running == null) {
            session.reportCurrentUrl(ProbeResult(0L, error = ERROR_NOT_RUNNING))
            return
        }
        val nativeCurrent=ProfileManager.getProfile(running.profileId)?.type in NATIVE_TYPES
        val request = TestRequest().apply {
            testCurrent = true
            url = session.options.url
            timeoutMs = if (nativeCurrent) relayTimeoutMs.toInt() else session.options.timeoutMs
            maxConcurrency = 1
            if (exitsThroughVpn(ProfileManager.getProfile(running.profileId))) addVPNEndpointTag(CoreConfig.TAG_PROXY)
        }
        // The last emitted result wins: the verdict comes after the failure it replaces.
        val result = AtomicReference(ProbeResult(running.profileId, error = ERROR_NO_RESULT))
        try {
            suspend fun measureCurrent() = TestTags.holding(listOf(TestTags.CURRENT)) {
                // Match the desktop native-current path: warm one HTTP connection,
                // then report the second request. Neither request restarts the transport.
                if (nativeCurrent) {
                    awaitScopedUrlProbe(urlProbeBudgetMs(1, 1, request.timeoutMs)) { done ->
                        val task = Mobile.startScopedURLTest(running.instance,CoreRuntime.platform,request,
                            Handler({ running.profileId },result::set,done))
                        AutoCloseable { task.cancel() }
                    }
                    if(result.get().error.isNotEmpty()) return@holding
                }
                awaitScopedUrlProbe(urlProbeBudgetMs(1, 1, request.timeoutMs)) { done ->
                    val task = Mobile.startScopedURLTest(
                        running.instance, CoreRuntime.platform, request,
                        Handler({ running.profileId }, result::set, done),
                    )
                    AutoCloseable { task.cancel() }
                }
            }
            if (nativeCurrent) {
                val completed = withTimeoutOrNull(relayTimeoutMs) { measureCurrent(); true }
                if (completed == null) result.set(ProbeResult(running.profileId, error = "Relay test timed out"))
            } else measureCurrent()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            result.set(ProbeResult(running.profileId, error = e.readableMessage))
        }
        session.reportCurrentUrl(result.get())
    }

    /**
     * Emits every result; once they are in, a failed (not aborted) VPN profile whose tunnel is up is emitted again with
     * the verdict (applyUrlResult's vpnConnected, TestRunner.cpp:127-142).
     */
    private class Handler(
        private val profileOf: (String?) -> Long?,
        private val emit: (ProbeResult) -> Unit,
        private val done: () -> Unit,
    ) : URLTestHandler {
        // Results may land on another Go thread than the verdicts.
        private val failures = ConcurrentHashMap<String, ProbeResult>()

        override fun onResult(tag: String?, latencyMs: Int, error: String?) = guarded {
            val id = profileOf(tag) ?: return@guarded
            val result = ProbeResult(id, latency = latencyMs, error = error.orEmpty())
            if (tag != null && result.error.isNotEmpty() && !ProxyEntity.isTestAborted(result.error)) {
                failures[tag] = result
            }
            emit(result)
        }

        override fun onVPNStatus(tag: String?, connected: Boolean, state: String?, err: String?) = guarded {
            val failure = failures.remove(tag.orEmpty()) ?: return@guarded
            if (connected) {
                emit(ProbeResult(failure.profileId, failure.latency, error = failure.error, connectOnly = true))
            }
        }

        override fun onDone() = guarded(done)
    }

    companion object {
        /** The core's errInstanceNotRunning text. */
        const val ERROR_NOT_RUNNING = "instance is not running"

        /** Profiles backed by a native client process instead of a sing-box outbound. */
        val NATIVE_TYPES = listOf("openflux","openfluxkey","olcrtc","dnstt","vaydns","slipstream","masterdns","cottendns","soar","s3bypass","aivpn","sstp")
    }
}
