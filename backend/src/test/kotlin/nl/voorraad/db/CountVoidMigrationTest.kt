// implements: [T40, E9, E10, AC142, PA4]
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

class CountVoidMigrationTest {
    private fun Connection.exec(sql: String) = createStatement().use { it.executeUpdate(sql) }

    @Test
    @DisplayName("AC142: V12 op echte PostgreSQL — UPDATE counted_qty, DELETE en voided_at terug naar null geweigerd; voided_* van null naar gevuld ok; count_void-insert ok; ander type geweigerd; void_reason 3-200 tekens")
    fun triggersAndChecks() {
        val (p, u) = Pg.newPractice()
        Pg.owner().use { c ->
            val product = Fixtures.product(c, p)
            val count = Fixtures.count(c, p, product, u, "80")
            fun refused(sql: String, state: String? = null, text: String? = null) {
                val e = assertThrows<SQLException>(sql) { c.exec(sql) }
                if (state != null) assertEquals(state, e.sqlState, "$sql: ${e.message}")
                if (text != null) assertTrue(e.message!!.contains(text), "$sql: ${e.message}")
            }
            refused("UPDATE stock_count SET counted_qty = 8 WHERE id = '$count'", text = "stock_count")
            refused("DELETE FROM stock_count WHERE id = '$count'", text = "stock_count")
            refused("TRUNCATE stock_count CASCADE")
            // reden: 2 tekens en 201 tekens geweigerd (check), 3 ok
            refused("UPDATE stock_count SET voided_at = now(), voided_by = '$u', void_reason = 'ab' WHERE id = '$count'", state = "23514")
            refused("UPDATE stock_count SET voided_at = now(), voided_by = '$u', void_reason = '${"x".repeat(201)}' WHERE id = '$count'", state = "23514")
            // half ingevuld: voided_at zonder reden of zonder wie
            refused("UPDATE stock_count SET voided_at = now() WHERE id = '$count'", state = "23514")
            refused("UPDATE stock_count SET voided_at = now(), void_reason = 'typfout' WHERE id = '$count'", state = "23514")
            // intrekken mag niets anders wijzigen
            refused("UPDATE stock_count SET voided_at = now(), voided_by = '$u', void_reason = 'typfout', counted_qty = 8 WHERE id = '$count'", text = "stock_count")
            assertEquals(1, c.exec("UPDATE stock_count SET voided_at = now(), voided_by = '$u', void_reason = 'abc' WHERE id = '$count'"))
            refused("UPDATE stock_count SET voided_at = NULL, voided_by = NULL, void_reason = NULL WHERE id = '$count'", text = "stock_count")
            refused("UPDATE stock_count SET void_reason = 'andere reden' WHERE id = '$count'", text = "stock_count")
            val count2 = Fixtures.count(c, p, product, u, "8")
            assertEquals(1, c.exec("UPDATE stock_count SET voided_at = now(), voided_by = '$u', void_reason = '${"x".repeat(200)}' WHERE id = '$count2'"))
            // grootboek: count_void met telling ok; zonder telling of onbekend type geweigerd
            assertEquals(1, c.exec("INSERT INTO stock_movement(id, practice_id, product_id, type, qty_delta, occurred_on, stock_count_id, user_id) VALUES ('${UUID.randomUUID()}', '$p', '$product', 'count_void', -68, current_date, '$count', '$u')"))
            refused("INSERT INTO stock_movement(id, practice_id, product_id, type, qty_delta, occurred_on, user_id) VALUES ('${UUID.randomUUID()}', '$p', '$product', 'count_void', -1, current_date, '$u')", state = "23514")
            refused("INSERT INTO stock_movement(id, practice_id, product_id, type, qty_delta, occurred_on, stock_count_id, user_id) VALUES ('${UUID.randomUUID()}', '$p', '$product', 'count_delete', -1, current_date, '$count', '$u')", state = "23514")
            // bron: manual standaard, import mag, iets anders niet
            val src = c.createStatement().use { st -> st.executeQuery("SELECT source FROM stock_count WHERE id = '$count'").use { rs -> rs.next(); rs.getString(1) } }
            assertEquals("manual", src)
            assertEquals(1, c.exec("INSERT INTO stock_count(id, practice_id, product_id, kind, counted_qty, counted_on, user_id, expected_qty_at_count, source) VALUES ('${UUID.randomUUID()}', '$p', '$product', 'physical', 3, current_date, '$u', 0, 'import')"))
            refused("INSERT INTO stock_count(id, practice_id, product_id, kind, counted_qty, counted_on, user_id, expected_qty_at_count, source) VALUES ('${UUID.randomUUID()}', '$p', '$product', 'physical', 3, current_date, '$u', 0, 'excel')", state = "23514")
        }
        // app-rol: geen DELETE-recht op stock_count
        Pg.app().use { c ->
            c.asTenant(p)
            val e = assertThrows<SQLException> { c.exec("DELETE FROM stock_count WHERE practice_id = '$p'") }
            assertEquals("42501", e.sqlState)
        }
    }
}
