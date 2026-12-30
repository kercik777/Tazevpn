package tkm.vitamin.vpn.bg

import tkm.vitamin.vpn.ktx.readableMessage
import tkm.vitamin.vpn.outbound.json.jsonObjectOf

/** :bg binder boundary for the pinned core's bounded, egress-protected scan bridge. */
object CoreScan {
    fun probe(sessionId: String, requestJson: String): String = runCatching {
        val running = CoreRuntime.running ?: return failure("scan requires a running core instance")
        running.instance.scanProbe(sessionId, requestJson)
    }.getOrElse { failure(it.readableMessage) }

    fun query(sessionId: String, afterSeq: Long): String = runCatching {
        val running = CoreRuntime.running ?: return failure("scan requires a running core instance")
        running.instance.queryScan(sessionId, afterSeq)
    }.getOrElse { failure(it.readableMessage) }

    fun stop(sessionId: String) {
        CoreRuntime.running?.instance?.stopScan(sessionId)
    }

    fun checkNetwork(targetsJson: String, timeoutMs: Long): String = runCatching {
        val running = CoreRuntime.running ?: return failure("scan requires a running core instance")
        running.instance.scanCheckNetwork(targetsJson, timeoutMs)
    }.getOrElse { failure(it.readableMessage) }

    private fun failure(message: String) = jsonObjectOf("error" to message).toCompact()
}
