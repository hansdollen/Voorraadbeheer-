// implements: [T3, AC1, AC2, E1, E2, E3, E4, E5, E6, E7, E8, E9, E10, E11, E12, E13]
package nl.voorraad.db

import nl.voorraad.support.Pg
import nl.voorraad.support.Pg.asTenant
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.sql.Connection
import java.sql.SQLException
import java.util.UUID

class MigrationTest {

    private val tables = listOf(
        "practice", "app_user", "supplier", "invoice", "invoice_line", "product", "supplier_article", "category",
        "stock_movement", "stock_count", "consumption_estimate", "alert", "audit_event", "shedlock",
    )

    @Test
    @DisplayName("AC1: migraties maken alle 14 tabellen (E1-E13 + job_lock) op echte PostgreSQL 17")
    fun ac1AllTables() {
        check(Pg.migrated)
        Pg.owner().use { c ->
            val rs = c.createStatement().executeQuery(
                "SELECT table_name FROM information_schema.tables WHERE table_schema = 'public'",
            )
            val found = buildSet { while (rs.next()) add(rs.getString(1)) }
            assertTrue(found.containsAll(tables), "ontbreekt: ${tables - found}")
            val v = c.createStatement().executeQuery("SHOW server_version")
            v.next()
            assertTrue(v.getString(1).startsWith("17"), "server ${v.getString(1)}")
        }
    }

    @Test
    @DisplayName("AC1: UPDATE en DELETE op stock_movement worden geweigerd (trigger én rechten)")
    fun ac1LedgerAppendOnly() {
        val (p, u) = Pg.newPractice()
        val (product, movement) = Fixtures.productWithManualMovement(p, u)
        // als eigenaar: trigger weigert
        Pg.owner().use { c ->
            assertThrows<SQLException> { c.createStatement().executeUpdate("UPDATE stock_movement SET qty_delta = 99 WHERE id = '$movement'") }
                .also { assertTrue(it.message!!.contains("append-only"), it.message) }
            assertThrows<SQLException> { c.createStatement().executeUpdate("DELETE FROM stock_movement WHERE id = '$movement'") }
            assertThrows<SQLException> { c.createStatement().executeUpdate("TRUNCATE stock_movement CASCADE") }
        }
        // als app-rol: geen recht
        Pg.app().use { c ->
            c.asTenant(p)
            val e = assertThrows<SQLException> { c.createStatement().executeUpdate("UPDATE stock_movement SET qty_delta = 99 WHERE product_id = '$product'") }
            assertEquals("42501", e.sqlState, "verwacht insufficient_privilege")
        }
    }

    @Test
    @DisplayName("AC1: UPDATE en DELETE op audit_event worden geweigerd")
    fun ac1AuditAppendOnly() {
        val (p, u) = Pg.newPractice()
        val id = UUID.randomUUID()
        Pg.owner().use { c ->
            c.createStatement().executeUpdate(
                "INSERT INTO audit_event(id, practice_id, user_id, action, entity, entity_id) VALUES ('$id', '$p', '$u', 'stock.adjust', 'product', '$id')",
            )
            assertThrows<SQLException> { c.createStatement().executeUpdate("UPDATE audit_event SET action = 'x' WHERE id = '$id'") }
            assertThrows<SQLException> { c.createStatement().executeUpdate("DELETE FROM audit_event WHERE id = '$id'") }
        }
        Pg.app().use { c ->
            c.asTenant(p)
            val e = assertThrows<SQLException> { c.createStatement().executeUpdate("DELETE FROM audit_event WHERE id = '$id'") }
            assertEquals("42501", e.sqlState)
        }
    }

    @Test
    @DisplayName("AC2: zelfde sha256 twee keer -> unique violation; na reversed mag het weer (DR5, W7)")
    fun ac2ShaUniqueUntilReversed() {
        val (p, u) = Pg.newPractice()
        val sha = "a".repeat(64)
        Pg.owner().use { c ->
            val first = Fixtures.invoice(c, p, u, sha, status = "booked")
            val e = assertThrows<SQLException> { Fixtures.invoice(c, p, u, sha, status = "uploaded") }
            assertEquals("23505", e.sqlState)
            c.createStatement().executeUpdate("UPDATE invoice SET status = 'reversed' WHERE id = '$first'")
            Fixtures.invoice(c, p, u, sha, status = "uploaded") // slaagt
        }
    }

