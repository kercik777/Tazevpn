package tkm.vitamin.vpn.bg

import android.app.Service
import android.content.Intent
import android.os.IBinder
import tkm.vitamin.vpn.aidl.ICoreService
import tkm.vitamin.vpn.aidl.IChainStepCallback
import tkm.vitamin.vpn.bg.test.ChainStepRunner
import tkm.vitamin.vpn.aidl.ISubscriptionCallback
import tkm.vitamin.vpn.aidl.ITestSessionCallback
import tkm.vitamin.vpn.bg.test.ServiceTestRunner
import tkm.vitamin.vpn.bg.test.TestEngine
import tkm.vitamin.vpn.bg.test.TestSpec
import tkm.vitamin.vpn.group.SubscriptionQueue

// Always-bindable :bg host for the probe boxes, so the main process never loads the core.
class CoreService : Service() {

    private val binder = object : ICoreService.Stub() {

        override fun startTest(spec: TestSpec, cb: ITestSessionCallback): Int = TestEngine.start(spec, cb)

        override fun stopTests() = TestEngine.stop()

        override fun describeServiceChecks(): String = ServiceTestRunner.describe()

        override fun runningTestSession(): Int = TestEngine.runningSession()

        override fun startChainStepTest(hops: LongArray?, gid: Long, cb: IChainStepCallback?): Boolean =
            hops != null && cb != null && ChainStepRunner.start(hops.toList(), gid, cb)

        override fun stopChainStepTest() = TestEngine.stopExclusive()

        override fun refreshGroup(gid: Long, showDiff: Boolean) = SubscriptionQueue.refreshGroup(gid, showDiff)

        override fun refreshAll(onlyAllowed: Boolean) = SubscriptionQueue.refreshAll(onlyAllowed)

        override fun subscribeUrl(url: String, name: String?, autoUpdate: Boolean, allowInsecureRequests: Boolean): Long =
            SubscriptionQueue.subscribeUrl(url, name.orEmpty(), autoUpdate, allowInsecureRequests)

        override fun importUrl(url: String, gid: Long) = SubscriptionQueue.importUrl(url, gid)

        override fun importFile(path: String, gid: Long) = SubscriptionQueue.importFile(path, gid)

        override fun groupAction(gid: Long, action: String): String = SubscriptionQueue.groupAction(gid, action)

        override fun resolveProfiles(ids: LongArray?): String = SubscriptionQueue.resolveProfiles(ids?.toList().orEmpty())

        override fun registerSubscriptionCallback(cb: ISubscriptionCallback) = SubscriptionQueue.register(cb)

        override fun unregisterSubscriptionCallback(cb: ISubscriptionCallback) = SubscriptionQueue.unregister(cb)

        override fun warpRegister(
            tunnelType: String,
            proxy: String?,
            apiHosts: Array<String>?,
            useCurrent: Boolean,
            tlsFragment: Boolean,
            tlsRecordFragment: Boolean,
            tlsFragmentFallbackDelay: String?,
        ): String = WarpRegistration.register(
            tunnelType, proxy.orEmpty(), apiHosts ?: emptyArray(), useCurrent,
            tlsFragment, tlsRecordFragment, tlsFragmentFallbackDelay.orEmpty(),
        )

        override fun genQuicSignature(domain: String?): String = QuicSignature.generate(domain.orEmpty())

        override fun checkWarp(type: String?, json: String?, serverId: Long, checkId: String?): String =
            tkm.vitamin.vpn.bg.test.WarpCheck.check(type.orEmpty(), json.orEmpty(), serverId, checkId.orEmpty())

        override fun checkWarpMany(requestsJson: String?, checkId: String?): String =
            tkm.vitamin.vpn.bg.test.WarpCheck.checkMany(requestsJson.orEmpty(), checkId.orEmpty())

        override fun stopWarpCheck(checkId: String?) = tkm.vitamin.vpn.bg.test.WarpCheck.stop(checkId.orEmpty())

        override fun testRoute(requestJson: String?): String = RouteTester.test(requestJson.orEmpty())

        override fun scanProbe(sessionId: String?, requestJson: String?): String =
            CoreScan.probe(sessionId.orEmpty(), requestJson.orEmpty())

        override fun queryScan(sessionId: String?, afterSeq: Long): String = CoreScan.query(sessionId.orEmpty(), afterSeq)

        override fun stopScan(sessionId: String?) = CoreScan.stop(sessionId.orEmpty())

        override fun scanCheckNetwork(targetsJson: String?, timeoutMs: Long): String =
            CoreScan.checkNetwork(targetsJson.orEmpty(), timeoutMs)

        override fun captureDiagnostics(
            durationMs: Int,
            contention: Boolean,
            trace: Boolean,
            attachmentPaths: Array<String>?,
            outputPath: String?,
        ): String = CoreDiagnostics.capture(
            durationMs, contention, trace, attachmentPaths ?: emptyArray(), outputPath.orEmpty()
        )

        override fun stopDiagnostics() = CoreDiagnostics.stop()
    }

    override fun onCreate() {
        super.onCreate()
        CoreForeground.attach(this)
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int =
        CoreForeground.onStartCommand(this, startId)

    override fun onTimeout(startId: Int, fgsType: Int) = CoreForeground.onTimeout(this)

    override fun onDestroy() {
        CoreForeground.detach(this)
        super.onDestroy()
    }
}
