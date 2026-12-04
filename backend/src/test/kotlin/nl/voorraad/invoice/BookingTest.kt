// implements: [T16, AC37, AC38, AC39, AC40, AC41, AC42, AC43, AC44, AC45, A5, DR4, DR5, DR8, W1, W2, W10]
package nl.voorraad.invoice

import nl.voorraad.extraction.ExtractionJob
import nl.voorraad.extraction.ExtractionResult
import nl.voorraad.extraction.PROMPT_VERSION
import nl.voorraad.extraction.StubExtractor
import nl.voorraad.storage.FileStore
import nl.voorraad.support.MutableClock
import nl.voorraad.support.Pg
import nl.voorraad.support.Sessions
import nl.voorraad.support.SpringIT
import nl.voorraad.support.TestClockConfig
import nl.voorraad.support.Users
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.HttpMethod.POST
import org.springframework.http.HttpMethod.PUT
import org.springframework.mock.web.MockHttpSession
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.math.BigDecimal
import java.sql.Timestamp
import java.util.UUID

@AutoConfigureMockMvc
@Import(TestClockConfig::class)
class BookingTest : SpringIT() {
    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var encoder: PasswordEncoder
    @Autowired lateinit var clock: MutableClock
    @Autowired lateinit var job: ExtractionJob
    @Autowired lateinit var stub: StubExtractor
    @Autowired lateinit var files: FileStore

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
    private fun count(q: String, vararg args: Any?) = (row(q, *args).values.single() as Number).toInt()

    private class Ctx(val practice: UUID, val user: UUID, val session: MockHttpSession)

    private fun ctx(): Ctx {
        val u = Users.create(encoder, role = "R2")
        return Ctx(u.practiceId, u.id, Sessions.of(u, "R2", clock))
    }

    private fun supplier(c: Ctx, name: String): UUID = UUID.randomUUID().also { sql("INSERT INTO supplier(id, practice_id, name) VALUES (?, ?, ?)", it, c.practice, name) }

    private fun product(c: Ctx, name: String, unit: String = "doos"): UUID = UUID.randomUUID().also {
        sql("INSERT INTO product(id, practice_id, name, category_id, stock_unit) VALUES (?, ?, ?, ?, ?)", it, c.practice, name, glove, unit)
    }

    private fun article(c: Ctx, supplier: UUID, sku: String, product: UUID, upp: String) = sql(
        "INSERT INTO supplier_article(id, practice_id, supplier_id, supplier_sku, normalized_description, order_unit, units_per_pack, product_id) VALUES (?, ?, ?, ?, ?, 'doos', ?::numeric, ?)",
        UUID.randomUUID(), c.practice, supplier, sku, "artikel $sku", upp, product,
    )

    private fun invoice(c: Ctx, supplier: UUID?, number: String?, totalExcl: Long?, credit: Boolean = false): UUID = UUID.randomUUID().also {
        sql(
            "INSERT INTO invoice(id, practice_id, supplier_id, invoice_number, is_credit_note, file_key, file_sha256, mime, status, uploaded_by, extraction_model, total_excl_cents) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, 'application/pdf', 'needs_review', ?, 'claude-opus-5-5', ?)",
            it, c.practice, supplier, number, credit, UUID.randomUUID().toString(), (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", ""), c.user, totalExcl,
        )
    }

    private fun line(
        c: Ctx, invoice: UUID, no: Int, desc: String, qty: String, total: Long?, type: String = "product", product: UUID? = null,
        match: String? = null, upp: String? = null, sku: String? = null, conf: String? = null, price: Long? = null,
    ) = sql(
        "INSERT INTO invoice_line(id, practice_id, invoice_id, line_no, raw_description, supplier_sku, quantity, unit_price_cents, line_total_cents, line_type, product_id, match_status, units_per_pack, ai_confidence, unit_raw) " +
            "VALUES (?, ?, ?, ?, ?, ?, ?::numeric, ?, ?, ?, ?, ?, ?::numeric, ?::numeric, 'doos')",
        UUID.randomUUID(), c.practice, invoice, no, desc, sku, qty, price, total, type, product, match, upp, conf,
    )

    private fun book(c: Ctx, id: UUID, body: String = "{}") = Sessions.send(mvc, POST, "/api/invoices/$id/book", c.session, body)
    private fun movements(id: UUID) = rows(
        "SELECT m.product_id, m.type, m.qty_delta::text q, m.order_qty::text o, m.units_per_pack_used::text u, m.user_id FROM stock_movement m JOIN invoice_line l ON l.id = m.invoice_line_id WHERE l.invoice_id = ? ORDER BY l.line_no",
        id,
    )

    @Test
    @DisplayName("AC37/W1: som 102,00 vs 101,00 -> 422 'Totaal wijkt 100 cent af — bevestig'; kortingsregel -1,00 toevoegen -> ok -> booked; +10 doos, +2 flacon, verzend geen beweging")
    fun w1() {
        val c = ctx()
        val hs = supplier(c, "Henry Schein")
        val nitril = product(c, "Handschoenen nitril M")
        val desinfectie = product(c, "Desinfectie 1L", unit = "flacon")
        val id = invoice(c, hs, "2026-118", 10100)
        line(c, id, 1, "Handschoenen nitril M doos 100", "10", 6950, product = nitril, match = "auto_sku", upp = "1", sku = "9008123", price = 695)
        line(c, id, 2, "Desinfectie 1L", "2", 2500, product = desinfectie, match = "ai_suggested", conf = "0.82", upp = "1", price = 1250)
        line(c, id, 3, "Verzendkosten", "1", 750, type = "shipping")
        sql("UPDATE invoice SET sum_check = 'mismatch' WHERE id = ?", id)
        sql("INSERT INTO alert(id, practice_id, invoice_id, kind, status) VALUES (?, ?, ?, 'sum_mismatch', 'open')", UUID.randomUUID(), c.practice, id)

        book(c, id).andExpect(status().isUnprocessableContent)
            .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.startsWith("Totaal wijkt 100 cent af — bevestig")))
        assertEquals("needs_review", row("SELECT status FROM invoice WHERE id = ?", id)["status"])

