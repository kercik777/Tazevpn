package tkm.vitamin.vpn.bg

import java.io.Closeable

interface AbstractInstance : Closeable {

    fun launch()

}