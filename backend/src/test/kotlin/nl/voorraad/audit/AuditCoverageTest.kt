// implements: [T10, AC7, TH14, E13]
package nl.voorraad.audit

import nl.voorraad.auth.Access
import nl.voorraad.auth.Permissions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.http.HttpMethod
import org.springframework.mock.web.MockFilterChain
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.mock.web.MockHttpServletResponse
import org.yaml.snakeyaml.Yaml
import java.io.File

class AuditCoverageTest {
    @Suppress("UNCHECKED_CAST")
    private val specActions: List<String> = (((Yaml().load(File("../spec/spec.yaml").readText()) as Map<String, Any>)["security"] as Map<String, Any>)["audit"] as Map<String, Any>)["actions"] as List<String>

    @Test
    @DisplayName("AC7: elke actie uit security.audit.actions bestaat als AuditAction; extra acties zijn expliciet gemarkeerd")
    fun actionsMatchSpec() {
        val codes = AuditAction.entries.map { it.code }
        assertEquals(emptyList<String>(), specActions.filter { it !in codes }, "spec-acties zonder AuditAction")
        val unmarked = AuditAction.entries.filter { it.code !in specActions && !it.extra }.map { it.code }
        assertEquals(emptyList<String>(), unmarked, "acties buiten de spec moeten extra=true hebben (DV14)")
    }

    @Test
    @DisplayName("AC7: elke muterende route heeft audit-acties of een vrijstelling met reden; spec-acties zijn aan een route of job gekoppeld")
    fun everyMutationDeclaresAudit() {
        val mutating = Permissions.routes.filter { it.method in setOf(HttpMethod.POST, HttpMethod.PUT, HttpMethod.PATCH, HttpMethod.DELETE) }
        val bad = mutating.filter { it.audit.isEmpty() && it.auditExempt.isNullOrBlank() }.map { "${it.id} ${it.method} ${it.pattern}" }
        assertEquals(emptyList<String>(), bad)
        val both = mutating.filter { it.audit.isNotEmpty() && it.auditExempt != null }.map { it.id }
        assertEquals(emptyList<String>(), both, "audit én vrijstelling tegelijk")
        val covered = Permissions.routes.flatMap { it.audit }.map { it.code }.toSet() + AuditAction.entries.filter { it.outsideRoutes != null }.map { it.code }
        assertEquals(emptyList<String>(), specActions.filter { it !in covered }, "spec-acties die nergens geschreven worden")
    }

    private fun run(method: String, uri: String, status: Int, record: String?): List<String> {
        AuditGuard.violations.clear()
        val filter = AuditGuardFilter(strict = true)
        val chain = MockFilterChain(object : jakarta.servlet.http.HttpServlet() {
            override fun service(req: jakarta.servlet.http.HttpServletRequest, res: jakarta.servlet.http.HttpServletResponse) {
                if (record != null) AuditGuard.recorded(record)
                res.status = status
            }
        })
        filter.doFilter(MockHttpServletRequest(method, uri), MockHttpServletResponse(), chain)
        return AuditGuard.violations.toList().also { AuditGuard.violations.clear() }
    }

    @Test
    @DisplayName("AC7: audit-bewaker — geslaagde mutatie zonder (juiste) audit is een overtreding; met audit, mislukt of vrijgesteld niet")
    fun guard() {
        assertEquals(1, run("PUT", "/api/settings", 200, null).size, "settings.update ontbreekt")
        assertEquals(1, run("PUT", "/api/settings", 200, "user.invite").size, "verkeerde actie telt niet")
        assertTrue(run("PUT", "/api/settings", 200, "settings.update").isEmpty())
        assertTrue(run("PUT", "/api/settings", 400, null).isEmpty(), "mislukte mutatie hoeft geen audit")
        assertTrue(run("GET", "/api/settings", 200, null).isEmpty(), "lezen hoeft geen audit")
        assertTrue(run("POST", "/api/auth/logout", 204, null).isEmpty(), "vrijgestelde route")
        assertEquals(1, run("POST", "/api/onbekend", 200, null).size, "muterende route zonder regel")
        assertTrue(Permissions.routes.any { it.access == Access.OWNER })
    }
}
