// implements: [T4, T5] — basis voor Spring-integratietests op echte PostgreSQL (app-rol, RLS actief)
package nl.voorraad.support

import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource

@SpringBootTest
abstract class SpringIT {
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
            r.add("voorraad.totp-key") { "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8=" } // alleen test
        }
    }
}
