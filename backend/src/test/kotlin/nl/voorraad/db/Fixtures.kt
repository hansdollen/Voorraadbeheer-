// implements: [T3] — testdata-helpers (als eigenaar, buiten RLS)
package nl.voorraad.db

import nl.voorraad.support.Pg
import java.sql.Connection
import java.util.UUID

object Fixtures {
    fun category(c: Connection): UUID {
        val rs = c.createStatement().executeQuery("SELECT id FROM category WHERE practice_id IS NULL ORDER BY name LIMIT 1")
        rs.next()
        return rs.getObject(1, UUID::class.java)
    }

    fun product(c: Connection, practice: UUID, name: String = "Product ${UUID.randomUUID()}"): UUID {
        val id = UUID.randomUUID()
        c.prepareStatement("INSERT INTO product(id, practice_id, name, category_id, stock_unit) VALUES (?, ?, ?, ?, 'doos à 100 st')").use {
            it.setObject(1, id); it.setObject(2, practice); it.setString(3, name); it.setObject(4, category(c)); it.executeUpdate()
        }
        return id
    }

    fun supplier(c: Connection, practice: UUID): UUID {
        val id = UUID.randomUUID()
        c.prepareStatement("INSERT INTO supplier(id, practice_id, name) VALUES (?, ?, 'Leverancier')").use {
            it.setObject(1, id); it.setObject(2, practice); it.executeUpdate()
        }
        return id
    }

    fun article(c: Connection, practice: UUID, supplier: UUID, product: UUID, upp: String, sku: String?, desc: String = "omschrijving ${UUID.randomUUID()}"): UUID {
        val id = UUID.randomUUID()
        c.prepareStatement(
            "INSERT INTO supplier_article(id, practice_id, supplier_id, supplier_sku, normalized_description, order_unit, units_per_pack, product_id) VALUES (?, ?, ?, ?, ?, 'doos', ?::numeric, ?)",
        ).use {
            it.setObject(1, id); it.setObject(2, practice); it.setObject(3, supplier); it.setString(4, sku); it.setString(5, desc)
            it.setString(6, upp); it.setObject(7, product); it.executeUpdate()
        }
        return id
    }

    fun invoice(c: Connection, practice: UUID, user: UUID, sha: String, status: String, supplier: UUID? = null, number: String? = null): UUID {
        val id = UUID.randomUUID()
        c.prepareStatement(
            "INSERT INTO invoice(id, practice_id, supplier_id, invoice_number, file_key, file_sha256, mime, status, uploaded_by, extraction_model) VALUES (?, ?, ?, ?, ?, ?, 'application/pdf', ?, ?, 'stub')",
        ).use {
            it.setObject(1, id); it.setObject(2, practice); it.setObject(3, supplier); it.setString(4, number)
            it.setString(5, UUID.randomUUID().toString()); it.setString(6, sha); it.setString(7, status); it.setObject(8, user); it.executeUpdate()
        }
        return id
    }

    fun movement(c: Connection, practice: UUID, product: UUID, user: UUID, type: String, qty: String, reason: String?): UUID {
        val id = UUID.randomUUID()
        c.prepareStatement(
            "INSERT INTO stock_movement(id, practice_id, product_id, type, qty_delta, occurred_on, user_id, reason) VALUES (?, ?, ?, ?, ?::numeric, current_date, ?, ?)",
        ).use {
            it.setObject(1, id); it.setObject(2, practice); it.setObject(3, product); it.setString(4, type); it.setString(5, qty)
            it.setObject(6, user); it.setString(7, reason); it.executeUpdate()
        }
        return id
    }

    fun count(c: Connection, practice: UUID, product: UUID, user: UUID, qty: String): UUID {
        val id = UUID.randomUUID()
        c.prepareStatement(
            "INSERT INTO stock_count(id, practice_id, product_id, kind, counted_qty, counted_on, user_id, expected_qty_at_count) VALUES (?, ?, ?, 'physical', ?::numeric, current_date, ?, 0)",
        ).use {
            it.setObject(1, id); it.setObject(2, practice); it.setObject(3, product); it.setString(4, qty); it.setObject(5, user); it.executeUpdate()
        }
        return id
    }

    fun alert(c: Connection, practice: UUID, product: UUID, status: String): UUID {
        val id = UUID.randomUUID()
        c.prepareStatement("INSERT INTO alert(id, practice_id, product_id, kind, status) VALUES (?, ?, ?, 'reorder_now', ?)").use {
            it.setObject(1, id); it.setObject(2, practice); it.setObject(3, product); it.setString(4, status); it.executeUpdate()
        }
        return id
    }

    fun productWithManualMovement(practice: UUID, user: UUID): Pair<UUID, UUID> =
        Pg.owner().use { c ->
            val product = product(c, practice)
            product to movement(c, practice, product, user, "manual_adjustment", "2", "begintelling")
        }
}
