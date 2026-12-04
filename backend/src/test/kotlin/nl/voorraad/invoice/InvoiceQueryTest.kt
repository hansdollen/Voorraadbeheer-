// implements: [T12, AC25, AC26, A2, A3]
package nl.voorraad.invoice

import nl.voorraad.support.MutableClock
import nl.voorraad.support.Pg
import nl.voorraad.support.Sessions
import nl.voorraad.support.SpringIT
import nl.voorraad.support.TestClockConfig
import nl.voorraad.support.Users
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.ExtendWith
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.system.CapturedOutput
import org.springframework.boot.test.system.OutputCaptureExtension
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.HttpMethod.GET
import org.springframework.mock.web.MockHttpSession
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.sql.Date
import java.time.LocalDate
import java.util.UUID

@AutoConfigureMockMvc
@Import(TestClockConfig::class)
@ExtendWith(OutputCaptureExtension::class)
class InvoiceQueryTest : SpringIT() {
    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var encoder: PasswordEncoder
    @Autowired lateinit var clock: MutableClock

    private fun sql(q: String, vararg args: Any?) = Pg.owner().use { c ->
        c.prepareStatement(q).use { st -> args.forEachIndexed { i, a -> st.setObject(i + 1, a) }; st.executeUpdate() }
    }

    private fun supplier(practice: UUID, name: String): UUID = UUID.randomUUID().also { sql("INSERT INTO supplier(id, practice_id, name) VALUES (?, ?, ?)", it, practice, name) }

    private fun invoice(practice: UUID, user: UUID, status: String, date: LocalDate?, supplier: UUID? = null, number: String? = null, key: String = UUID.randomUUID().toString()): UUID =
        UUID.randomUUID().also {
            sql(
                "INSERT INTO invoice(id, practice_id, supplier_id, invoice_number, invoice_date, total_incl_cents, file_key, file_sha256, mime, status, uploaded_by, extraction_model, sum_check) " +
                    "VALUES (?, ?, ?, ?, ?, 10100, ?, ?, 'application/pdf', ?, ?, 'x', 'mismatch')",
                it, practice, supplier, number, date?.let(Date::valueOf), key, UUID.randomUUID().toString().replace("-", "").repeat(2), status, user,
            )
        }

    private fun line(practice: UUID, invoice: UUID, no: Int, desc: String) = sql(
        "INSERT INTO invoice_line(id, practice_id, invoice_id, line_no, raw_description, supplier_sku, quantity, unit_price_cents, line_total_cents, line_type) VALUES (?, ?, ?, ?, ?, '6033A2', 10.000, 695, 6950, 'product')",
        UUID.randomUUID(), practice, invoice, no, desc,
    )

    private fun session(): Triple<Users.TestUser, MockHttpSession, UUID> {
        val u = Users.create(encoder, role = "R2")
        return Triple(u, Sessions.of(u, "R2", clock), supplier(u.practiceId, "Henry Schein"))
    }

