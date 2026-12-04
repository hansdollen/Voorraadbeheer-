// implements: [A22, AC15, AC16, AS18, TH8, T7] — mfa/setup en mfa/verify
package nl.voorraad.auth

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import nl.voorraad.audit.AuditAction
import nl.voorraad.audit.AuditService
import nl.voorraad.common.ApiException
import nl.voorraad.common.RateLimitedException
import nl.voorraad.common.UnauthorizedException
import nl.voorraad.domain.AppUserRepository
import nl.voorraad.tenant.TenantTx
import org.springframework.http.HttpStatus
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.stereotype.Service
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.net.URLEncoder
import java.time.Clock
import java.util.UUID

data class MfaSetupResponse(val secret: String, val otpauthUri: String)
data class MfaVerifyRequest(@field:NotBlank val code: String)

@Service
class MfaService(
    private val users: AppUserRepository,
    private val crypto: SecretCrypto,
    private val clock: Clock,
    private val audit: AuditService,
) {
    @TenantTx
    fun setup(userId: UUID): MfaSetupResponse {
        val u = users.findById(userId).orElseThrow { UnauthorizedException() }
        if (u.totpEnabled) throw ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "bedrijfsregel", "MFA is al ingesteld")
        val secret = Totp.newSecret()
        u.totpSecretEnc = crypto.encrypt(secret.toByteArray())
        val label = URLEncoder.encode("Voorraad", Charsets.UTF_8)
        return MfaSetupResponse(secret, "otpauth://totp/$label?secret=$secret&issuer=$label&digits=6&period=30")
    }

    /** true als de code klopt; zet MFA dan aan (eerste keer). */
    @TenantTx
    fun verify(userId: UUID, code: String): Boolean {
        val u = users.findById(userId).orElseThrow { UnauthorizedException() }
        val enc = u.totpSecretEnc ?: return false
        val ok = Totp.verify(String(crypto.decrypt(enc)), code.trim(), clock.instant())
        if (ok && !u.totpEnabled) {
            u.totpEnabled = true
            audit.record(userId, AuditAction.AUTH_MFA_ENABLED, "app_user", userId)
        }
        return ok
    }
}

@RestController
@RequestMapping("/api/auth/mfa")
class MfaController(private val mfa: MfaService, private val limiter: LoginRateLimiter, private val auth: AuthController) {
    private fun current(): SessionUser =
        (SecurityContextHolder.getContext().authentication as? SessionAuthentication)?.user ?: throw UnauthorizedException()

    @PostMapping("/setup")
    fun setup(): MfaSetupResponse = mfa.setup(current().userId)

    @PostMapping("/verify")
    fun verify(@Valid @RequestBody body: MfaVerifyRequest, req: HttpServletRequest, res: HttpServletResponse): Map<String, Boolean> {
        val u = current()
        val key = "mfa|${u.userId}|${req.remoteAddr}"
        limiter.retryAfter(key)?.let { throw RateLimitedException(it.seconds.coerceAtLeast(1)) }
        if (!mfa.verify(u.userId, body.code)) {
            limiter.failed(key)
            throw UnauthorizedException("mfa_onjuist", "Code onjuist of verlopen")
        }
        limiter.succeeded(key)
        auth.signIn(u.copy(mfaPending = false), req, res)
        return mapOf("ok" to true)
    }
}
