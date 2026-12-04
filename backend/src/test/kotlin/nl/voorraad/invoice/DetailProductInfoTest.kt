// implements: [A3, S3, T22] — regels in de detailweergave tonen naam en voorraadeenheid van het gekoppelde product (combobox + live omrekening)
package nl.voorraad.invoice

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
class DetailProductInfoTest : SpringIT() {
    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var encoder: PasswordEncoder
    @Autowired lateinit var clock: MutableClock

    private fun sql(q: String, vararg args: Any?) = Pg.owner().use { c ->
        c.prepareStatement(q).use { st -> args.forEachIndexed { i, a -> st.setObject(i + 1, a) }; st.executeUpdate() }
    }

    @Test
    @DisplayName("A3: gekoppelde regel heeft productName + productStockUnit; ongekoppelde regel null; product van andere praktijk lekt niet")
    fun productInfo() {
        val u = Users.create(encoder, role = "R2")
        val other = Users.create(encoder, role = "R2")
        val cat = UUID.randomUUID().also { sql("INSERT INTO category(id, practice_id, name) VALUES (?, ?, 'Handschoenen T22')", it, u.practiceId) }
        val product = UUID.randomUUID().also { sql("INSERT INTO product(id, practice_id, name, category_id, stock_unit) VALUES (?, ?, 'Nitril M', ?, 'doos')", it, u.practiceId, cat) }
        val otherCat = UUID.randomUUID().also { sql("INSERT INTO category(id, practice_id, name) VALUES (?, ?, 'Anders T22')", it, other.practiceId) }
        val foreign = UUID.randomUUID().also { sql("INSERT INTO product(id, practice_id, name, category_id, stock_unit) VALUES (?, ?, 'Geheim product', ?, 'stuk')", it, other.practiceId, otherCat) }
        val inv = UUID.randomUUID().also {
            sql(
                "INSERT INTO invoice(id, practice_id, file_key, file_sha256, mime, status, uploaded_by, extraction_model, sum_check) VALUES (?, ?, ?, ?, 'application/pdf', 'needs_review', ?, 'x', 'unknown')",
                it, u.practiceId, UUID.randomUUID().toString(), UUID.randomUUID().toString().replace("-", "").repeat(2), u.id,
            )
        }
        fun line(no: Int, p: UUID?) = sql(
            "INSERT INTO invoice_line(id, practice_id, invoice_id, line_no, raw_description, quantity, line_type, product_id, match_status) VALUES (?, ?, ?, ?, 'regel', 1, 'product', ?, ?)",
            UUID.randomUUID(), u.practiceId, inv, no, p, if (p != null) "confirmed" else null,
        )
        line(1, product)
        line(2, null)
        line(3, foreign) // kan in de praktijk niet (DV23), maar de weergave mag dan niets lekken
        Sessions.send(mvc, GET, "/api/invoices/$inv", Sessions.of(u, "R2", clock))
            .andExpect(status().isOk)
            .andExpect(jsonPath("$.lines[0].productName").value("Nitril M"))
            .andExpect(jsonPath("$.lines[0].productStockUnit").value("doos"))
            .andExpect(jsonPath("$.lines[1].productName").doesNotExist())
            .andExpect(jsonPath("$.lines[2].productName").doesNotExist())
    }
}
