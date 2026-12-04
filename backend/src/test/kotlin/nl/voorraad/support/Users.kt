// implements: [T6] — testgebruikers met echte argon2id-hash
package nl.voorraad.support

import org.springframework.security.crypto.password.PasswordEncoder
import java.util.UUID

object Users {
    const val PASSWORD = "Correct-Paard-Batterij-42"

    data class TestUser(val id: UUID, val practiceId: UUID, val email: String)

    fun create(encoder: PasswordEncoder, role: String = "R2", status: String = "active", practiceId: UUID? = null, totpSecretEnc: ByteArray? = null): TestUser {
        val practice = practiceId ?: Pg.newPractice().first
        val id = UUID.randomUUID()
        val email = "user-$id@praktijk.test"
        Pg.owner().use { c ->
            c.prepareStatement(
                "INSERT INTO app_user(id, practice_id, email, name, role, status, password_hash, totp_secret_enc, totp_enabled) VALUES (?, ?, ?, 'Test Gebruiker', ?, ?, ?, ?, ?)",
            ).use {
                it.setObject(1, id); it.setObject(2, practice); it.setString(3, email); it.setString(4, role); it.setString(5, status)
                it.setString(6, encoder.encode(PASSWORD)); it.setBytes(7, totpSecretEnc); it.setBoolean(8, totpSecretEnc != null)
                it.executeUpdate()
            }
        }
        return TestUser(id, practice, email)
    }
}