        Sessions.send(mvc, PUT, "/api/invoices/$id/lines", c.session, """{"version":0,"lines":[{"add":true,"description":"Korting","quantity":1,"lineTotalCents":-100,"lineType":"discount"}]}""")
            .andExpect(status().isOk).andExpect(jsonPath("$.sumCheck").value("ok")).andExpect(jsonPath("$.lines[3].lineNo").value(4))
        book(c, id).andExpect(status().isOk).andExpect(jsonPath("$.status").value("booked"))

        val m = movements(id)
        assertEquals(2, m.size, "verzend- en kortingsregel geven geen beweging")
        assertEquals(listOf(nitril, desinfectie), m.map { it["product_id"] })
        assertEquals(listOf("10.000", "2.000"), m.map { it["q"] })
        assertTrue(m.all { it["type"] == "receipt" && it["user_id"] == c.user })
        val inv = row("SELECT status, booked_by, booked_at, sum_check FROM invoice WHERE id = ?", id)
        assertEquals(c.user, inv["booked_by"]); assertNotNull(inv["booked_at"]); assertEquals("ok", inv["sum_check"])
        assertEquals(1, count("SELECT count(*) FROM audit_event WHERE entity_id = ? AND action = 'invoice.book'", id))
        assertEquals("resolved", row("SELECT status FROM alert WHERE invoice_id = ?", id)["status"], "sum_mismatch-melding afgehandeld")
        assertEquals(695L, row("SELECT last_unit_price_cents FROM product WHERE id = ?", nitril)["last_unit_price_cents"])
        book(c, id).andExpect(status().isUnprocessableContent).andExpect(jsonPath("$.message").value("Factuur kan niet geboekt worden (status geboekt)"))
    }

    @Test
    @DisplayName("AC38: mismatch + confirmMismatch=true -> booked + audit invoice.book_with_mismatch; totaal niet gelezen -> unknown, boeken toegestaan")
    fun confirmMismatch() {
        val c = ctx()
        val p = product(c, "P")
        val id = invoice(c, null, null, 1000)
        line(c, id, 1, "P", "1", 900, product = p, match = "confirmed", upp = "1")
        book(c, id, """{"confirmMismatch":true}""").andExpect(status().isOk).andExpect(jsonPath("$.status").value("booked")).andExpect(jsonPath("$.sumCheck").value("mismatch"))
        assertEquals(1, count("SELECT count(*) FROM audit_event WHERE entity_id = ? AND action = 'invoice.book_with_mismatch'", id))
        val unknown = invoice(c, null, null, null)
        line(c, unknown, 1, "P", "1", 900, product = p, match = "confirmed", upp = "1")
        book(c, unknown).andExpect(status().isOk).andExpect(jsonPath("$.sumCheck").value("unknown"))
        assertEquals(1, count("SELECT count(*) FROM audit_event WHERE entity_id = ? AND action = 'invoice.book'", unknown))
    }

    @Test
    @DisplayName("AC39/DR5: 2026-118 van L al geboekt -> 409 met link; andere leverancier met hetzelfde nummer -> ok")
    fun duplicateNumber() {
        val c = ctx()
        val l = supplier(c, "Henry Schein")
        val other = supplier(c, "Dentsply")
        val p = product(c, "P")
        val first = invoice(c, l, "2026-118", 100)
        line(c, first, 1, "P", "1", 100, product = p, match = "confirmed", upp = "1")
        book(c, first).andExpect(status().isOk)
        val second = invoice(c, l, "2026-118", 100)
        line(c, second, 1, "P", "1", 100, product = p, match = "confirmed", upp = "1")
        book(c, second).andExpect(status().isConflict)
            .andExpect(jsonPath("$.message").value("Factuur 2026-118 van Henry Schein is al geboekt"))
            .andExpect(jsonPath("$.ref").value("/api/invoices/$first"))
        assertEquals(0, movements(second).size)
        val third = invoice(c, other, "2026-118", 100)
        line(c, third, 1, "P", "1", 100, product = p, match = "confirmed", upp = "1")
        book(c, third).andExpect(status().isOk)
    }

    @Test
    @DisplayName("AC40/X6: productregel zonder koppeling of met AI-suggestie < 0,60 -> 422 'Regel 2 heeft nog geen product'; niets geboekt; genegeerde regel mag")
    fun unresolvedLine() {
        val c = ctx()
        val p = product(c, "P")
        val id = invoice(c, null, null, 300)
        line(c, id, 1, "P", "1", 100, product = p, match = "confirmed", upp = "1")
        line(c, id, 2, "Onbekend", "1", 100)
        line(c, id, 3, "Proefmonster", "1", 100, match = "ignored")
        book(c, id).andExpect(status().isUnprocessableContent).andExpect(jsonPath("$.message").value("Regel 2 heeft nog geen product"))
        sql("UPDATE invoice_line SET product_id = ?, match_status = 'ai_suggested', ai_confidence = 0.59 WHERE invoice_id = ? AND line_no = 2", p, id)
        book(c, id).andExpect(status().isUnprocessableContent).andExpect(jsonPath("$.message").value("Regel 2 heeft nog geen product"))
        assertEquals(0, movements(id).size)
        assertEquals("needs_review", row("SELECT status FROM invoice WHERE id = ?", id)["status"])
        sql("UPDATE invoice_line SET ai_confidence = 0.60, units_per_pack = 1 WHERE invoice_id = ? AND line_no = 2", id)
        book(c, id).andExpect(status().isOk)
        assertEquals(2, movements(id).size, "genegeerde regel geeft geen beweging")
    }

    @Test
    @DisplayName("AC41/W10: nitril M; artikel P upp 1, artikel C upp 2 -> factuur P 10 doos en C 5 doos: +10 en +10, order_qty 10/5, upp-snapshot 1/2")
    fun packConversion() {
        val c = ctx()
        val nitril = product(c, "Handschoenen nitril M")
        val sp = supplier(c, "Leverancier P")
        val sc = supplier(c, "Leverancier C")
        article(c, sp, "P-100", nitril, "1")
        article(c, sc, "C-200", nitril, "2")
        val fp = invoice(c, sp, "P1", 6950)
        line(c, fp, 1, "nitril P doos 100", "10", 6950, product = nitril, match = "auto_sku", upp = "1", sku = "P-100", price = 695)
        val fc = invoice(c, sc, "C1", 6000)
        line(c, fc, 1, "nitril C doos 200", "5", 6000, product = nitril, match = "confirmed", sku = "C-200", price = 1200)
        book(c, fp).andExpect(status().isOk)
        book(c, fc).andExpect(status().isOk)
        val p = movements(fp).single()
        val cm = movements(fc).single()
        assertEquals(listOf("10.000", "10.000", "1.000000", "5.000", "2.000000"), listOf(p["o"], cm["q"], p["u"], cm["o"], cm["u"]))
        assertEquals("10.000", p["q"])
        assertEquals(600L, row("SELECT last_unit_price_cents FROM product WHERE id = ?", nitril)["last_unit_price_cents"], "1200 per doos-200 = 600 per voorraadeenheid")
        assertEquals(1, row("SELECT confirmed_count FROM supplier_article WHERE supplier_id = ? AND supplier_sku = 'C-200'", sc)["confirmed_count"])
    }

    @Test
    @DisplayName("AC42: nieuw artikel zonder aantal per verpakking -> 422 'Regel 1: vul aantal per verpakking in'; A4 met 0 -> 422, 10001 -> 400; 0,5 boekt 3 -> 1,5")
    fun unitsPerPackRequired() {
        val c = ctx()
        val s = supplier(c, "S")
        val p = product(c, "Desinfectie 1L", unit = "flacon 1L")
        val id = invoice(c, s, "X1", 300)
        line(c, id, 1, "Desinfectie 500 ml", "3", 300, product = p, match = "confirmed", sku = "D-500")
        book(c, id).andExpect(status().isUnprocessableContent).andExpect(jsonPath("$.message").value("Regel 1: vul aantal per verpakking in"))
        val put = { body: String -> Sessions.send(mvc, PUT, "/api/invoices/$id/lines", c.session, body) }
        put("""{"version":0,"lines":[{"lineNo":1,"unitsPerPack":0}]}""").andExpect(status().isUnprocessableContent)
            .andExpect(jsonPath("$.message").value("Vul aantal per verpakking in"))
        put("""{"version":0,"lines":[{"lineNo":1,"unitsPerPack":10001}]}""").andExpect(status().isBadRequest)
        put("""{"version":0,"lines":[{"lineNo":1,"unitsPerPack":10000}]}""").andExpect(status().isOk)
        put("""{"version":1,"lines":[{"lineNo":1,"unitsPerPack":"0.5"}]}""").andExpect(status().isOk)
        book(c, id).andExpect(status().isOk)
        assertEquals("1.500", movements(id).single()["q"])
        assertEquals("0.500000", row("SELECT units_per_pack::text u FROM supplier_article WHERE supplier_id = ? AND supplier_sku = 'D-500'", s)["u"])
    }

    @Test
    @DisplayName("AC43/X5: creditnota C 1 doos (upp 2) -> receipt -2")
    fun creditNote() {
        val c = ctx()
        val nitril = product(c, "Handschoenen nitril M")
        val sc = supplier(c, "Leverancier C")
        article(c, sc, "C-200", nitril, "2")
        val id = invoice(c, sc, "CN-1", -1200, credit = true)
        line(c, id, 1, "Retour nitril C", "-1", -1200, product = nitril, match = "auto_sku", upp = "2", sku = "C-200")
        book(c, id).andExpect(status().isOk)
        val m = movements(id).single()
        assertEquals("-2.000", m["q"]); assertEquals("-1.000", m["o"]); assertEquals("receipt", m["type"])
    }

    @Test
    @DisplayName("AC44/W2: nieuw product 'Filtek Supreme XTE A2' (sku 6033A2) boeken -> E6 + E7 (upp 1); volgende factuur met 6033A2 -> auto_sku")
    fun learnArticle() {
        val c = ctx()
        val hs = supplier(c, "Henry Schein")
        val id = invoice(c, hs, "F1", 4200)
        line(c, id, 1, "Filtek Supreme XTE A2 4g spuit", "2", 4200, sku = "6033A2", price = 2100)
        Sessions.send(mvc, PUT, "/api/invoices/$id/lines", c.session, """{"version":0,"lines":[{"lineNo":1,"newProduct":{"name":"Filtek Supreme XTE A2","categoryId":"$glove","stockUnit":"spuit"}}]}""")
            .andExpect(status().isOk)
        book(c, id).andExpect(status().isOk)
        val product = movements(id).single()["product_id"] as UUID
        val e7 = row("SELECT product_id, units_per_pack::text u, confirmed_count, order_unit FROM supplier_article WHERE supplier_id = ? AND supplier_sku = '6033A2'", hs)
        assertEquals(product, e7["product_id"]); assertEquals("1.000000", e7["u"]); assertEquals(1, e7["confirmed_count"]); assertEquals("doos", e7["order_unit"])

        sql("UPDATE invoice SET next_attempt_at = NULL WHERE status IN ('uploaded', 'extracting')")
        val key = UUID.randomUUID().toString()
        files.put(key, "%PDF-1.7 y".toByteArray(), "application/pdf")
        val next = UUID.randomUUID()
        sql(
            "INSERT INTO invoice(id, practice_id, file_key, file_sha256, mime, status, uploaded_by, extraction_model, next_attempt_at) VALUES (?, ?, ?, ?, 'application/pdf', 'uploaded', ?, 'claude-opus-5-5', ?)",
            next, c.practice, key, (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", ""), c.user, Timestamp.from(clock.instant()),
        )
        stub.next = ExtractionResult.Ok(
            """{"supplier_name":"Henry Schein","supplier_vat":null,"invoice_number":"F2","invoice_date":null,"is_credit_note":false,"currency":"EUR","total_excl_cents":2100,"vat_cents":null,"total_incl_cents":null,"lines":[""" +
                """{"line_no":1,"description":"Filtek Supreme XTE A2 4g","supplier_sku":"6033A2","quantity":1,"unit":"spuit","unit_price_cents":2100,"discount_cents":0,"line_total_cents":2100,"vat_rate":21,"line_type":"product","category_suggestion":null,"product_match":{"product_id":null,"confidence":0}}""" +
                """],"warnings":[]}""",
            "claude-opus-5-5", PROMPT_VERSION,
        )
        job.tick()
        val l = row("SELECT product_id, match_status FROM invoice_line WHERE invoice_id = ?", next)
        assertEquals(product, l["product_id"]); assertEquals("auto_sku", l["match_status"])
    }

    @Test
    @DisplayName("AC45: databasefout bij regel 3 -> niets geboekt (één transactie), factuur blijft needs_review")
    fun atomic() {
        val c = ctx()
        val hs = supplier(c, "S")
        val p = product(c, "P")
        val id = invoice(c, hs, "ATOM", 300)
        line(c, id, 1, "a", "1", 100, product = p, match = "confirmed", upp = "1", sku = "A1")
        line(c, id, 2, "b", "1", 100, product = p, match = "confirmed", upp = "1", sku = "A2")
        line(c, id, 3, "c", "333", 100, product = p, match = "confirmed", upp = "1", sku = "A3")
        sql(
            """CREATE OR REPLACE FUNCTION test_fail_line3() RETURNS trigger LANGUAGE plpgsql AS $$
               BEGIN IF NEW.order_qty = 333 THEN RAISE EXCEPTION 'testfout regel 3'; END IF; RETURN NEW; END $$""",
        )
        sql("CREATE TRIGGER test_fail_line3 BEFORE INSERT ON stock_movement FOR EACH ROW EXECUTE FUNCTION test_fail_line3()")
        try {
            val st = book(c, id).andReturn().response.status
            assertTrue(st >= 500, "status $st")
        } finally {
            sql("DROP TRIGGER test_fail_line3 ON stock_movement")
        }
        assertEquals("needs_review", row("SELECT status FROM invoice WHERE id = ?", id)["status"])
        assertEquals(0, movements(id).size)
        assertEquals(0, count("SELECT count(*) FROM supplier_article WHERE supplier_id = ?", hs))
        assertEquals(0, count("SELECT count(*) FROM audit_event WHERE entity_id = ?", id))
        assertEquals(BigDecimal.ZERO.toInt(), row("SELECT version FROM invoice WHERE id = ?", id)["version"])
    }

    @Test
    @DisplayName("A5: twee gelijktijdige boekingen van dezelfde factuur (zonder nummer) -> één 200, één 422; voorraad maar één keer verhoogd")
    fun concurrentBooking() {
        val c = ctx()
        val p = product(c, "P")
        val id = invoice(c, null, null, 100)
        line(c, id, 1, "P", "1", 100, product = p, match = "confirmed", upp = "1")
        // vertraagt de eerste boeking zodat de tweede er gegarandeerd tussen valt
        sql("CREATE OR REPLACE FUNCTION test_slow_receipt() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN PERFORM pg_sleep(0.5); RETURN NEW; END $$")
        sql("CREATE TRIGGER test_slow_receipt BEFORE INSERT ON stock_movement FOR EACH ROW EXECUTE FUNCTION test_slow_receipt()")
        val pool = java.util.concurrent.Executors.newFixedThreadPool(2)
        try {
            val start = java.util.concurrent.CountDownLatch(1)
            val results = (1..2).map { pool.submit<Int> { start.await(); book(c, id).andReturn().response.status } }
            start.countDown()
            assertEquals(listOf(200, 422), results.map { it.get() }.sorted())
        } finally {
            pool.shutdown()
            sql("DROP TRIGGER test_slow_receipt ON stock_movement")
        }
        assertEquals(1, movements(id).size)
    }
}
