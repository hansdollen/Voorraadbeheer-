// implements: [AC16, T7] — security.encryption.fields: TOTP-secret AES-256-GCM, sleutel uit secret manager (VOORRAAD_TOTP_KEY, base64 32 bytes)
package nl.voorraad.auth

import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

@Component
class SecretCrypto(@Value("\${voorraad.totp-key}") keyBase64: String) {
    private val key = SecretKeySpec(Base64.getDecoder().decode(keyBase64).also { require(it.size == 32) { "VOORRAAD_TOTP_KEY moet 32 bytes zijn" } }, "AES")
    private val random = SecureRandom()

    /** iv(12) || ciphertext+tag */
    fun encrypt(plain: ByteArray): ByteArray {
        val iv = ByteArray(12).also { random.nextBytes(it) }
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, iv)) }
        return iv + c.doFinal(plain)
    }

    fun decrypt(blob: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, blob, 0, 12)) }
        return c.doFinal(blob, 12, blob.size - 12)
    }
}
