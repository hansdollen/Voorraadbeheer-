// implements: [A22, AC14, T6] — login, logout, sessie-info, CSRF-token voor de SPA
package nl.voorraad.auth

import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import jakarta.validation.Valid
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import nl.voorraad.common.UnauthorizedException
import org.springframework.http.ResponseEntity
import org.springframework.security.core.context.SecurityContextHolder
import org.springframework.security.web.context.HttpSessionSecurityContextRepository
import org.springframework.security.web.csrf.CsrfToken
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

data class LoginRequest(@field:NotBlank @field:Size(max = 254) val email: String, @field:NotBlank @field:Size(max = 128) val password: String)
data class LoginResponse(val mfaRequired: Boolean, val mfaSetupRequired: Boolean)
data class SessionInfo(val userId: String, val practiceId: String, val role: String, val mfaPending: Boolean)

const val SESSION_IDLE_SECONDS = 7200

@RestController
@RequestMapping("/api/auth")
class AuthController(private val auth: AuthService) {
    private val contextRepository = HttpSessionSecurityContextRepository()

    @GetMapping("/csrf")
    fun csrf(token: CsrfToken): Map<String, String> = mapOf("headerName" to token.headerName).also { token.token }

    @PostMapping("/login")
    fun login(@Valid @RequestBody body: LoginRequest, req: HttpServletRequest, res: HttpServletResponse): LoginResponse {
        val user = auth.login(body.email, body.password, req.remoteAddr)
        signIn(user, req, res)
        return LoginResponse(mfaRequired = user.mfaPending, mfaSetupRequired = user.mfaSetupRequired)
    }

    @PostMapping("/logout")
    fun logout(req: HttpServletRequest): ResponseEntity<Void> {
        req.getSession(false)?.invalidate()
        SecurityContextHolder.clearContext()
        return ResponseEntity.noContent().build()
    }

    @GetMapping("/session")
    fun session(): SessionInfo {
        val u = (SecurityContextHolder.getContext().authentication as? SessionAuthentication)?.user ?: throw UnauthorizedException()
        return SessionInfo(u.userId.toString(), u.practiceId.toString(), u.role, u.mfaPending)
    }

    /** Nieuwe sessie-id (session fixation), idle-timeout 2 u, context opslaan in de server-side sessie. */
    fun signIn(user: SessionUser, req: HttpServletRequest, res: HttpServletResponse) {
        if (req.getSession(false) != null) req.changeSessionId()
        req.getSession(true).maxInactiveInterval = SESSION_IDLE_SECONDS
        val ctx = SecurityContextHolder.createEmptyContext().apply { authentication = SessionAuthentication(user) }
        SecurityContextHolder.setContext(ctx)
        contextRepository.saveContext(ctx, req, res)
    }
}

data class TokenPasswordRequest(@field:NotBlank @field:Size(max = 64) val token: String, @field:NotBlank @field:Size(max = 200) val password: String)
data class ResetRequest(@field:NotBlank @field:Size(max = 254) val email: String)

@RestController
@RequestMapping("/api/auth")
class InviteController(private val invites: nl.voorraad.auth.InviteService) {
    @PostMapping("/accept-invite")
    fun accept(@Valid @RequestBody body: TokenPasswordRequest): ResponseEntity<Void> {
        invites.acceptInvite(body.token, body.password)
        return ResponseEntity.noContent().build()
    }

    @PostMapping("/reset-request")
    fun resetRequest(@Valid @RequestBody body: ResetRequest): ResponseEntity<Map<String, String>> {
        invites.requestReset(body.email)
        return ResponseEntity.accepted().body(mapOf("message" to "Als dit adres bij ons bekend is, ontvang je een mail"))
    }

    @PostMapping("/reset")
    fun reset(@Valid @RequestBody body: TokenPasswordRequest): ResponseEntity<Void> {
        invites.reset(body.token, body.password)
        return ResponseEntity.noContent().build()
    }
}
