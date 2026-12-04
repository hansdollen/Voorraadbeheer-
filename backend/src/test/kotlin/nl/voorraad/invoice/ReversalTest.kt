// implements: [T17, AC46, AC47, AC48, A6, A7, W7]
package nl.voorraad.invoice

import jakarta.servlet.http.Cookie
import nl.voorraad.support.MutableClock
import nl.voorraad.support.Pg
import nl.voorraad.support.Sessions
import nl.voorraad.support.SpringIT
import nl.voorraad.support.TestClockConfig
import nl.voorraad.support.TestFiles
import nl.voorraad.support.Users
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.HttpMethod.POST
import org.springframework.mock.web.MockHttpSession
import org.springframework.mock.web.MockMultipartFile
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.util.UUID

@AutoConfigureMockMvc
@Import(TestClockConfig::class)
class ReversalTest : SpringIT() {
    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var encoder: PasswordEncoder
    @Autowired lateinit var clock: MutableClock

    private val glove = UUID.fromString("0193a000-0000-7000-8000-000000000001")

    private fun sql(q: String, vararg args: Any?) = Pg.owner().use { c ->
        c.prepareStatement(q).use { st -> args.forEachIndexed { i, a -> st.setObject(i + 1, a) }; st.executeUpdate() }
    }

    private fun rows(q: String, vararg args: Any?): List<Map<String, Any?>> = Pg.owner().use { c ->
        c.prepareStatement(q).use { st ->
            args.forEachIndexed { i, a -> st.setObject(i + 1, a) }
            st.executeQuery().use { rs ->
                val out = mutableListOf<Map<String, Any?>>()
                while (rs.next()) out += (1..rs.metaData.columnCount).associate { rs.metaData.getColumnLabel(it) to rs.getObject(it) }
                out
            }
        }
    }

    private fun row(q: String, vararg args: Any?) = rows(q, *args).single()

    private class Team(val practice: UUID, val owner: UUID, val r1: MockHttpSession, val r2: MockHttpSession)

    private fun team(): Team {
        val o = Users.create(encoder, role = "R1")
        val a = Users.create(encoder, role = "R2", practiceId = o.practiceId)
        return Team(o.practiceId, o.id, Sessions.of(o, "R1", clock), Sessions.of(a, "R2", clock))
    }

    private fun upload(s: MockHttpSession, bytes: ByteArray) = run {
        val t = mvc.perform(get("/api/auth/csrf").session(s)).andReturn().response.getCookie("XSRF-TOKEN")!!.value
        mvc.perform(multipart("/api/invoices").file(MockMultipartFile("file", "f.pdf", "application/pdf", bytes)).session(s).cookie(Cookie("XSRF-TOKEN", t)).header("X-XSRF-TOKEN", t))
    }

    private fun product(t: Team, name: String) = UUID.randomUUID().also {
        sql("INSERT INTO product(id, practice_id, name, category_id, stock_unit) VALUES (?, ?, ?, ?, 'doos')", it, t.practice, name, glove)
    }

