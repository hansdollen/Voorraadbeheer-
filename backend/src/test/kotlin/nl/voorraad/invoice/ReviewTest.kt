// implements: [T15, AC34, AC35, AC36, A4, DR6]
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
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.HttpMethod.GET
import org.springframework.http.HttpMethod.PUT
import org.springframework.mock.web.MockHttpSession
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.sql.Timestamp
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

@AutoConfigureMockMvc
@Import(TestClockConfig::class)
class ReviewTest : SpringIT() {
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

    private fun row(q: String, vararg args: Any?): Map<String, Any?> = Pg.owner().use { c ->
        c.prepareStatement(q).use { st ->
            args.forEachIndexed { i, a -> st.setObject(i + 1, a) }
            st.executeQuery().use { rs -> check(rs.next()) { "geen rij" }; (1..rs.metaData.columnCount).associate { rs.metaData.getColumnLabel(it) to rs.getObject(it) } }
        }
    }

    private fun count(q: String, vararg args: Any?) = (row(q, *args).values.single() as Number).toInt()

    private fun user(practice: UUID? = null) = Users.create(encoder, role = "R2", practiceId = practice).let { it to Sessions.of(it, "R2", clock) }

    private fun invoice(practice: UUID, user: UUID, status: String = "needs_review", version: Int = 3, totalExcl: Long? = 7700): UUID = UUID.randomUUID().also {
        sql(
            "INSERT INTO invoice(id, practice_id, file_key, file_sha256, mime, status, uploaded_by, extraction_model, total_excl_cents, sum_check, version) " +
                "VALUES (?, ?, ?, ?, 'application/pdf', ?, ?, 'claude-opus-5-5', ?, 'ok', ?)",
            it, practice, UUID.randomUUID().toString(), (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", ""), status, user, totalExcl, version,
        )
        sql("INSERT INTO invoice_line(id, practice_id, invoice_id, line_no, raw_description, supplier_sku, quantity, unit_price_cents, line_total_cents, line_type) VALUES (?, ?, ?, 1, 'Handschoenen nitril M', '9008123', 10, 695, 6950, 'product')", UUID.randomUUID(), practice, it)
        sql("INSERT INTO invoice_line(id, practice_id, invoice_id, line_no, raw_description, quantity, unit_price_cents, line_total_cents, line_type) VALUES (?, ?, ?, 2, 'Verzendkosten', 1, 750, 750, 'shipping')", UUID.randomUUID(), practice, it)
    }

    private fun product(practice: UUID, name: String): UUID = UUID.randomUUID().also {
        sql("INSERT INTO product(id, practice_id, name, category_id, stock_unit) VALUES (?, ?, ?, ?, 'doos')", it, practice, name, glove)
    }

    private fun put(s: MockHttpSession, id: UUID, body: String) = Sessions.send(mvc, PUT, "/api/invoices/$id/lines", s, body)

    @Test
    @DisplayName("AC34: twee gebruikers met version 3 -> eerste 200 (version 4), tweede 409 'Iemand anders heeft deze factuur gewijzigd — herladen'")
    fun optimisticLocking() {
        val (a, sa) = user()
        val (_, sb) = user(a.practiceId)
        val id = invoice(a.practiceId, a.id)
        put(sa, id, """{"version":3,"lines":[{"lineNo":1,"quantity":12}]}""").andExpect(status().isOk).andExpect(jsonPath("$.version").value(4))
        put(sb, id, """{"version":3,"lines":[{"lineNo":1,"quantity":8}]}""").andExpect(status().isConflict)
            .andExpect(jsonPath("$.message").value("Iemand anders heeft deze factuur gewijzigd — herladen"))
        assertEquals("12.000", row("SELECT quantity::text q FROM invoice_line WHERE invoice_id = ? AND line_no = 1", id)["q"])
    }

    @Test
    @DisplayName("AC34: gelijktijdig met dezelfde version -> precies één 200 en één 409")
    fun concurrentEdits() {
        val (a, sa) = user()
        val (_, sb) = user(a.practiceId)
        val id = invoice(a.practiceId, a.id)
        val start = CountDownLatch(1)
        val pool = Executors.newFixedThreadPool(2)
        val results = listOf(sa to "11", sb to "13").map { (s, q) ->
            pool.submit<Int> { start.await(); put(s, id, """{"version":3,"lines":[{"lineNo":1,"quantity":$q}]}""").andReturn().response.status }
        }
        start.countDown()
        assertEquals(listOf(200, 409), results.map { it.get() }.sorted())
        pool.shutdown()
        assertEquals(4, row("SELECT version FROM invoice WHERE id = ?", id)["version"])
    }

    @Test
    @DisplayName("AC35: factuur geboekt -> 422 'Factuur is niet meer te bewerken (status geboekt)'; ook bij afgewezen en tijdens lezen")
    fun notEditable() {
        val (a, sa) = user()
        for ((st, label) in listOf("booked" to "geboekt", "rejected" to "afgewezen", "extracting" to "wordt gelezen")) {
            val id = invoice(a.practiceId, a.id, status = st)
            put(sa, id, """{"version":3,"lines":[{"lineNo":1,"quantity":12}]}""").andExpect(status().isUnprocessableContent)
                .andExpect(jsonPath("$.message").value("Factuur is niet meer te bewerken (status $label)"))
        }
    }

    @Test
    @DisplayName("A4: aantal/prijs/type/totaal bewerken -> opgeslagen, alleen gewijzigde regel edited_by_user, sum_check opnieuw berekend")
    fun editFields() {
        val (a, sa) = user()
        val id = invoice(a.practiceId, a.id)
        put(sa, id, """{"version":3,"lines":[{"lineNo":1,"quantity":"10.5","unitPriceCents":700,"lineTotalCents":7350,"lineType":"product"}]}""")
            .andExpect(status().isOk).andExpect(jsonPath("$.sumCheck").value("mismatch"))
            .andExpect(jsonPath("$.lines[0].editedByUser").value(true)).andExpect(jsonPath("$.lines[1].editedByUser").value(false))
        val l = row("SELECT quantity::text q, unit_price_cents, line_total_cents FROM invoice_line WHERE invoice_id = ? AND line_no = 1", id)
        assertEquals("10.500", l["q"]); assertEquals(700L, l["unit_price_cents"]); assertEquals(7350L, l["line_total_cents"])
        put(sa, id, """{"version":4,"lines":[{"lineNo":1,"lineTotalCents":6950},{"lineNo":2,"quantity":1,"unitPriceCents":750,"lineType":"shipping"}]}""")
            .andExpect(status().isOk).andExpect(jsonPath("$.sumCheck").value("ok")).andExpect(jsonPath("$.lines[1].editedByUser").value(false))
        put(sa, id, """{"version":5,"lines":[{"lineNo":2,"quantity":1}]}""").andExpect(status().isOk).andExpect(jsonPath("$.version").value(5))
        assertEquals(1, count("SELECT count(*) FROM audit_event WHERE entity_id = ? AND action = 'invoice.lines_edit'", id).coerceAtMost(1))
    }

    @Test
    @DisplayName("A4/DR6: eigen product kiezen -> confirmed; nieuw product -> aangemaakt, new_product, units_per_pack 1; negeren -> ignored")
    fun matchChoices() {
        val (a, sa) = user()
        val id = invoice(a.practiceId, a.id)
        val own = product(a.practiceId, "Handschoenen nitril M")
        put(sa, id, """{"version":3,"lines":[{"lineNo":1,"productId":"$own","unitsPerPack":"100"},{"lineNo":2,"ignore":true}]}""").andExpect(status().isOk)
        val l1 = row("SELECT product_id, match_status, units_per_pack::text u FROM invoice_line WHERE invoice_id = ? AND line_no = 1", id)
        assertEquals(own, l1["product_id"]); assertEquals("confirmed", l1["match_status"]); assertEquals("100.000000", l1["u"])
        assertEquals("ignored", row("SELECT match_status FROM invoice_line WHERE invoice_id = ? AND line_no = 2", id)["match_status"])

        put(sa, id, """{"version":4,"lines":[{"lineNo":1,"newProduct":{"name":"Filtek Supreme XTE A2","categoryId":"$glove","stockUnit":"spuit"}}]}""")
            .andExpect(status().isOk).andExpect(jsonPath("$.lines[0].matchStatus").value("new_product")).andExpect(jsonPath("$.lines[0].preselected").value(true))
        val created = row("SELECT l.product_id, l.units_per_pack::text u, p.name, p.stock_unit, p.category_id, p.practice_id FROM invoice_line l JOIN product p ON p.id = l.product_id WHERE l.invoice_id = ? AND l.line_no = 1", id)
        assertEquals("Filtek Supreme XTE A2", created["name"]); assertEquals("spuit", created["stock_unit"]); assertEquals(glove, created["category_id"])
        assertEquals(a.practiceId, created["practice_id"]); assertEquals("1.000000", created["u"])
        assertEquals(1, count("SELECT count(*) FROM audit_event WHERE action = 'product.create' AND entity_id = ?", created["product_id"]))
    }

    @Test
    @DisplayName("A4/TH6: product of categorie van een andere praktijk -> 422; onbekend regelnummer, aantal 10.001 of twee keuzes tegelijk -> 400")
    fun validation() {
        val (a, sa) = user()
        val id = invoice(a.practiceId, a.id)
        val (b, _) = Pg.newPractice()
        val foreign = product(b, "Product B")
        val foreignCat = UUID.randomUUID().also { sql("INSERT INTO category(id, practice_id, name) VALUES (?, ?, 'Eigen cat B')", it, b) }
        product(a.practiceId, "Eigen product") // praktijk A heeft zelf ook producten: de controle moet op id + praktijk gaan
        put(sa, id, """{"version":3,"lines":[{"lineNo":1,"productId":"$foreign"}]}""").andExpect(status().isUnprocessableContent)
            .andExpect(jsonPath("$.message").value("Onbekend product"))
        put(sa, id, """{"version":3,"lines":[{"lineNo":1,"newProduct":{"name":"X","categoryId":"$foreignCat","stockUnit":"st"}}]}""")
            .andExpect(status().isUnprocessableContent).andExpect(jsonPath("$.message").value("Onbekende categorie"))
        put(sa, id, """{"version":3,"lines":[{"lineNo":9,"quantity":1}]}""").andExpect(status().isBadRequest)
        put(sa, id, """{"version":3,"lines":[{"lineNo":1,"quantity":10001}]}""").andExpect(status().isBadRequest)
        put(sa, id, """{"version":3,"lines":[{"lineNo":1,"unitPriceCents":10000001}]}""").andExpect(status().isBadRequest)
        put(sa, id, """{"version":3,"lines":[{"lineNo":1,"lineType":"cadeau"}]}""").andExpect(status().isBadRequest)
        put(sa, id, """{"version":3,"lines":[{"lineNo":1,"unitsPerPack":0}]}""").andExpect(status().isUnprocessableContent) // AC42: 0 -> 422 (DV24)
        put(sa, id, """{"version":3,"lines":[{"lineNo":1,"unitsPerPack":10001}]}""").andExpect(status().isBadRequest)
        put(sa, id, """{"version":3,"lines":[{"lineNo":1,"productId":"${product(a.practiceId, "P")}","ignore":true}]}""").andExpect(status().isBadRequest)
        put(sa, id, """{"lines":[{"lineNo":1,"quantity":1}]}""").andExpect(status().isBadRequest)
        assertEquals(3, row("SELECT version FROM invoice WHERE id = ?", id)["version"], "niets gewijzigd")
        val other = Users.create(encoder, role = "R2")
        put(Sessions.of(other, "R2", clock), id, """{"version":3,"lines":[{"lineNo":1,"quantity":1}]}""").andExpect(status().isNotFound)
    }

    @Test
    @DisplayName("AC36: J2 met bekende (leverancier, sku) in E7 -> regel auto_sku met units_per_pack; A3 toont voorselectie (0,60 ja, 0,59 nee)")
    fun autoSkuViaJob() {
        val (a, sa) = user()
        val supplier = UUID.randomUUID()
        sql("INSERT INTO supplier(id, practice_id, name) VALUES (?, ?, 'Henry Schein')", supplier, a.practiceId)
        val composite = product(a.practiceId, "Filtek Supreme XTE A2")
        val ai = product(a.practiceId, "Handschoenen nitril M")
        sql(
            "INSERT INTO supplier_article(id, practice_id, supplier_id, supplier_sku, normalized_description, order_unit, units_per_pack, product_id) VALUES (?, ?, ?, '6033A2', 'filtek supreme xte a2', 'spuit', 1, ?)",
            UUID.randomUUID(), a.practiceId, supplier, composite,
        )
        sql("UPDATE invoice SET next_attempt_at = NULL WHERE status IN ('uploaded', 'extracting')")
        val key = UUID.randomUUID().toString()
        files.put(key, "%PDF-1.7 x".toByteArray(), "application/pdf")
        val id = UUID.randomUUID()
        sql(
            "INSERT INTO invoice(id, practice_id, file_key, file_sha256, mime, status, uploaded_by, extraction_model, next_attempt_at) VALUES (?, ?, ?, ?, 'application/pdf', 'uploaded', ?, 'claude-opus-5-5', ?)",
            id, a.practiceId, key, (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", ""), a.id, Timestamp.from(clock.instant()),
        )
        fun l(no: Int, sku: String?, pid: UUID?, conf: String) =
            """{"line_no":$no,"description":"r$no","supplier_sku":${sku?.let { "\"$it\"" } ?: "null"},"quantity":1,"unit":null,"unit_price_cents":100,"discount_cents":0,"line_total_cents":100,"vat_rate":21,"line_type":"product","category_suggestion":null,"product_match":{"product_id":${pid?.let { "\"$it\"" } ?: "null"},"confidence":$conf}}"""
        stub.next = ExtractionResult.Ok(
            """{"supplier_name":"Henry Schein","supplier_vat":null,"invoice_number":"1","invoice_date":null,"is_credit_note":false,"currency":"EUR","total_excl_cents":300,"vat_cents":null,"total_incl_cents":null,"lines":[""" +
                l(1, "6033A2", ai, "0.9") + "," + l(2, null, ai, "0.60") + "," + l(3, null, ai, "0.59") + """],"warnings":[]}""",
            "claude-opus-5-5", PROMPT_VERSION,
        )
        job.tick()
        val l1 = row("SELECT product_id, match_status, units_per_pack::text u FROM invoice_line WHERE invoice_id = ? AND line_no = 1", id)
        assertEquals(composite, l1["product_id"]); assertEquals("auto_sku", l1["match_status"]); assertEquals("1.000000", l1["u"])
        Sessions.send(mvc, GET, "/api/invoices/$id", sa).andExpect(status().isOk)
            .andExpect(jsonPath("$.lines[0].preselected").value(true))
            .andExpect(jsonPath("$.lines[1].matchStatus").value("ai_suggested")).andExpect(jsonPath("$.lines[1].preselected").value(true))
            .andExpect(jsonPath("$.lines[2].productId").value(ai.toString())).andExpect(jsonPath("$.lines[2].preselected").value(false))
        assertNotNull(stub.calls.lastOrNull())
    }
}
