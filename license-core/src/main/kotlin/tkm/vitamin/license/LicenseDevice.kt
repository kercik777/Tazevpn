package tkm.vitamin.license

import android.os.Build
import java.security.MessageDigest
import java.util.Locale

/**
 * The code that names this phone for a key.
 *
 * It is made of the phone's own hardware fields - brand, model, board and the rest - and never of anything the app
 * brings with it. `ANDROID_ID` used to be the code, and it is scoped to the app's signing key: a build signed with
 * another key (a CI run without the release keystore makes a throwaway one every time) sees a different
 * `ANDROID_ID`, so every key issued before matched nothing and the app answered "the key was issued for another
 * device". The hardware fields do not depend on the app, so a key keeps working after an update, a reinstall and a
 * change of signing key.
 *
 * The trade-off is honest: two phones of the same model share a code.
 */
object LicenseDevice {

    /** The code is 16 hex characters, the same shape as [LicenseKeys.newDeviceCode]. */
    const val LENGTH = 16

    /** This phone's code: the hardware identity, lower-cased and hashed so that it is short enough to type. */
    fun hardwareCode(): String = code(
        Build.BRAND,
        Build.MANUFACTURER,
        Build.MODEL,
        Build.DEVICE,
        Build.BOARD,
        Build.HARDWARE,
        Build.PRODUCT,
    )

    /** The first [LENGTH] hex characters of SHA-256 over [parts], each trimmed and lower-cased. */
    fun code(vararg parts: String): String {
        val text = parts.joinToString("\u0000") { it.trim().lowercase(Locale.US) }
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        return buildString(LENGTH) {
            for (index in 0 until LENGTH / 2) append(String.format(Locale.US, "%02x", digest[index]))
        }
    }
}
