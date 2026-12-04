// implements: [T4, T5, T10, AC7] — basis voor Spring-integratietests op echte PostgreSQL (app-rol, RLS actief)
package nl.voorraad.support

import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource

@SpringBootTest
abstract class SpringIT {
    /** AC7: elke geslaagde muterende API-call in elke integratietest moet de gedeclareerde audit-actie schrijven. */
    @org.junit.jupiter.api.AfterEach
    fun auditGuard() {
        val v = nl.voorraad.audit.AuditGuard.violations.toList()
        nl.voorraad.audit.AuditGuard.violations.clear()
        org.junit.jupiter.api.Assertions.assertEquals(emptyList<String>(), v, "mutaties zonder audit")
    }

    companion object {
        @JvmStatic
        @DynamicPropertySource
        fun props(r: DynamicPropertyRegistry) {
            check(Pg.migrated)
            r.add("spring.datasource.url") { Pg.container.jdbcUrl }
            r.add("spring.datasource.username") { Pg.APP_ROLE }
            r.add("spring.datasource.password") { Pg.APP_PASSWORD }
            r.add("spring.flyway.user") { Pg.container.username }
            r.add("spring.flyway.password") { Pg.container.password }
            r.add("spring.flyway.placeholders.app_role") { Pg.APP_ROLE }
            r.add("voorraad.breached-passwords") { "stub" }
            r.add("voorraad.mail") { "stub" }
            r.add("voorraad.audit.strict") { "true" }
            r.add("voorraad.files") { "memory" }
            r.add("voorraad.extraction.adapter") { "stub" }
            r.add("voorraad.jobs.enabled") { "false" }
            r.add("springdoc.paths-to-match") { "/api/**" } // T20: OpenAPI-snapshot zonder test-endpoints
            r.add("voorraad.file-origin") { "https://files.voorraad.test" } // T22: CSP voor de bestandsviewer
            r.add("voorraad.totp-key") { "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8=" } // alleen test
        }
    }
}
