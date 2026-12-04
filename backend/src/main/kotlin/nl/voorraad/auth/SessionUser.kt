// implements: [A22, R1, R2, T6] — principal in de server-side sessie
package nl.voorraad.auth

import org.springframework.security.authentication.AbstractAuthenticationToken
import org.springframework.security.core.authority.SimpleGrantedAuthority
import java.io.Serializable
import java.time.Instant
import java.util.UUID

data class SessionUser(
    val userId: UUID,
    val practiceId: UUID,
    val role: String,
    val mfaPending: Boolean,
    val authenticatedAt: Instant,
    val mfaSetupRequired: Boolean = false,
) : Serializable

class SessionAuthentication(val user: SessionUser) :
    AbstractAuthenticationToken(if (user.mfaPending) listOf(SimpleGrantedAuthority("MFA_PENDING")) else listOf(SimpleGrantedAuthority("ROLE_${user.role}"))) {
    init {
        isAuthenticated = true
    }

    override fun getCredentials(): Any? = null

    override fun getPrincipal(): SessionUser = user
}