    @Test
    @DisplayName("AC2: andere praktijk mag hetzelfde bestand uploaden")
    fun ac2ShaPerPractice() {
        val (a, ua) = Pg.newPractice()
        val (b, ub) = Pg.newPractice()
        val sha = "b".repeat(64)
        Pg.owner().use { c ->
            Fixtures.invoice(c, a, ua, sha, status = "uploaded")
            Fixtures.invoice(c, b, ub, sha, status = "uploaded")
        }
    }

    @Test
    @DisplayName("DR5: leverancier + factuurnummer uniek alleen onder booked")
    fun dr5InvoiceNumberUniqueWhenBooked() {
        val (p, u) = Pg.newPractice()
        Pg.owner().use { c ->
            val s = Fixtures.supplier(c, p)
            Fixtures.invoice(c, p, u, "c".repeat(64), status = "booked", supplier = s, number = "2026-118")
            Fixtures.invoice(c, p, u, "d".repeat(64), status = "needs_review", supplier = s, number = "2026-118")
            val e = assertThrows<SQLException> {
                Fixtures.invoice(c, p, u, "e".repeat(64), status = "booked", supplier = s, number = "2026-118")
            }
            assertEquals("23505", e.sqlState)
        }
    }

    @Test
    @DisplayName("E7/DR8: units_per_pack grenzen in de database: 0 en 10000,000001 geweigerd, 0,5 en 10000 ok")
    fun dr8UnitsPerPackBounds() {
        val (p, u) = Pg.newPractice()
        Pg.owner().use { c ->
            val product = Fixtures.product(c, p)
            val s = Fixtures.supplier(c, p)
            Fixtures.article(c, p, s, product, "0.5", sku = "A")
            Fixtures.article(c, p, s, product, "10000", sku = "B")
            assertEquals("23514", assertThrows<SQLException> { Fixtures.article(c, p, s, product, "0", sku = "C") }.sqlState)
            assertEquals("23514", assertThrows<SQLException> { Fixtures.article(c, p, s, product, "10000.000001", sku = "D") }.sqlState)
            assertEquals("23514", assertThrows<SQLException> { Fixtures.article(c, p, s, product, "-1", sku = "E") }.sqlState)
        }
    }

    @Test
    @DisplayName("E7: artikel uniek per (leverancier, sku) en zonder sku per (leverancier, omschrijving)")
    fun e7PartialUniques() {
        val (p, _) = Pg.newPractice()
        Pg.owner().use { c ->
            val product = Fixtures.product(c, p)
            val s = Fixtures.supplier(c, p)
            Fixtures.article(c, p, s, product, "1", sku = "6033A2")
            assertEquals("23505", assertThrows<SQLException> { Fixtures.article(c, p, s, product, "1", sku = "6033A2") }.sqlState)
            Fixtures.article(c, p, s, product, "1", sku = null, desc = "nitril m doos 100")
            assertEquals("23505", assertThrows<SQLException> { Fixtures.article(c, p, s, product, "2", sku = null, desc = "nitril m doos 100") }.sqlState)
        }
    }

    @Test
    @DisplayName("E9: manual_adjustment zonder reden of met reden < 3 tekens geweigerd")
    fun e9ReasonRequired() {
        val (p, u) = Pg.newPractice()
        Pg.owner().use { c ->
            val product = Fixtures.product(c, p)
            assertEquals("23514", assertThrows<SQLException> { Fixtures.movement(c, p, product, u, "manual_adjustment", "1", reason = null) }.sqlState)
            assertEquals("23514", assertThrows<SQLException> { Fixtures.movement(c, p, product, u, "manual_adjustment", "1", reason = "ab") }.sqlState)
            Fixtures.movement(c, p, product, u, "manual_adjustment", "1", reason = "breuk")
        }
    }

    @Test
    @DisplayName("E10: telling < 0 geweigerd, 0 toegestaan")
    fun e10CountNonNegative() {
        val (p, u) = Pg.newPractice()
        Pg.owner().use { c ->
            val product = Fixtures.product(c, p)
            Fixtures.count(c, p, product, u, "0")
            assertEquals("23514", assertThrows<SQLException> { Fixtures.count(c, p, product, u, "-0.001") }.sqlState)
        }
    }

    @Test
    @DisplayName("E12: max 1 open melding per (product, soort); na resolved mag een nieuwe")
    fun e12OneOpenAlert() {
        val (p, _) = Pg.newPractice()
        Pg.owner().use { c ->
            val product = Fixtures.product(c, p)
            val a1 = Fixtures.alert(c, p, product, "open")
            assertEquals("23505", assertThrows<SQLException> { Fixtures.alert(c, p, product, "snoozed") }.sqlState)
            c.createStatement().executeUpdate("UPDATE alert SET status = 'resolved', resolved_at = now() WHERE id = '$a1'")
            Fixtures.alert(c, p, product, "open")
        }
    }

