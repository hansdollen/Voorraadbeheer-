// implements: [P1, P2, R1, R2, TH2, AC6, AC7, T10, A29, A30, A27, A28, T37, T38, T40, T41] — één tabel: route -> toegang (anon/sessie/beide rollen/alleen R1) + audit-acties
package nl.voorraad.auth

import nl.voorraad.audit.AuditAction
import nl.voorraad.audit.AuditAction.*
import org.springframework.http.HttpMethod
import org.springframework.http.HttpMethod.GET
import org.springframework.http.HttpMethod.PATCH
import org.springframework.http.HttpMethod.POST
import org.springframework.http.HttpMethod.PUT
import org.springframework.http.server.PathContainer
import org.springframework.web.util.pattern.PathPatternParser

/** ANON = zonder login (A22); SESSION = elke ingelogde sessie, ook MFA-pending; BOTH = R1 en R2; OWNER = alleen R1 (P1_only). */
enum class Access { ANON, SESSION, BOTH, OWNER }

data class Route(
    val id: String,
    val method: HttpMethod,
    val pattern: String,
    val access: Access,
    val audit: Set<AuditAction> = emptySet(),
    val auditExempt: String? = null,
) {
    private val parsed = PathPatternParser.defaultInstance.parse(pattern)
    fun matches(method: String, path: String) = method == this.method.name() && parsed.matches(PathContainer.parsePath(path))
}

object Permissions {
    private fun r(id: String, m: HttpMethod, p: String, a: Access, vararg audit: AuditAction) = Route(id, m, p, a, audit.toSet())
    private fun exempt(id: String, m: HttpMethod, p: String, a: Access, reason: String) = Route(id, m, p, a, auditExempt = reason)

    val routes: List<Route> = listOf(
        // A22 auth (security.auth); csrf en session: DV10
        exempt("A22", POST, "/api/auth/login", Access.ANON, "alleen mislukte poging wordt geaudit (auth.login_failed)"),
        exempt("A22", GET, "/api/auth/csrf", Access.ANON, "leest"),
        Route("A22", POST, "/api/auth/accept-invite", Access.ANON, setOf(USER_INVITE_ACCEPTED)),
        exempt("A22", POST, "/api/auth/reset-request", Access.ANON, "altijd 202; audit zou account-enumeratie via timing helpen"),
        Route("A22", POST, "/api/auth/reset", Access.ANON, setOf(AUTH_PASSWORD_RESET)),
        exempt("A22", POST, "/api/auth/logout", Access.SESSION, "geen datamutatie"),
        exempt("A22", GET, "/api/auth/session", Access.SESSION, "leest"),
        exempt("A22", POST, "/api/auth/mfa/setup", Access.SESSION, "secret pas actief na verify (auth.mfa_enabled)"),
        exempt("A22", POST, "/api/auth/mfa/verify", Access.SESSION, "alleen eerste activatie wordt geaudit (auth.mfa_enabled)"),
        // facturen
        r("A1", POST, "/api/invoices", Access.BOTH, INVOICE_UPLOAD),
        r("A2", GET, "/api/invoices", Access.BOTH),
        r("A3", GET, "/api/invoices/{id}", Access.BOTH),
        r("A4", PUT, "/api/invoices/{id}/lines", Access.BOTH, INVOICE_LINES_EDIT, PRODUCT_CREATE),
        r("A5", POST, "/api/invoices/{id}/book", Access.BOTH, INVOICE_BOOK, INVOICE_BOOK_WITH_MISMATCH),
        r("A6", POST, "/api/invoices/{id}/reject", Access.BOTH, INVOICE_REJECT),
        r("A7", POST, "/api/invoices/{id}/reverse", Access.OWNER, INVOICE_REVERSE),
        // producten
        r("A8", GET, "/api/products", Access.BOTH),
        r("A8", GET, "/api/products/{id}", Access.BOTH), // S4 (T23): één product
        r("A25", GET, "/api/supplier-articles", Access.BOTH), // S4 (T23, DV26): artikelen per product
        r("A9", POST, "/api/products", Access.BOTH, PRODUCT_CREATE),
        r("A9", PATCH, "/api/products/{id}", Access.BOTH, PRODUCT_UPDATE, PRODUCT_USAGE_OVERRIDE),
        r("A10", POST, "/api/products/{id}/merge", Access.OWNER, PRODUCT_MERGE),
        exempt("A24", POST, "/api/products/{id}/merge-preview", Access.OWNER, "leest (preview), schrijft niets"),
        r("A14", GET, "/api/products/{id}/history", Access.BOTH),
        r("A25", PATCH, "/api/supplier-articles/{id}", Access.BOTH, SUPPLIER_ARTICLE_UPDATE),
        // voorraad en meldingen
        r("A11", GET, "/api/dashboard/stock", Access.BOTH),
        r("A12", POST, "/api/stock-counts", Access.BOTH, STOCK_COUNT),
        r("A13", POST, "/api/stock-adjustments", Access.BOTH, STOCK_ADJUST),
        r("A27", POST, "/api/stock-counts/{id}/void", Access.BOTH, STOCK_COUNT_VOID),
        r("A28", POST, "/api/stock-counts/import", Access.BOTH, STOCK_COUNT_IMPORT),
        r("A15", GET, "/api/alerts", Access.BOTH),
        r("A16", POST, "/api/alerts/{id}/ack", Access.BOTH, ALERT_ACK),
        r("A16", POST, "/api/alerts/{id}/snooze", Access.BOTH, ALERT_SNOOZE),
        r("A23", GET, "/api/order-list", Access.BOTH),
        // stamdata, instellingen, gebruikers, audit
        r("A17", GET, "/api/settings", Access.BOTH),
        r("A17", PUT, "/api/settings", Access.OWNER, SETTINGS_UPDATE),
        r("A18", GET, "/api/suppliers", Access.BOTH),
        r("A18", POST, "/api/suppliers", Access.BOTH, SUPPLIER_CREATE),
        r("A18", PATCH, "/api/suppliers/{id}", Access.BOTH, SUPPLIER_UPDATE),
        r("A19", GET, "/api/categories", Access.BOTH),
        r("A19", POST, "/api/categories", Access.BOTH, CATEGORY_CREATE),
        r("A20", GET, "/api/users", Access.OWNER),
        r("A20", POST, "/api/users", Access.OWNER, USER_INVITE),
        r("A20", PATCH, "/api/users/{id}", Access.OWNER, USER_ROLE_CHANGE, USER_DEACTIVATE, USER_REACTIVATE),
        r("A21", GET, "/api/me", Access.BOTH), // T23: eigen gegevens lezen
        exempt("A21", PATCH, "/api/me", Access.BOTH, "eigen naam/notify_email; geen voorraad- of factuurdata"),
        r("A26", GET, "/api/audit", Access.OWNER),
        // exports (PA5): GET, maar schrijven wel audit
        r("A29", GET, "/api/exports/stock.csv", Access.BOTH, EXPORT_CSV),
        r("A29", GET, "/api/exports/movements.csv", Access.BOTH, EXPORT_CSV),
        r("A29", GET, "/api/exports/invoice-lines.csv", Access.BOTH, EXPORT_CSV),
        r("A30", GET, "/api/exports/full.zip", Access.OWNER, EXPORT_FULL),
    )

    fun match(method: String, path: String): Route? = routes.firstOrNull { it.matches(method, path) }
}
