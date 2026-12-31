package tkm.vitamin.vpn.bg.proto

import tkm.vitamin.vpn.outbound.Outbound
import java.util.concurrent.ConcurrentHashMap

/**
 * Profiles that exist only for the length of one test: an unsaved WARP endpoint, or a chain through an unsaved one.
 * Their ids are far below every stored one and mean nothing outside this process (the same idea as the hop ids an
 * import embeds in a chain).
 */
object TestOverrides {
    /** Below the markers -1 and the embedded hops (-(1L shl 40)) and the WARP check ids. */
    const val BASE = -(1L shl 44)

    private val profiles = ConcurrentHashMap<Long, Outbound>()

    fun put(id: Long, outbound: Outbound) {
        profiles[id] = outbound
    }

    fun get(id: Long): Outbound? = profiles[id]

    fun remove(id: Long) {
        profiles.remove(id)
    }

    fun clear() {
        profiles.clear()
    }
}
