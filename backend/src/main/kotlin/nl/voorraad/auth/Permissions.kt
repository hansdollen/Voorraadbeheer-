// implements: [P1, P2, R1, R2, TH2, AC6, T10] — skelet (rood)
package nl.voorraad.auth

import nl.voorraad.audit.AuditAction
import org.springframework.http.HttpMethod

enum class Access { ANON, SESSION, BOTH, OWNER }

data class Route(val id: String, val method: HttpMethod, val pattern: String, val access: Access, val audit: Set<AuditAction> = emptySet(), val auditExempt: String? = null)

object Permissions {
    val routes: List<Route> = emptyList()
}