    private fun reviewable(t: Team, status: String = "needs_review"): UUID = UUID.randomUUID().also {
        sql(
            "INSERT INTO invoice(id, practice_id, file_key, file_sha256, mime, status, uploaded_by, extraction_model) VALUES (?, ?, ?, ?, 'application/pdf', ?, ?, 'x')",
            it, t.practice, UUID.randomUUID().toString(), (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", ""), status, t.owner,
        )
    }

    private fun post(s: MockHttpSession, path: String, body: String) = Sessions.send(mvc, POST, path, s, body)

    @Test
    @DisplayName("AC46/W7: geboekte factuur (+10, +2 = 1 doos x 2) terugdraaien met reden -> reversal -10 en -2, status reversed, origineel blijft; zelfde bestand daarna opnieuw te uploaden")
    fun reverse() {
        val t = team()
        val pdf = TestFiles.pdf(1, salt = "w7-${UUID.randomUUID()}")
        val id = UUID.fromString(com.jayway.jsonpath.JsonPath.read(upload(t.r2, pdf).andExpect(status().isAccepted).andReturn().response.contentAsString, "$.id"))
        upload(t.r2, pdf).andExpect(status().isConflict)
        val nitril = product(t, "Handschoenen nitril M")
        val desinfectie = product(t, "Desinfectie 1L")
        sql("UPDATE invoice SET status = 'needs_review', next_attempt_at = NULL, total_excl_cents = 9450 WHERE id = ?", id)
        sql("INSERT INTO invoice_line(id, practice_id, invoice_id, line_no, raw_description, quantity, line_total_cents, line_type, product_id, match_status, units_per_pack) VALUES (?, ?, ?, 1, 'nitril', 10, 6950, 'product', ?, 'confirmed', 1)", UUID.randomUUID(), t.practice, id, nitril)
        sql("INSERT INTO invoice_line(id, practice_id, invoice_id, line_no, raw_description, quantity, line_total_cents, line_type, product_id, match_status, units_per_pack) VALUES (?, ?, ?, 2, 'desinfectie', 1, 2500, 'product', ?, 'confirmed', 2)", UUID.randomUUID(), t.practice, id, desinfectie)
        post(t.r2, "/api/invoices/$id/book", "{}").andExpect(status().isOk)

        post(t.r1, "/api/invoices/$id/reverse", """{"reason":"Dubbel geboekt via foto en PDF"}""").andExpect(status().isOk)
            .andExpect(jsonPath("$.status").value("reversed")).andExpect(jsonPath("$.statusReason").value("Dubbel geboekt via foto en PDF"))
        val m = rows(
            "SELECT m.type, m.qty_delta::text q, m.order_qty::text o, m.units_per_pack_used::text u, m.product_id, m.user_id FROM stock_movement m JOIN invoice_line l ON l.id = m.invoice_line_id WHERE l.invoice_id = ? ORDER BY l.line_no, m.created_at, m.type",
            id,
        )
        assertEquals(listOf("receipt" to "10.000", "reversal" to "-10.000", "receipt" to "2.000", "reversal" to "-2.000"), m.map { it["type"] to it["q"] })
        assertEquals(t.owner, m[1]["user_id"]); assertEquals("1.000000", m[1]["u"]); assertEquals(nitril, m[1]["product_id"])
        assertEquals("2.000000", m[3]["u"], "tegenboeking houdt de upp-snapshot van de ontvangst"); assertEquals("-1.000", m[3]["o"])
        val net = row("SELECT sum(qty_delta)::text s FROM stock_movement WHERE product_id = ?", nitril)["s"]
        assertEquals("0.000", net)
        assertEquals(1, (row("SELECT count(*) c FROM audit_event WHERE entity_id = ? AND action = 'invoice.reverse'", id)["c"] as Number).toInt())
        upload(t.r2, pdf).andExpect(status().isAccepted)
        post(t.r1, "/api/invoices/$id/reverse", """{"reason":"nog een keer"}""").andExpect(status().isUnprocessableContent)
            .andExpect(jsonPath("$.message").value("Alleen geboekte facturen kunnen terug"))
    }

    @Test
    @DisplayName("AC47: needs_review terugdraaien -> 422 'Alleen geboekte facturen kunnen terug'; P2 -> 403; reden leeg -> 400")
    fun reverseRules() {
        val t = team()
        val id = reviewable(t)
        post(t.r1, "/api/invoices/$id/reverse", """{"reason":"fout"}""").andExpect(status().isUnprocessableContent)
            .andExpect(jsonPath("$.message").value("Alleen geboekte facturen kunnen terug"))
        val booked = reviewable(t, "booked")
        post(t.r2, "/api/invoices/$booked/reverse", """{"reason":"fout"}""").andExpect(status().isForbidden)
        post(t.r1, "/api/invoices/$booked/reverse", """{"reason":"  "}""").andExpect(status().isBadRequest)
        post(t.r1, "/api/invoices/$booked/reverse", "{}").andExpect(status().isBadRequest)
        assertEquals("booked", row("SELECT status FROM invoice WHERE id = ?", booked)["status"])
    }

    @Test
    @DisplayName("AC48: needs_review afwijzen met reden -> rejected + audit + meldingen afgehandeld; reden leeg -> 400; geboekt -> 422; geen voorraadbeweging")
    fun reject() {
        val t = team()
        val id = reviewable(t)
        sql("INSERT INTO alert(id, practice_id, invoice_id, kind, status) VALUES (?, ?, ?, 'sum_mismatch', 'open')", UUID.randomUUID(), t.practice, id)
        post(t.r2, "/api/invoices/$id/reject", """{"reason":""}""").andExpect(status().isBadRequest)
        post(t.r2, "/api/invoices/$id/reject", """{"reason":"Geen voorraadfactuur (huur)"}""").andExpect(status().isOk)
            .andExpect(jsonPath("$.status").value("rejected")).andExpect(jsonPath("$.statusReason").value("Geen voorraadfactuur (huur)"))
        assertEquals(1, (row("SELECT count(*) c FROM audit_event WHERE entity_id = ? AND action = 'invoice.reject'", id)["c"] as Number).toInt())
        assertEquals("resolved", row("SELECT status FROM alert WHERE invoice_id = ?", id)["status"])
        post(t.r2, "/api/invoices/$id/reject", """{"reason":"nog eens"}""").andExpect(status().isUnprocessableContent)
        val failed = reviewable(t, "extraction_failed")
        post(t.r2, "/api/invoices/$failed/reject", """{"reason":"Onleesbare foto"}""").andExpect(status().isOk)
        val booked = reviewable(t, "booked")
        post(t.r1, "/api/invoices/$booked/reject", """{"reason":"te laat"}""").andExpect(status().isUnprocessableContent)
            .andExpect(jsonPath("$.message").value("Factuur kan niet afgewezen worden (status geboekt); gebruik terugdraaien"))
        post(t.r2, "/api/invoices/$id/reject", """{"reason":"${"x".repeat(501)}"}""").andExpect(status().isBadRequest)
    }
}
