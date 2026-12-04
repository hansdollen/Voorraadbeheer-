// implements: [AC7, TH14, T10] — skelet (rood)
package nl.voorraad.audit

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.springframework.web.filter.OncePerRequestFilter

enum class AuditAction(val code: String, val extra: Boolean = false, val outsideRoutes: String? = null) {
    SETTINGS_UPDATE("settings.update"),
}

object AuditGuard {
    val violations: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())
    fun recorded(@Suppress("UNUSED_PARAMETER") code: String) {}
}

class AuditGuardFilter(@Suppress("unused") private val strict: Boolean) : OncePerRequestFilter() {
    override fun doFilterInternal(req: HttpServletRequest, res: HttpServletResponse, chain: FilterChain) = chain.doFilter(req, res)
}
