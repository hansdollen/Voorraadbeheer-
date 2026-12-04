// implements: [AC16, AS18, T7] — RFC 6238 (HMAC-SHA1, 30 s, 6 cijfers), venster ±1 stap
package nl.voorraad.auth

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Instant
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

object Totp {
    private const val STEP = 30L
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
    private val random = SecureRandom()

    fun newSecret(): String = base32(ByteArray(20).also { random.nextBytes(it) })

    fun code(secretBase32: String, at: Instant): String = codeForCounter(decode(secretBase32), Math.floorDiv(at.epochSecond, STEP))

    fun verify(secretBase32: String, code: String, at: Instant): Boolean {
        if (!code.matches(Regex("^\\d{6}$"))) return false
        val key = decode(secretBase32)
        val counter = Math.floorDiv(at.epochSecond, STEP)
        return (-1L..1L).any { MessageDigest.isEqual(codeForCounter(key, counter + it).toByteArray(), code.toByteArray()) }
    }

    private fun codeForCounter(key: ByteArray, counter: Long): String {
        val mac = Mac.getInstance("HmacSHA1").apply { init(SecretKeySpec(key, "HmacSHA1")) }
        val h = mac.doFinal(ByteBuffer.allocate(8).putLong(counter).array())
        val o = h[h.size - 1].toInt() and 0x0f
        val bin = ((h[o].toInt() and 0x7f) shl 24) or ((h[o + 1].toInt() and 0xff) shl 16) or
            ((h[o + 2].toInt() and 0xff) shl 8) or (h[o + 3].toInt() and 0xff)
        return (bin % 1_000_000).toString().padStart(6, '0')
    }

    fun base32(bytes: ByteArray): String {
        val sb = StringBuilder()
        var buffer = 0
        var bits = 0
        for (b in bytes) {
            buffer = (buffer shl 8) or (b.toInt() and 0xff)
            bits += 8
            while (bits >= 5) {
                sb.append(ALPHABET[(buffer shr (bits - 5)) and 31])
                bits -= 5
            }
        }
        if (bits > 0) sb.append(ALPHABET[(buffer shl (5 - bits)) and 31])
        return sb.toString()
    }

    private fun decode(s: String): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        var buffer = 0
        var bits = 0
        for (c in s.uppercase().filter { it != '=' && it != ' ' }) {
            val v = ALPHABET.indexOf(c)
            require(v >= 0) { "ongeldige base32" }
            buffer = (buffer shl 5) or v
            bits += 5
            if (bits >= 8) {
                out.write((buffer shr (bits - 8)) and 0xff)
                bits -= 8
            }
        }
        return out.toByteArray()
    }
}
