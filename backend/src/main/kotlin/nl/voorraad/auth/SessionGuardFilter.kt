// implements: [AC13, AC19, AC20, TH1, T6, T9] — per request: absolute sessiegrens 12 u, gebruiker nog actief, MFA-poort, tenant-context
package nl.voorraad.auth

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import nl.voorraad.tenant.TenantContext
import nl.voorraad.web.ApiError
import nl.voorraad.web.CORRELATION_MDC
import org.slf4j.MDC
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.web.filter.OncePerRequestFilter
import tools.jackson.databind.json.JsonMapper
import java.time.Clock
import java.time.Duration

class SessionGuardFilter(
    private val clock: Clock,
    private val users: UserStatus,
    private val json: JsonMapper,
) : OncePerRequestFilter() {
    private val absolute = Duration.ofHours(12)
    private val mfaAllowed = setOf("/api/auth/session", "/api/auth/logout", "/api/auth/csrf", "/api/auth/mfa/setup", "/api/auth/mfa/verify")

    override fun doFilterInternal(req: HttpServletRequest, res: HttpServletResponse, chain: FilterChain) {
        val auth = SecurityContextHolder.getContext().authentication as? SessionAuthentication
        if (auth == null) {
            chain.doFilter(req, res)
            return
        }
        val u = auth.user
        if (Duration.between(u.authenticatedAt, clock.instant()) >= absolute) {
            reject(req, res, "sessie_verlopen", "Sessie verlopen, log opnieuw in")
            return
        }
        TenantContext.runAs(u.practiceId) {
            val role = users.roleIfActive(u.userId)
            when {
                role == null -> reject(req, res, "niet_ingelogd", "Niet ingelogd")
                role != u.role -> reject(req, res, "sessie_verlopen", "Je rechten zijn gewijzigd, log opnieuw in")
                u.mfaPending && req.requestURI !in mfaAllowed -> reject(req, res, "mfa_vereist", "Bevestig eerst met je authenticator-app", invalidate = false)
                else -> chain.doFilter(req, res)
            }
        }
    }

    private fun reject(req: HttpServletRequest, res: HttpServletResponse, code: String, message: String, invalidate: Boolean = true) {
        if (invalidate) req.getSession(false)?.invalidate()
        SecurityContextHolder.clearContext()
        res.status = 401
        res.contentType = "application/json"
        res.characterEncoding = "UTF-8"
        res.writer.write(json.writeValueAsString(ApiError(401, code, message, null, MDC.get(CORRELATION_MDC))))
    }
}
