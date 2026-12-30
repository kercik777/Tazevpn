package tkm.vitamin.vpn.utils

import android.content.Context
import java.io.File

object Abi {
    /** The ABI of the installed split: the extracted native library directory (useLegacyPackaging) names it. */
    fun installed(context: Context): String? {
        val directory = context.applicationInfo.nativeLibraryDir ?: return null
        return when (File(directory).name) {
            "arm64" -> "arm64-v8a"
            "arm" -> "armeabi-v7a"
            "x86_64" -> "x86_64"
            "x86" -> "x86"
            else -> null
        }
    }
}
