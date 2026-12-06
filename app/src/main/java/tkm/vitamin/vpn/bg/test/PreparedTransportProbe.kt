package tkm.vitamin.vpn.bg.test

import kotlinx.coroutines.launch

/** Carrier startup has its own deadline; the URL timeout starts only in [measure].
 * Leases keep an already running VPN alive and are released on stop or a partial startup failure. */
internal suspend fun <P, L : AutoCloseable, R> withPreparedTransports(
    plans: Iterable<P>, acquire: suspend (P) -> L, measure: suspend () -> R,
): R {
    val leases=mutableListOf<L>()
    try {
        for(plan in plans) leases.add(acquire(plan))
        return measure()
    } finally {
        leases.asReversed().forEach { it.close() }
    }
}

private val CLOSE_SCOPE=kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob()+kotlinx.coroutines.Dispatchers.IO)

/** A native client may take seconds to shut down. The pool keeps its session until it has, so nothing reuses it early,
 * while the next probe slot no longer waits for it. */
internal fun AutoCloseable.closedInBackground():AutoCloseable { val lease=this;return AutoCloseable { CLOSE_SCOPE.launch { lease.close() } } }

/** Keep independent native preparations bounded, while a slow one does not block the others. */
internal suspend fun <P> runIndependentProbes(
    profiles:List<P>,concurrency:Int,cancelled:()->Boolean,run:suspend (P)->Unit,
) = kotlinx.coroutines.coroutineScope {
    val gate=kotlinx.coroutines.sync.Semaphore(concurrency)
    for(profile in profiles) launch {
        gate.acquire()
        try { if(!cancelled()) run(profile) }
        finally { gate.release() }
    }
}
