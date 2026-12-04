// implements: [T10, AC6, TH2, P1, P2, R1, R2]
package nl.voorraad.security

import nl.voorraad.auth.Access
import nl.voorraad.auth.Permissions
import nl.voorraad.support.MutableClock
import nl.voorraad.support.Sessions
import nl.voorraad.support.SpringIT
import nl.voorraad.support.TestClockConfig
import nl.voorraad.support.Users
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.HttpMethod
import org.springframework.mock.web.MockHttpSession
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.web.servlet.MockMvc
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping
import org.yaml.snakeyaml.Yaml
import java.io.File
import java.util.UUID

@AutoConfigureMockMvc
@Import(TestClockConfig::class)
class RbacMatrixTest : SpringIT() {
    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var encoder: PasswordEncoder
    @Autowired lateinit var clock: MutableClock
    @Autowired lateinit var mappings: List<RequestMappingHandlerMapping>

    @Suppress("UNCHECKED_CAST")
    private val spec: Map<String, Any> = Yaml().load(File("../spec/spec.yaml").readText()) as Map<String, Any>

    @Suppress("UNCHECKED_CAST")
    private fun path(vararg keys: String): Any? = keys.fold(spec as Any?) { acc, k -> (acc as? Map<String, Any>)?.get(k) }

    private fun concrete(pattern: String) = pattern.replace(Regex("\\{[^}]+}"), UUID.randomUUID().toString())

    @Test
    @DisplayName("AC6: rol x endpoint — anon 401 (behalve A22-anon), R2 op A7/A10/A17-PUT/A20/A24/A26 -> 403 'Alleen de praktijkhouder kan dit', overige toegestaan")
    fun matrix() {
        val owner = Users.create(encoder, role = "R1")
        val assistant = Users.create(encoder, role = "R2", practiceId = owner.practiceId)
        val failures = mutableListOf<String>()
        for (r in Permissions.routes) {
            val url = concrete(r.pattern)
            val anon = Sessions.send(mvc, r.method, url, MockHttpSession()).andReturn().response
            when (r.access) {
                Access.ANON -> if (anon.status == 401 || anon.status == 403) failures += "${r.id} ${r.method} ${r.pattern}: anon kreeg ${anon.status}"
                else -> if (anon.status != 401) failures += "${r.id} ${r.method} ${r.pattern}: anon verwacht 401, kreeg ${anon.status}"
            }
            if (r.access == Access.ANON) continue
            val asR2 = Sessions.send(mvc, r.method, url, Sessions.of(assistant, "R2", clock)).andReturn().response
            if (r.access == Access.OWNER) {
                if (asR2.status != 403 || !asR2.contentAsString.contains("Alleen de praktijkhouder kan dit")) {
                    failures += "${r.id} ${r.method} ${r.pattern}: R2 verwacht 403 + melding, kreeg ${asR2.status} ${asR2.contentAsString}"
                }
            } else if (asR2.status == 401 || asR2.status == 403) {
                failures += "${r.id} ${r.method} ${r.pattern}: R2 geweigerd (${asR2.status})"
            }
            val asR1 = Sessions.send(mvc, r.method, url, Sessions.of(owner, "R1", clock)).andReturn().response
            if (asR1.status == 401 || asR1.status == 403) failures += "${r.id} ${r.method} ${r.pattern}: R1 geweigerd (${asR1.status})"
        }
        assertEquals(emptyList<String>(), failures)
    }

    @Test
    @DisplayName("AC6: elke API-id A1-A26 uit de spec staat in de permissietabel; P1_only uit de spec == OWNER-routes")
    fun tableMatchesSpec() {
        @Suppress("UNCHECKED_CAST")
        val apiIds = (path("functional", "api") as Map<String, Any>).keys.filter { it.matches(Regex("A\\d+")) }.toSet()
        val tableIds = Permissions.routes.map { it.id }.toSet()
        assertEquals(apiIds.sorted(), (tableIds intersect apiIds).sorted(), "ontbrekend in tabel: ${apiIds - tableIds}")
        @Suppress("UNCHECKED_CAST")
        val p1Only = (path("security", "rbac", "matrix_A_x_P", "P1_only") as List<String>).toSet()
        val owner = Permissions.routes.filter { it.access == Access.OWNER }
            .map { if (it.id == "A17") "A17-${it.method.name()}" else it.id }.toSet()
        assertEquals(p1Only.sorted(), owner.sorted())
    }

    @Test
    @DisplayName("AC6: elke gebouwde /api-route staat in de permissietabel (nieuwe route zonder regel faalt hier)")
    fun everyHandlerHasARule() {
        val missing = mappings.flatMap { it.handlerMethods.keys }.flatMap { info ->
            val methods = info.methodsCondition.methods.ifEmpty { setOf(org.springframework.web.bind.annotation.RequestMethod.GET) }
            info.patternValues.filter { it.startsWith("/api/") }.flatMap { p -> methods.map { m -> HttpMethod.valueOf(m.name) to p } }
        }.filter { (m, p) -> Permissions.routes.none { it.method == m && it.pattern == p } }
        assertTrue(missing.isEmpty(), "routes zonder permissieregel: $missing")
    }
}
