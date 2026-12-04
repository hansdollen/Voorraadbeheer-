// implements: [A22, TH8, AC11, AC20, T6] — wachtwoordlogin; zelfde antwoord voor onbekend e-mailadres en fout wachtwoord
package nl.voorraad.auth

import nl.voorraad.audit.AuditAction
import nl.voorraad.audit.AuditService
import nl.voorraad.common.RateLimitedException
import nl.voorraad.common.UnauthorizedException
import nl.voorraad.domain.AppUserRepository
import nl.voorraad.tenant.TenantContext
import nl.voorraad.tenant.TenantTx
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Service
import java.time.Clock
import java.util.UUID

private data class LoginRow(val id: UUID, val practiceId: UUID, val hash: String?, val status: String, val role: String, val totp: Boolean)

@Service
class AuthService(
    private val jdbc: JdbcTemplate,
    private val encoder: PasswordEncoder,
    private val limiter: LoginRateLimiter,
    private val audit: AuditService,
    private val users: UserStatus,
    private val clock: Clock,
) {
    // vaste hash zodat een onbekend e-mailadres even lang duurt als een fout wachtwoord
    private val dummyHash: String = encoder.encode("timing-gelijk-trekken-0000")!!

    fun login(email: String, password: String, ip: String): SessionUser {
        val key = "${email.trim().lowercase()}|$ip"
        limiter.retryAfter(key)?.let { throw RateLimitedException(it.seconds.coerceAtLeast(1)) }
        val rows = jdbc.query("SELECT * FROM auth_find_user(?)", { rs, _ ->
            LoginRow(
                rs.getObject("id", UUID::class.java), rs.getObject("practice_id", UUID::class.java), rs.getString("password_hash"),
                rs.getString("status"), rs.getString("role"), rs.getBoolean("totp_enabled"),
            )
        }, email.trim())
        val match = rows.firstOrNull { it.hash != null && encoder.matches(password, it.hash) }
        if (rows.isEmpty()) encoder.matches(password, dummyHash)
        if (match == null || match.status != "active") {
            limiter.failed(key)
            rows.forEach { r -> TenantContext.runAs(r.practiceId) { audit.record(r.id, AuditAction.AUTH_LOGIN_FAILED, "app_user", r.id) } }
            throw UnauthorizedException("inloggen_mislukt", "E-mailadres of wachtwoord onjuist")
        }
        limiter.succeeded(key)
        TenantContext.runAs(match.practiceId) { users.touchLogin(match.id) }
        return SessionUser(
            match.id, match.practiceId, match.role,
            mfaPending = match.role == "R1" || match.totp,
            authenticatedAt = clock.instant(),
            mfaSetupRequired = match.role == "R1" && !match.totp,
        )
    }
}

@Service
class UserStatus(private val users: AppUserRepository, private val clock: Clock) {
    /** Huidige rol als de gebruiker actief is, anders null (per request, zodat deactiveren/degraderen direct werkt). */
    @TenantTx(readOnly = true)
    fun roleIfActive(userId: UUID): String? = users.findById(userId).filter { it.status == "active" }.map { it.role }.orElse(null)

    @TenantTx
    fun touchLogin(userId: UUID) {
        users.findById(userId).ifPresent { it.lastLoginAt = clock.instant() }
    }
}
