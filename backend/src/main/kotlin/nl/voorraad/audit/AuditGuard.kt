// implements: [AC7, TH14, E13, T10] — vaste audit-acties + bewaker: geslaagde mutatie zonder gedeclareerde audit = overtreding
package nl.voorraad.audit

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import nl.voorraad.auth.Permissions
import org.slf4j.LoggerFactory
import org.springframework.web.filter.OncePerRequestFilter
import java.util.Collections

/** security.audit.actions uit de spec; extra = buiten de spec-lijst (DV14); outsideRoutes = geschreven door een job/stap zonder eigen route. */
enum class AuditAction(val code: String, val extra: Boolean = false, val outsideRoutes: String? = null) {
    INVOICE_UPLOAD("invoice.upload"),
    INVOICE_BOOK("invoice.book"),
    INVOICE_BOOK_WITH_MISMATCH("invoice.book_with_mismatch"),
    INVOICE_REJECT("invoice.reject"),
    INVOICE_REVERSE("invoice.reverse"),
    INVOICE_LINES_EDIT("invoice.lines_edit"),
    PRODUCT_CREATE("product.create"),
    PRODUCT_UPDATE("product.update"),
    PRODUCT_MERGE("product.merge"),
    PRODUCT_USAGE_OVERRIDE("product.usage_override"),
    STOCK_COUNT("stock.count"),
    STOCK_ADJUST("stock.adjust"),
    STOCK_COUNT_VOID("stock.count_void"),
    STOCK_COUNT_IMPORT("stock.count_import"),
    ALERT_ACK("alert.ack"),
    ALERT_SNOOZE("alert.snooze"),
    USER_INVITE("user.invite"),
    USER_ROLE_CHANGE("user.role_change"),
    USER_DEACTIVATE("user.deactivate"),
    SETTINGS_UPDATE("settings.update"),
    EXPORT_CSV("export.csv"),
    EXPORT_FULL("export.full"),
    AUTH_LOGIN_FAILED("auth.login_failed", outsideRoutes = "login: alleen bij mislukte poging (route is vrijgesteld)"),
    AUTH_MFA_RESET("auth.mfa_reset", outsideRoutes = "MFA-reset door beheer (B2, nog geen route)"),
    USER_INVITE_ACCEPTED("user.invite_accepted", extra = true),
    USER_REACTIVATE("user.reactivate", extra = true),
    AUTH_PASSWORD_RESET("auth.password_reset", extra = true),
    AUTH_MFA_ENABLED("auth.mfa_enabled", extra = true, outsideRoutes = "mfa/verify: alleen bij eerste activatie"),
    SUPPLIER_CREATE("supplier.create", extra = true),
    SUPPLIER_UPDATE("supplier.update", extra = true),
    CATEGORY_CREATE("category.create", extra = true),
    SUPPLIER_ARTICLE_UPDATE("supplier_article.update", extra = true),
}

object AuditGuard {
    val violations: MutableList<String> = Collections.synchronizedList(mutableListOf())
    private val trail = ThreadLocal<MutableList<String>?>()

    fun begin() = trail.set(mutableListOf())
    fun end(): List<String> = (trail.get() ?: emptyList()).also { trail.remove() }

    const val UNCHANGED = "<ongewijzigd>"

    /** Geslaagde aanroep die niets wijzigde (bv. PATCH met dezelfde waarden): geen audit nodig. */
    fun unchanged() = recorded(UNCHANGED)

    /** Aangeroepen door AuditService; buiten een request (jobs) een no-op. */
    fun recorded(code: String) {
        trail.get()?.add(code)
    }
}

class AuditGuardFilter(private val strict: Boolean) : OncePerRequestFilter() {
    private val log = LoggerFactory.getLogger(javaClass)
    private val mutating = setOf("POST", "PUT", "PATCH", "DELETE")

    override fun doFilterInternal(req: HttpServletRequest, res: HttpServletResponse, chain: FilterChain) {
        val path = req.requestURI.removePrefix(req.contextPath ?: "")
        if (req.method !in mutating || !path.startsWith("/api/")) {
            chain.doFilter(req, res)
            return
        }
        AuditGuard.begin()
        val written = try {
            chain.doFilter(req, res)
            AuditGuard.end()
        } catch (e: Exception) {
            AuditGuard.end()
            throw e
        }
        if (res.status !in 200..299) return
        val route = Permissions.match(req.method, path)
        val problem = when {
            route == null -> "geen permissieregel"
            route.auditExempt != null -> null
            AuditGuard.UNCHANGED in written -> null
            written.none { code -> route.audit.any { it.code == code } } -> "verwacht ${route.audit.map { it.code }}, geschreven $written"
            else -> null
        } ?: return
        val msg = "audit ontbreekt: ${req.method} $path (${route?.id ?: "?"}): $problem"
        log.error(msg)
        if (strict) AuditGuard.violations += msg
    }
}