    @Test
    @DisplayName("E6/A9/A17: levertijd 0..60 en marge 0..90 (product en praktijk)")
    fun e6Bounds() {
        val (p, _) = Pg.newPractice()
        Pg.owner().use { c ->
            val product = Fixtures.product(c, p)
            fun upd(sql: String) = c.createStatement().executeUpdate(sql)
            upd("UPDATE product SET lead_time_days = 0, safety_days = 0 WHERE id = '$product'")
            upd("UPDATE product SET lead_time_days = 60, safety_days = 90 WHERE id = '$product'")
            assertEquals("23514", assertThrows<SQLException> { upd("UPDATE product SET lead_time_days = 61 WHERE id = '$product'") }.sqlState)
            assertEquals("23514", assertThrows<SQLException> { upd("UPDATE product SET safety_days = 91 WHERE id = '$product'") }.sqlState)
            assertEquals("23514", assertThrows<SQLException> { upd("UPDATE product SET usage_override_per_day = -0.0001 WHERE id = '$product'") }.sqlState)
            assertEquals("23514", assertThrows<SQLException> { upd("UPDATE practice SET default_lead_time_days = 61 WHERE id = '$p'") }.sqlState)
            assertEquals("23514", assertThrows<SQLException> { upd("UPDATE practice SET default_safety_days = -1 WHERE id = '$p'") }.sqlState)
        }
    }

    @Test
    @DisplayName("E6/DR9: merged vereist merged_into + factor > 0 + datum, nooit naar zichzelf")
    fun e6MergeConsistency() {
        val (p, _) = Pg.newPractice()
        Pg.owner().use { c ->
            val a = Fixtures.product(c, p)
            val b = Fixtures.product(c, p)
            fun upd(sql: String) = c.createStatement().executeUpdate(sql)
            assertEquals("23514", assertThrows<SQLException> { upd("UPDATE product SET status = 'merged' WHERE id = '$b'") }.sqlState)
            assertEquals("23514", assertThrows<SQLException> { upd("UPDATE product SET status='merged', merged_into='$b', merge_factor=1, merged_at=current_date WHERE id = '$b'") }.sqlState)
            assertEquals("23514", assertThrows<SQLException> { upd("UPDATE product SET status='merged', merged_into='$a', merge_factor=0, merged_at=current_date WHERE id = '$b'") }.sqlState)
            upd("UPDATE product SET status='merged', merged_into='$a', merge_factor=0.01, merged_at=current_date WHERE id = '$b'")
        }
    }

    @Test
    @DisplayName("AS11: 12 systeemcategorieën na migratie")
    fun as11Categories() {
        check(Pg.migrated)
        Pg.owner().use { c ->
            val rs = c.createStatement().executeQuery("SELECT count(*) FROM category WHERE practice_id IS NULL")
            rs.next()
            assertEquals(12, rs.getInt(1))
        }
    }

    @Test
    @DisplayName("E4: bedragen zijn bigint (eurocent), aantallen numeric(12,3)/(10,3), factoren numeric(12,6)")
    fun columnTypes() {
        check(Pg.migrated)
        Pg.owner().use { c ->
            fun type(t: String, col: String): String {
                val rs = c.createStatement().executeQuery(
                    "SELECT data_type, numeric_precision, numeric_scale FROM information_schema.columns WHERE table_name='$t' AND column_name='$col'",
                )
                check(rs.next()) { "$t.$col ontbreekt" }
                return listOfNotNull(rs.getString(1), rs.getObject(2)?.toString(), rs.getObject(3)?.toString()).joinToString(",")
            }
            assertEquals("bigint,64,0", type("invoice", "total_excl_cents"))
            assertEquals("bigint,64,0", type("invoice_line", "line_total_cents"))
            assertEquals("numeric,10,3", type("invoice_line", "quantity"))
            assertEquals("numeric,12,3", type("stock_movement", "qty_delta"))
            assertEquals("numeric,12,6", type("supplier_article", "units_per_pack"))
            assertEquals("numeric,12,6", type("product", "merge_factor"))
        }
    }
}

internal fun Connection.exec(sql: String) = createStatement().executeUpdate(sql)