    @Test
    @DisplayName("AC25: 30 facturen, 3 needs_review -> filter geeft 3; zonder filter 25 per pagina, invoice_date aflopend (zonder datum bovenaan)")
    fun list() {
        val (u, s, sup) = session()
        val start = LocalDate.of(2026, 10, 1)
        repeat(30) { i -> invoice(u.practiceId, u.id, if (i % 10 == 0) "needs_review" else "booked", start.plusDays(i.toLong()), sup, "F-$i") }
        invoice(u.practiceId, u.id, "uploaded", null)
        val other = Users.create(encoder, role = "R2")
        invoice(other.practiceId, other.id, "needs_review", start)
        Sessions.send(mvc, GET, "/api/invoices?status=needs_review", s).andExpect(status().isOk)
            .andExpect(jsonPath("$.total").value(3)).andExpect(jsonPath("$.items.length()").value(3))
            .andExpect(jsonPath("$.items[0].invoiceDate").value("2026-10-21")).andExpect(jsonPath("$.items[0].supplierName").value("Henry Schein"))
        Sessions.send(mvc, GET, "/api/invoices", s).andExpect(status().isOk)
            .andExpect(jsonPath("$.total").value(31)).andExpect(jsonPath("$.size").value(25)).andExpect(jsonPath("$.items.length()").value(25))
            .andExpect(jsonPath("$.items[0].status").value("uploaded")).andExpect(jsonPath("$.items[1].invoiceDate").value("2026-10-30"))
            .andExpect(jsonPath("$.items[24].invoiceDate").value("2026-10-07"))
        Sessions.send(mvc, GET, "/api/invoices?page=1", s).andExpect(status().isOk).andExpect(jsonPath("$.items.length()").value(6))
            .andExpect(jsonPath("$.items[5].invoiceDate").value("2026-10-01"))
        Sessions.send(mvc, GET, "/api/invoices?from=2026-10-10&to=2026-10-12", s).andExpect(status().isOk).andExpect(jsonPath("$.total").value(3))
        Sessions.send(mvc, GET, "/api/invoices?supplierId=$sup", s).andExpect(status().isOk).andExpect(jsonPath("$.total").value(30))
        Sessions.send(mvc, GET, "/api/invoices?status=bestaat_niet", s).andExpect(status().isBadRequest)
    }

    @Test
    @DisplayName("AC26: detail toont regels op volgorde, sum_check, duplicaat-hints en een signed URL die 5 min geldig is; bestandssleutel niet in de log")
    fun detail(output: CapturedOutput) {
        val (u, s, sup) = session()
        val key = UUID.randomUUID().toString()
        val id = invoice(u.practiceId, u.id, "needs_review", LocalDate.of(2026, 11, 3), sup, "2026-118", key)
        line(u.practiceId, id, 2, "Handschoenen nitril M")
        line(u.practiceId, id, 1, "Filtek Supreme XTE A2")
        val dup = invoice(u.practiceId, u.id, "booked", LocalDate.of(2026, 11, 3), sup, "2026-118")
        invoice(u.practiceId, u.id, "rejected", LocalDate.of(2026, 11, 3), sup, "2026-118")
        val now = clock.instant()
        Sessions.send(mvc, GET, "/api/invoices/$id", s).andExpect(status().isOk)
            .andExpect(jsonPath("$.id").value(id.toString())).andExpect(jsonPath("$.sumCheck").value("mismatch"))
            .andExpect(jsonPath("$.lines.length()").value(2)).andExpect(jsonPath("$.lines[0].lineNo").value(1))
            .andExpect(jsonPath("$.lines[0].rawDescription").value("Filtek Supreme XTE A2")).andExpect(jsonPath("$.lines[0].quantity").value("10.000"))
            .andExpect(jsonPath("$.lines[1].lineTotalCents").value(6950))
            .andExpect(jsonPath("$.file.url").value(org.hamcrest.Matchers.startsWith("memory://$key")))
            .andExpect(jsonPath("$.file.expiresAt").value(now.plusSeconds(300).toString()))
            .andExpect(jsonPath("$.file.mime").value("application/pdf"))
            .andExpect(jsonPath("$.duplicateHints.length()").value(1)).andExpect(jsonPath("$.duplicateHints[0].id").value(dup.toString()))
            .andExpect(jsonPath("$.fileKey").doesNotExist()).andExpect(jsonPath("$.fileSha256").doesNotExist())
        assertFalse(output.all.contains(key), "bestandssleutel/URL in log")
    }

    @Test
    @DisplayName("AC26: factuur van een andere praktijk of onbekend id -> 404; ongeldig id -> 400")
    fun notFound() {
        val (_, s, _) = session()
        val other = Users.create(encoder, role = "R2")
        val foreign = invoice(other.practiceId, other.id, "needs_review", null)
        Sessions.send(mvc, GET, "/api/invoices/$foreign", s).andExpect(status().isNotFound)
        Sessions.send(mvc, GET, "/api/invoices/${UUID.randomUUID()}", s).andExpect(status().isNotFound)
        Sessions.send(mvc, GET, "/api/invoices/geen-uuid", s).andExpect(status().isBadRequest)
    }
}
