// implements: [A20, A22, W6, AC17, AC18, TH13, T8] — uitnodigen, accepteren, reset aanvragen en uitvoeren
package nl.voorraad.auth

import nl.voorraad.audit.AuditAction
import nl.voorraad.audit.AuditService
import nl.voorraad.common.ApiException
import nl.voorraad.common.UuidV7
import nl.voorraad.domain.AppUser
import nl.voorraad.domain.AppUserRepository
import nl.voorraad.mail.Mail
import nl.voorraad.mail.MailPort
import nl.voorraad.tenant.TenantContext
import nl.voorraad.tenant.TenantTx
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Service
import java.security.MessageDigest
import java.security.SecureRandom
import java.sql.Timestamp
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.UUID

data class AuthToken(val id: UUID, val practiceId: UUID, val userId: UUID, val kind: String, val expiresAt: Instant, val usedAt: Instant?)

fun tokenHash(token: String): ByteArray = MessageDigest.getInstance("SHA-256").digest(token.toByteArray(Charsets.US_ASCII))

private fun invalidLink() = ApiException(HttpStatus.BAD_REQUEST, "validatie", "Link ongeldig of al gebruikt", "token")

/** Anonieme stappen (link uit mail): token opzoeken via SECURITY DEFINER, daarna verder onder de praktijk van het token. */
@Service
class InviteService(
    private val jdbc: JdbcTemplate,
    private val policy: PasswordPolicy,
    private val writer: TokenWriter,
    private val clock: Clock,
) {
    fun invite(byUser: UUID, email: String, name: String, role: String): AppUser = writer.invite(byUser, email, name, role)

    fun acceptInvite(token: String, password: String) = useToken(token, "invite", password, "Uitnodiging verlopen, vraag een nieuwe uitnodiging")

    fun reset(token: String, password: String) = useToken(token, "reset", password, "Link verlopen, vraag een nieuwe aan")

    /** Altijd hetzelfde antwoord voor de aanroeper (geen account-enumeratie). */
    fun requestReset(email: String) {
        val match = jdbc.query("SELECT id, practice_id, status FROM auth_find_user(?)", { rs, _ ->
            Triple(rs.getObject(1, UUID::class.java), rs.getObject(2, UUID::class.java), rs.getString(3))
        }, email.trim()).firstOrNull { it.third == "active" } ?: return
        TenantContext.runAs(match.second) { writer.sendReset(match.first) }
    }

    private fun useToken(token: String, kind: String, password: String, expiredMessage: String) {
        val row = find(token)?.takeIf { it.kind == kind && it.usedAt == null } ?: throw invalidLink()
        if (!clock.instant().isBefore(row.expiresAt)) throw ApiException(HttpStatus.BAD_REQUEST, "validatie", expiredMessage, "token")
        policy.validate(password)
        TenantContext.runAs(row.practiceId) { writer.complete(row, password) }
    }

    private fun find(token: String): AuthToken? {
        if (!token.matches(Regex("^[A-Za-z0-9_-]{43}$"))) return null
        return jdbc.query("SELECT * FROM auth_find_token(?)", { rs, _ ->
            AuthToken(
                rs.getObject("id", UUID::class.java), rs.getObject("practice_id", UUID::class.java), rs.getObject("user_id", UUID::class.java),
                rs.getString("kind"), rs.getTimestamp("expires_at").toInstant(), rs.getTimestamp("used_at")?.toInstant(),
            )
        }, tokenHash(token)).firstOrNull()
    }
}

/**
 * Transactionele stappen in een eigen bean: @TenantTx werkt alleen via de Spring-proxy (self-invocation-trap).
 * Zonder transactie zet niemand app.practice_id en weigert RLS de schrijfactie.
 */
@Service
class TokenWriter(
    private val jdbc: JdbcTemplate,
    private val users: AppUserRepository,
    private val encoder: PasswordEncoder,
    private val mail: MailPort,
    private val audit: AuditService,
    private val clock: Clock,
    @Value("\${voorraad.base-url:http://localhost:8080}") private val baseUrl: String,
) {
    private val random = SecureRandom()

    private fun storeToken(userId: UUID, kind: String, ttl: Duration): String {
        val token = Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32).also { random.nextBytes(it) })
        jdbc.update(
            "INSERT INTO auth_token(id, practice_id, user_id, kind, token_hash, expires_at) VALUES (?, ?, ?, ?, ?, ?)",
            UuidV7.next(), TenantContext.current(), userId, kind, tokenHash(token), Timestamp.from(clock.instant().plus(ttl)),
        )
        return token
    }

    /** A20: token in het #-fragment, zodat het niet in serverlogs of Referer belandt. */
    @TenantTx
    fun invite(byUser: UUID, email: String, name: String, role: String): AppUser {
        val user = users.save(AppUser(practiceId = TenantContext.current(), email = email.trim(), name = name.trim(), role = role, status = "invited"))
        users.flush()
        val token = storeToken(user.id, "invite", Duration.ofHours(72))
        audit.record(byUser, AuditAction.USER_INVITE, "app_user", user.id, after = """{"role":"$role"}""")
        mail.send(Mail(user.email, "Uitnodiging voorraadbeheer", "Je bent uitgenodigd. Kies binnen 72 uur je wachtwoord: $baseUrl/uitnodiging#token=$token"))
        return user
    }

    @TenantTx
    fun sendReset(userId: UUID) {
        val user = users.findById(userId).orElseThrow()
        val token = storeToken(userId, "reset", Duration.ofHours(1))
        mail.send(Mail(user.email, "Wachtwoord opnieuw instellen", "Stel binnen 1 uur een nieuw wachtwoord in: $baseUrl/reset#token=$token"))
    }

    @TenantTx
    fun complete(row: AuthToken, password: String) {
        val used = jdbc.update("UPDATE auth_token SET used_at = ? WHERE id = ? AND used_at IS NULL", Timestamp.from(clock.instant()), row.id)
        if (used != 1) throw invalidLink()
        val user = users.findById(row.userId).orElseThrow { invalidLink() }
        val expected = if (row.kind == "invite") "invited" else "active"
        if (user.status != expected) throw invalidLink()
        user.passwordHash = encoder.encode(password)
        if (row.kind == "invite") user.status = "active"
        audit.record(user.id, if (row.kind == "invite") AuditAction.USER_INVITE_ACCEPTED else AuditAction.AUTH_PASSWORD_RESET, "app_user", user.id)
    }
}
