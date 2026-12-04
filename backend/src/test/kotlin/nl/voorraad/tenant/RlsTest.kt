// implements: [T4, AC3, TH1, TH6]
package nl.voorraad.tenant

import nl.voorraad.db.Fixtures
import nl.voorraad.support.Pg
import nl.voorraad.support.Pg.asTenant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.sql.Connection
import java.sql.SQLException
import java.util.UUID

class RlsTest {

    /** Elke tabel met practice_id (tenant-tabellen). category apart: systeemlijst is gedeeld. */
    private val tenantTables = listOf(
        "app_user", "supplier", "invoice", "invoice_line", "product", "supplier_article",
        "stock_movement", "stock_count", "consumption_estimate", "alert", "audit_event", "auth_token",
    )

    private fun Connection.count(sql: String): Int = createStatement().executeQuery(sql).use { it.next(); it.getInt(1) }

    @Test
    @DisplayName("AC3: zonder app.practice_id ziet de app-rol 0 rijen in elke tenant-tabel")
    fun ac3NoContextNoRows() {
        val (a, ua) = Pg.newPractice()
        Pg.owner().use { c -> Fixtures.invoice(c, a, ua, UUID.randomUUID().toString().replace("-", "").padEnd(64, '0'), "uploaded") }
        Pg.app().use { c ->
            for (t in tenantTables + "practice") assertEquals(0, c.count("SELECT count(*) FROM $t"), "tabel $t lekt zonder context")
        }
    }

    @Test
    @DisplayName("AC3: met app.practice_id = A ziet de app-rol alleen data van A")
    fun ac3OnlyOwnPractice() {
        val (a, ua) = Pg.newPractice()
        val (b, ub) = Pg.newPractice()
        val shaA = "1".repeat(64)
        val shaB = "2".repeat(64)
        Pg.owner().use { c ->
            Fixtures.invoice(c, a, ua, shaA, "uploaded")
            Fixtures.invoice(c, b, ub, shaB, "uploaded")
            Fixtures.product(c, a)
            Fixtures.product(c, b)
        }
        Pg.app().use { c ->
            c.asTenant(a)
            assertEquals(1, c.count("SELECT count(*) FROM invoice"))
            assertEquals(0, c.count("SELECT count(*) FROM invoice WHERE practice_id = '$b'"))
            assertEquals(1, c.count("SELECT count(*) FROM practice"))
            assertEquals(1, c.count("SELECT count(*) FROM app_user"))
            assertEquals(1, c.count("SELECT count(*) FROM product"))
            c.rollback()
        }
    }

    @Test
    @DisplayName("AC3/TH1: schrijven in een andere praktijk wordt door RLS (WITH CHECK) geweigerd")
    fun ac3NoCrossTenantWrite() {
        val (a, _) = Pg.newPractice()
        val (b, _) = Pg.newPractice()
        val cat = Pg.owner().use { Fixtures.category(it) }
        Pg.app().use { c ->
            c.asTenant(a)
            val e = assertThrows<SQLException> {
                c.createStatement().executeUpdate(
                    "INSERT INTO product(id, practice_id, name, category_id, stock_unit) VALUES ('${UUID.randomUUID()}', '$b', 'x', '$cat', 'stuk')",
                )
            }
            assertEquals("42501", e.sqlState, "verwacht RLS-weigering")
            c.rollback()
        }
    }

    @Test
    @DisplayName("AC3/TH1: UPDATE op rijen van een andere praktijk raakt 0 rijen")
    fun ac3NoCrossTenantUpdate() {
        val (a, _) = Pg.newPractice()
        val (b, _) = Pg.newPractice()
        val productB = Pg.owner().use { Fixtures.product(it, b) }
        Pg.app().use { c ->
            c.asTenant(a)
            assertEquals(0, c.createStatement().executeUpdate("UPDATE product SET name = 'gekaapt' WHERE id = '$productB'"))
            c.rollback()
        }
    }

    @Test
    @DisplayName("AS11/E8: systeemcategorieën zichtbaar voor elke praktijk, eigen categorie alleen voor eigen praktijk")
    fun categoriesSharedAndOwn() {
        val (a, _) = Pg.newPractice()
        val (b, _) = Pg.newPractice()
        Pg.app().use { c ->
            c.asTenant(a)
            c.createStatement().executeUpdate("INSERT INTO category(id, practice_id, name) VALUES ('${UUID.randomUUID()}', '$a', 'Eigen A')")
            assertEquals(13, c.count("SELECT count(*) FROM category"))
            c.commit()
        }
        Pg.app().use { c ->
            c.asTenant(b)
            assertEquals(12, c.count("SELECT count(*) FROM category"))
            val e = assertThrows<SQLException> {
                c.createStatement().executeUpdate("INSERT INTO category(id, practice_id, name) VALUES ('${UUID.randomUUID()}', NULL, 'Systeem?')")
            }
            assertEquals("42501", e.sqlState, "app mag geen systeemcategorie maken")
            c.rollback()
        }
    }

    @Test
    @DisplayName("TH1: elke tabel met practice_id heeft RLS aan én FORCE en minstens één policy (coverage, geen exempties)")
    fun everyTenantTableHasRls() {
        check(Pg.migrated)
        Pg.owner().use { c ->
            val rs = c.createStatement().executeQuery(
                """
                SELECT cl.relname, cl.relrowsecurity, cl.relforcerowsecurity,
                       (SELECT count(*) FROM pg_policy po WHERE po.polrelid = cl.oid) AS policies
                FROM pg_class cl JOIN information_schema.columns col
                  ON col.table_name = cl.relname AND col.column_name = 'practice_id' AND col.table_schema = 'public'
                WHERE cl.relkind = 'r'
                """.trimIndent(),
            )
            val missing = mutableListOf<String>()
            var n = 0
            while (rs.next()) {
                n++
                if (!rs.getBoolean(2) || !rs.getBoolean(3) || rs.getInt(4) == 0) missing += rs.getString(1)
            }
            assertEquals(emptyList<String>(), missing)
            assertEquals(tenantTables.size + 1, n, "verwacht ${tenantTables.size} tenant-tabellen + category")
        }
    }
}
