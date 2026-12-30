package tkm.vitamin.license

import android.util.Base64
import java.security.SecureRandom

/**
 * The scrambling of an address the app carries: the text as UTF-8, every byte XORed with a key of its own, the result
 * written as Base64 and cut into pieces that stand apart in the sources.
 *
 * The KeyGen app makes a secret and writes the constants; this app only reads them. One implementation for both sides,
 * so what the tool produces is exactly what the build decodes.
 *
 * This is not secrecy from someone who reads the code — a client always carries what it needs to reach its
 * addresses, and the phone shows them to any proxy on the way. It is the difference between an address lying in the
 * open (a `strings` of the APK finds it, a search through the sources finds it) and one that has to be deliberately
 * decoded.
 */
object SecretStrings {

    /** Bytes in a key: random per secret, so the same address never comes out the same way twice. */
    const val KEY_BYTES = 16

    /** A fresh key for a secret. [random] is for a test that has to repeat, never for a real one. */
    fun newKey(random: SecureRandom = SecureRandom()): ByteArray = ByteArray(KEY_BYTES).also(random::nextBytes)

    /** Base64(XOR(text, key)): what the constants of a built app carry. */
    fun encode(text: String, key: ByteArray): String {
        require(key.isNotEmpty()) { "the key is empty" }
        val bytes = text.toByteArray(Charsets.UTF_8)
        for (index in bytes.indices) {
            bytes[index] = (bytes[index].toInt() xor key[index % key.size].toInt()).toByte()
        }
        return Base64.encodeToString(bytes, Base64.NO_WRAP)
    }

    /**
     * The text back: [pieces] are the parts the encoded string was [cut into][split]. Null when they are not Base64 at
     * all — a constant pasted half-way, or a key that belongs to another secret — so that a build with a broken secret
     * loses its address instead of crashing at the first screen.
     */
    fun decode(key: ByteArray, vararg pieces: String): String? {
        if (key.isEmpty()) return null
        val bytes = runCatching { Base64.decode(pieces.joinToString(""), Base64.NO_WRAP) }.getOrNull() ?: return null
        for (index in bytes.indices) {
            bytes[index] = (bytes[index].toInt() xor key[index % key.size].toInt()).toByte()
        }
        return String(bytes, Charsets.UTF_8)
    }

    /** [text] cut into [parts] pieces, as equal as the length allows: the first ones take the remainder. */
    fun split(text: String, parts: Int): List<String> {
        val count = parts.coerceAtLeast(1)
        val base = text.length / count
        val extra = text.length % count
        val pieces = ArrayList<String>(count)
        var index = 0
        for (part in 0 until count) {
            val length = base + if (part < extra) 1 else 0
            pieces += text.substring(index, index + length)
            index += length
        }
        return pieces
    }

    /** A whole secret in one call: its key together with the pieces of the encoded text. */
    fun newSecret(text: String, parts: Int): Pair<ByteArray, List<String>> {
        val key = newKey()
        return key to split(encode(text, key), parts)
    }
}
