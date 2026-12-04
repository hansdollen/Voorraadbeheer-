// implements: [T3, T4] — testfixture: echte PostgreSQL 17 (Testcontainers), migraties als eigenaar, app-rol zoals productie
package nl.voorraad.support

import org.flywaydb.core.Flyway
import org.testcontainers.postgresql.PostgreSQLContainer
import org.testcontainers.utility.DockerImageName
import java.sql.Connection
import java.sql.DriverManager
import java.util.UUID

object Pg {
    const val APP_ROLE = "voorraad_app"
    const val APP_PASSWORD = "app-test-only"

    // DV5: Docker Hub is anoniem rate-limited; mirror.gcr.io levert dezelfde officiële image
    private val image: DockerImageName =
        DockerImageName.parse(System.getenv("PG_IMAGE") ?: "mirror.gcr.io/library/postgres:17-alpine")
            .asCompatibleSubstituteFor("postgres")

    val container: PostgreSQLContainer by lazy {
        PostgreSQLContainer(image).apply {
            withDatabaseName("voorraad")
            withUsername("voorraad_owner")
            withPassword("owner-test-only")
            start()
        }
    }

    val migrated: Boolean by lazy {
        owner().use { c ->
            c.createStatement().execute(
                "DO $$ BEGIN IF NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = '$APP_ROLE') THEN " +
                    "CREATE ROLE $APP_ROLE LOGIN PASSWORD '$APP_PASSWORD'; END IF; END $$",
            )
        }
        flyway().migrate()
        true
    }

    fun flyway(): Flyway =
        Flyway.configure()
            .dataSource(container.jdbcUrl, container.username, container.password)
            .locations("classpath:db/migration")
            .placeholders(mapOf("app_role" to APP_ROLE))
            .load()

    fun owner(): Connection = DriverManager.getConnection(container.jdbcUrl, container.username, container.password)

    fun app(): Connection {
        check(migrated)
        return DriverManager.getConnection(container.jdbcUrl, APP_ROLE, APP_PASSWORD)
    }

    /** Maakt een praktijk + R1-gebruiker als eigenaar (buiten RLS) en geeft (practiceId, userId). */
    fun newPractice(name: String = "Praktijk ${UUID.randomUUID()}"): Pair<UUID, UUID> {
        check(migrated)
        val practice = UUID.randomUUID()
        val user = UUID.randomUUID()
        owner().use { c ->
            c.prepareStatement("INSERT INTO practice(id, name) VALUES (?, ?)").use {
                it.setObject(1, practice); it.setString(2, name); it.executeUpdate()
            }
            c.prepareStatement(
                "INSERT INTO app_user(id, practice_id, email, name, role, status) VALUES (?, ?, ?, 'Eigenaar', 'R1', 'active')",
            ).use {
                it.setObject(1, user); it.setObject(2, practice); it.setString(3, "r1-$user@example.test"); it.executeUpdate()
            }
        }
        return practice to user
    }

    /** Zet de tenant-context zoals de applicatie dat per transactie doet (SET LOCAL). */
    fun Connection.asTenant(practiceId: UUID) {
        autoCommit = false
        prepareStatement("SELECT set_config('app.practice_id', ?, true)").use {
            it.setString(1, practiceId.toString()); it.execute()
        }
    }
}
