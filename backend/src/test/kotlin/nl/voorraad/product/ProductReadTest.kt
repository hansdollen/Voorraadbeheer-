// implements: [A8, A25, S4, T23] — S4: één product ophalen en de geleerde artikelen per product lezen (praktijk-geïsoleerd)
package nl.voorraad.product

import nl.voorraad.support.MutableClock
import nl.voorraad.support.Pg
import nl.voorraad.support.Sessions
import nl.voorraad.support.SpringIT
import nl.voorraad.support.TestClockConfig
import nl.voorraad.support.Users
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.HttpMethod.GET
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.util.UUID

@AutoConfigureMockMvc
@Import(TestClockConfig::class)
class ProductReadTest : SpringIT() {
    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var encoder: PasswordEncoder
    @Autowired lateinit var clock: MutableClock

    private fun sql(q: String, vararg args: Any?) = Pg.owner().use { c ->
        c.prepareStatement(q).use { st -> args.forEachIndexed { i, a -> st.setObject(i + 1, a) }; st.executeUpdate() }
    }

    private fun product(practice: UUID, name: String): UUID {
        val cat = UUID.randomUUID().also { sql("INSERT INTO category(id, practice_id, name) VALUES (?, ?, ?)", it, practice, "Cat $name") }
        return UUID.randomUUID().also { sql("INSERT INTO product(id, practice_id, name, category_id, stock_unit) VALUES (?, ?, ?, ?, 'stuk')", it, practice, name, cat) }
    }

    private fun article(practice: UUID, product: UUID, supplierName: String, desc: String, upp: String) {
        val sup = UUID.randomUUID().also { sql("INSERT INTO supplier(id, practice_id, name) VALUES (?, ?, ?)", it, practice, supplierName) }
        sql(
            "INSERT INTO supplier_article(id, practice_id, supplier_id, supplier_sku, normalized_description, order_unit, units_per_pack, product_id) VALUES (?, ?, ?, 'SKU1', ?, 'doos', ?::numeric, ?)",
            UUID.randomUUID(), practice, sup, desc, upp, product,
        )
    }

    @Test
    @DisplayName("A8: GET /api/products/{id} eigen product -> 200 met velden; product van andere praktijk -> 404")
    fun single() {
        val u = Users.create(encoder, role = "R2")
        val other = Users.create(encoder, role = "R2")
        val mine = product(u.practiceId, "Nitril M T23")
        val theirs = product(other.practiceId, "Geheim T23")
        val s = Sessions.of(u, "R2", clock)
        Sessions.send(mvc, GET, "/api/products/$mine", s).andExpect(status().isOk)
            .andExpect(jsonPath("$.name").value("Nitril M T23")).andExpect(jsonPath("$.stockUnit").value("stuk")).andExpect(jsonPath("$.hasMovements").value(false))
        Sessions.send(mvc, GET, "/api/products/$theirs", s).andExpect(status().isNotFound)
    }

    @Test
    @DisplayName("A25: GET /api/supplier-articles?productId= -> artikelen met leveranciersnaam en upp als string; andere praktijk leeg; zonder productId 400")
    fun articles() {
        val u = Users.create(encoder, role = "R2")
        val other = Users.create(encoder, role = "R2")
        val mine = product(u.practiceId, "Gaas T23")
        article(u.practiceId, mine, "Henry Schein", "gaas steriel 10x10", "100")
        val theirs = product(other.practiceId, "Gaas ander T23")
        article(other.practiceId, theirs, "Dental Union", "gaas", "50")
        val s = Sessions.of(u, "R2", clock)
        Sessions.send(mvc, GET, "/api/supplier-articles?productId=$mine", s).andExpect(status().isOk)
            .andExpect(jsonPath("$.length()").value(1))
            .andExpect(jsonPath("$[0].supplierName").value("Henry Schein"))
            .andExpect(jsonPath("$[0].unitsPerPack").value("100.000000")) // kolom numeric(_,6); string op de draad
        Sessions.send(mvc, GET, "/api/supplier-articles?productId=$theirs", s).andExpect(status().isOk).andExpect(jsonPath("$.length()").value(0))
        Sessions.send(mvc, GET, "/api/supplier-articles", s).andExpect(status().isBadRequest)
    }
}
