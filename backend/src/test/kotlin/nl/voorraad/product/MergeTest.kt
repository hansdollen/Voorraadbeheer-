// implements: [T30, A10, A24, DR9, AS28, W9, AC90, AC91, AC92, AC93, AC94]
package nl.voorraad.product

import nl.voorraad.support.MutableClock
import nl.voorraad.support.Pg
import nl.voorraad.support.Sessions
import nl.voorraad.support.SpringIT
import nl.voorraad.support.TestClockConfig
import nl.voorraad.support.Users
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.HttpMethod.POST
import org.springframework.mock.web.MockHttpSession
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActions
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.math.BigDecimal
import java.sql.Date
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.util.Random
import java.util.UUID

@AutoConfigureMockMvc
@Import(TestClockConfig::class)
class MergeTest : SpringIT() {
    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var encoder: PasswordEncoder
    @Autowired lateinit var clock: MutableClock

    private val glove = UUID.fromString("0193a000-0000-7000-8000-000000000001")
    @AfterEach fun restoreClock() = clock.set(Instant.parse("2026-12-04T09:00:00Z"))
    private fun today(): LocalDate = LocalDate.ofInstant(clock.instant(), java.time.ZoneId.of("Europe/Amsterdam"))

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

    private fun one(q: String, vararg args: Any?) = rows(q, *args).single()
    private fun n(q: String, vararg args: Any?) = (one(q, *args).values.single() as Number).toInt()
    private fun eq(expected: String, actual: Any?) = assertEquals(0, BigDecimal(expected).compareTo(BigDecimal(actual.toString())), "verwacht $expected, kreeg $actual")

    private class Ctx(val practice: UUID, val user: UUID, val session: MockHttpSession, val login: () -> MockHttpSession) { var s = session }
    private fun ctx(role: String = "R1"): Ctx = Users.create(encoder, role = role).let { u -> Ctx(u.practiceId, u.id, Sessions.of(u, role, clock)) { Sessions.of(u, role, clock) } }
    private fun asRole(c: Ctx, role: String): MockHttpSession = Sessions.of(Users.create(encoder, role = role, practiceId = c.practice), role, clock)

    private fun product(c: Ctx, name: String, unit: String = "doos"): UUID = UUID.randomUUID().also {
        sql("INSERT INTO product(id, practice_id, name, category_id, stock_unit) VALUES (?, ?, ?, ?, ?)", it, c.practice, name, glove, unit)
    }

    /** Beweging zoals een boeking die zet; qty in voorraadeenheden, [daysAgo] dagen terug. */
    private fun stock(c: Ctx, product: UUID, qty: String, daysAgo: Long = 0) {
        val inv = UUID.randomUUID(); val line = UUID.randomUUID()
        sql("INSERT INTO invoice(id, practice_id, file_key, file_sha256, mime, status, uploaded_by, extraction_model) VALUES (?, ?, ?, ?, 'application/pdf', 'booked', ?, 'x')", inv, c.practice, UUID.randomUUID().toString(), (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", ""), c.user)
        sql("INSERT INTO invoice_line(id, practice_id, invoice_id, line_no, raw_description, quantity, line_total_cents, line_type, product_id, match_status, units_per_pack) VALUES (?, ?, ?, 1, 'r', ?::numeric, 100, 'product', ?, 'confirmed', 1)", line, c.practice, inv, qty, product)
        sql(
            "INSERT INTO stock_movement(id, practice_id, product_id, type, qty_delta, order_qty, units_per_pack_used, occurred_on, invoice_line_id, user_id) VALUES (?, ?, ?, 'receipt', ?::numeric, ?::numeric, 1, ?, ?, ?)",
            UUID.randomUUID(), c.practice, product, qty, qty, Date.valueOf(today().minusDays(daysAgo)), line, c.user,
        )
    }

    private fun supplier(c: Ctx): UUID = UUID.randomUUID().also { sql("INSERT INTO supplier(id, practice_id, name) VALUES (?, ?, 'Henry Schein')", it, c.practice) }
    private fun article(c: Ctx, sup: UUID, sku: String, product: UUID, upp: String): UUID = UUID.randomUUID().also {
        sql("INSERT INTO supplier_article(id, practice_id, supplier_id, supplier_sku, normalized_description, order_unit, units_per_pack, product_id) VALUES (?, ?, ?, ?, ?, 'doos', ?::numeric, ?)", it, c.practice, sup, sku, "artikel $sku", upp, product)
    }

    private fun preview(c: Ctx, a: UUID, b: UUID, factor: String, s: MockHttpSession = c.session): ResultActions =
        Sessions.send(mvc, POST, "/api/products/$b/merge-preview", s, """{"intoProductId":"$a","factor":$factor}""")

    private fun token(c: Ctx, a: UUID, b: UUID, factor: String): String =
        com.jayway.jsonpath.JsonPath.read(preview(c, a, b, factor).andExpect(status().isOk).andReturn().response.contentAsString, "$.previewToken")

    private fun merge(c: Ctx, a: UUID, b: UUID, factor: String, token: String?, s: MockHttpSession = c.session): ResultActions =
        Sessions.send(mvc, POST, "/api/products/$b/merge", s, """{"intoProductId":"$a","factor":$factor${if (token != null) ""","previewToken":"$token"""" else ""}}""")

    /** A 'doos à 100' verwacht 3, B 'stuk' verwacht 250 (geen ontvangsten tweemaal: geen verbruik, dus verwacht = som). */
    private fun w9(c: Ctx): Triple<UUID, UUID, UUID> {
        val a = product(c, "Handschoenen nitril M"); val b = product(c, "Handschoenen C M", unit = "stuk")
        stock(c, a, "3"); stock(c, b, "250")
        return Triple(a, b, supplier(c))
    }

    @Test
    @DisplayName("AC90/W9: preview A24: verwacht A 3 -> 5,5, verhuizende artikelen, te sluiten meldingen, waarschuwing bij eenheden, token 10 min (9:59 ok, 10:01 -> 409), P2 403, schrijft niets")
    fun preview() {
        val c = ctx()
        val (a, b, sup) = w9(c)
        article(c, sup, "C-100", b, "1"); article(c, sup, "C-200", b, "2")
        sql("INSERT INTO alert(id, practice_id, product_id, kind, status) VALUES (?, ?, ?, 'reorder_now', 'open')", UUID.randomUUID(), c.practice, b)
        sql("INSERT INTO alert(id, practice_id, product_id, kind, status) VALUES (?, ?, ?, 'out_of_stock', 'snoozed')", UUID.randomUUID(), c.practice, b)
        preview(c, a, b, "0.01").andExpect(status().isOk)
            .andExpect(jsonPath("$.expectedBefore").value("3.000")).andExpect(jsonPath("$.expectedAfter").value("5.500")).andExpect(jsonPath("$.expectedSource").value("250.000"))
            .andExpect(jsonPath("$.articlesMoving").value(2)).andExpect(jsonPath("$.alertsClosing").value(2)).andExpect(jsonPath("$.previewToken").isString)
            .andExpect(jsonPath("$.warning").doesNotExist())
        preview(c, a, b, "1").andExpect(status().isOk).andExpect(jsonPath("$.warning").value(org.hamcrest.Matchers.containsString("eenheid")))
        // preview schrijft niets
        assertEquals("active", one("SELECT status FROM product WHERE id = ?", b)["status"])
        assertEquals(0, n("SELECT count(*) FROM stock_count WHERE practice_id = ?", c.practice))
        assertEquals(2, n("SELECT count(*) FROM alert WHERE product_id = ? AND status <> 'resolved'", b))
        // P2 mag niet
        preview(c, a, b, "0.01", asRole(c, "R2")).andExpect(status().isForbidden)
        // token: 9:59 ok, 10:01 verlopen
        val t = token(c, a, b, "0.01")
        clock.advance(Duration.ofSeconds(599))
        val s = c.login()
        merge(c, a, b, "0.01", t, s).andExpect(status().isOk)
        val c2 = ctx(); val (a2, b2, _) = w9(c2)
        val t2 = token(c2, a2, b2, "0.01")
        clock.advance(Duration.ofSeconds(601))
        merge(c2, a2, b2, "0.01", t2, c2.login()).andExpect(status().isConflict)
            .andExpect(jsonPath("$.message").value("Preview verlopen of gegevens gewijzigd — bekijk de preview opnieuw"))
    }

    @Test
    @DisplayName("AC91: ongeldige samenvoegingen: zelf/samengevoegd 422, A gearchiveerd 422, factor 400, token ontbreekt 400, ander paar/factor of gewijzigde gegevens 409, vreemd product 404; niets gewijzigd")
    fun validations() {
        val c = ctx(); val other = ctx()
        val (a, b, _) = w9(c)
        val foreign = product(other, "Vreemd")
        val gone = product(c, "Al weg"); val target = product(c, "Doel")
        sql("UPDATE product SET status = 'merged', merged_into = ?, merge_factor = 1, merged_at = ? WHERE id = ?", target, Date.valueOf(today()), gone)
        val archived = product(c, "Gearchiveerd"); sql("UPDATE product SET status = 'archived' WHERE id = ?", archived)
        val selfMsg = "Kan niet samenvoegen met zichzelf of met een samengevoegd product"
        preview(c, a, a, "1").andExpect(status().isUnprocessableContent).andExpect(jsonPath("$.message").value(selfMsg))
        preview(c, a, gone, "1").andExpect(status().isUnprocessableContent).andExpect(jsonPath("$.message").value(selfMsg))
        preview(c, gone, a, "1").andExpect(status().isUnprocessableContent).andExpect(jsonPath("$.message").value(selfMsg))
        preview(c, archived, b, "1").andExpect(status().isUnprocessableContent).andExpect(jsonPath("$.message").value("Activeer het doelproduct eerst"))
        preview(c, a, b, "0").andExpect(status().isBadRequest).andExpect(jsonPath("$.message").value("Factor moet groter dan 0 zijn"))
        preview(c, a, b, "-1").andExpect(status().isBadRequest)
        preview(c, a, b, "0.0000001").andExpect(status().isBadRequest)
        preview(c, a, b, "1000000").andExpect(status().isBadRequest)
        preview(c, a, foreign, "1").andExpect(status().isNotFound); preview(c, foreign, b, "1").andExpect(status().isNotFound)
        preview(c, a, UUID.randomUUID(), "1").andExpect(status().isNotFound)
        merge(c, a, b, "1", null).andExpect(status().isBadRequest)
        merge(c, a, b, "1", "geen-token").andExpect(status().isConflict)
        val t = token(c, a, b, "0.01")
        merge(c, a, b, "0.02", t).andExpect(status().isConflict) // andere factor
        merge(c, a, product(c, "Ander"), "0.01", t).andExpect(status().isConflict) // ander paar
        sql("UPDATE product SET name = name WHERE id = ?", a) // geen wijziging van tellers: token blijft geldig
        stock(c, b, "1") // gegevens gewijzigd: extra ontvangst
        merge(c, a, b, "0.01", t).andExpect(status().isConflict)
        // token van een andere praktijk
        val other2 = ctx(); val (oa, ob, _) = w9(other2); val ot = token(other2, oa, ob, "0.01")
        merge(c, a, b, "0.01", ot).andExpect(status().isConflict)
        merge(c, a, b, "0", token(c, a, b, "0.01")).andExpect(status().isBadRequest)
        assertEquals("active", one("SELECT status FROM product WHERE id = ?", b)["status"])
        assertEquals(0, n("SELECT count(*) FROM stock_count WHERE practice_id = ?", c.practice))
    }

    @Test
    @DisplayName("AC92: samenvoegen B in A: artikelen x factor, B merged, keten platgeslagen, merge-telling 5,5, meldingen resolved, review-regels verhuisd, audit; fout halverwege laat alles ongemoeid")
    fun effect() {
        val c = ctx()
        val (a, b, sup) = w9(c)
        val chained = product(c, "C eerder in B", unit = "stuk")
        sql("UPDATE product SET status = 'merged', merged_into = ?, merge_factor = 3, merged_at = ? WHERE id = ?", b, Date.valueOf(today().minusDays(30)), chained)
        val art1 = article(c, sup, "C-100", b, "1"); val art2 = article(c, sup, "C-200", b, "2.5"); val own = article(c, sup, "P-100", a, "1")
        val artChained = article(c, sup, "OUD-1", b, "3") // wees bij samenvoegen van chained in b al naar b gewezen
        val alertB = UUID.randomUUID(); sql("INSERT INTO alert(id, practice_id, product_id, kind, status) VALUES (?, ?, ?, 'reorder_now', 'open')", alertB, c.practice, b)
        val alertA = UUID.randomUUID(); sql("INSERT INTO alert(id, practice_id, product_id, kind, status) VALUES (?, ?, ?, 'reorder_now', 'open')", alertA, c.practice, a)
        // review-regel op B (needs_review) en een geboekte regel op B
        val inv = UUID.randomUUID()
        sql("INSERT INTO invoice(id, practice_id, file_key, file_sha256, mime, status, uploaded_by, extraction_model) VALUES (?, ?, ?, ?, 'application/pdf', 'needs_review', ?, 'x')", inv, c.practice, UUID.randomUUID().toString(), (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", ""), c.user)
        sql("INSERT INTO invoice_line(id, practice_id, invoice_id, line_no, raw_description, quantity, line_total_cents, line_type, product_id, match_status, units_per_pack) VALUES (?, ?, ?, 1, 'r', 5, 100, 'product', ?, 'confirmed', 2)", UUID.randomUUID(), c.practice, inv, b)

        val t = token(c, a, b, "0.01")
        merge(c, a, b, "0.01", t).andExpect(status().isOk).andExpect(jsonPath("$.expectedBefore").value("3.000")).andExpect(jsonPath("$.startpoint").value("5.500"))
            .andExpect(jsonPath("$.articlesMoved").value(3)).andExpect(jsonPath("$.alertsResolved").value(1))
        val pb = one("SELECT status, merged_into, merge_factor::text f, merged_at FROM product WHERE id = ?", b)
        assertEquals("merged", pb["status"]); assertEquals(a, pb["merged_into"]); eq("0.01", pb["f"]); assertEquals(Date.valueOf(today()), pb["merged_at"])
        val pc = one("SELECT status, merged_into, merge_factor::text f FROM product WHERE id = ?", chained)
        assertEquals(a, pc["merged_into"]); eq("0.03", pc["f"]) // 3 x 0,01
        listOf(art1 to "0.01", art2 to "0.025", artChained to "0.03").forEach { (id, upp) ->
            val r = one("SELECT product_id, units_per_pack::text u FROM supplier_article WHERE id = ?", id); assertEquals(a, r["product_id"]); eq(upp, r["u"])
        }
        eq("1", one("SELECT units_per_pack::text u FROM supplier_article WHERE id = ?", own)["u"])
        val mc = one("SELECT kind, counted_qty::text q, expected_qty_at_count::text e, counted_on FROM stock_count WHERE product_id = ?", a)
        assertEquals("merge", mc["kind"]); eq("5.5", mc["q"]); eq("3", mc["e"]); assertEquals(Date.valueOf(today()), mc["counted_on"])
        assertEquals("resolved", one("SELECT status FROM alert WHERE id = ?", alertB)["status"]); assertEquals("open", one("SELECT status FROM alert WHERE id = ?", alertA)["status"])
        val l = one("SELECT product_id, units_per_pack::text u FROM invoice_line WHERE invoice_id = ?", inv); assertEquals(a, l["product_id"]); eq("0.02", l["u"])
        assertEquals(1, n("SELECT count(*) FROM invoice_line l JOIN invoice i ON i.id = l.invoice_id WHERE l.product_id = ? AND i.status = 'booked'", b)) // geboekte regel blijft bij B
        val ev = one("SELECT entity_id, after::text a FROM audit_event WHERE action = 'product.merge' AND user_id = ?", c.user)
        assertEquals(b, ev["entity_id"]); assertTrue(ev["a"].toString().contains(art1.toString()) && ev["a"].toString().contains(art2.toString()))
        eq("5.5", one("SELECT expected_qty::text e FROM consumption_estimate WHERE product_id = ?", a)["e"])
        assertEquals(0, n("SELECT count(*) FROM consumption_estimate WHERE product_id = ?", b))
        // niet terug te draaien (AS28) en B kan niet nogmaals
        merge(c, a, b, "0.01", token(c, a, product(c, "X"), "1")).andExpect(status().isUnprocessableContent)
        preview(c, a, b, "0.01").andExpect(status().isUnprocessableContent)

        // alles-of-niets: omrekening geeft > 10.000 per verpakking -> 422 en niets verandert
        val c2 = ctx(); val (a2, b2, sup2) = w9(c2)
        val big = article(c2, sup2, "GROOT", b2, "5000")
        val t2 = token(c2, a2, b2, "3")
        merge(c2, a2, b2, "3", t2).andExpect(status().isUnprocessableContent).andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("meer dan 10.000")))
        assertEquals("active", one("SELECT status FROM product WHERE id = ?", b2)["status"])
        assertEquals(b2, one("SELECT product_id FROM supplier_article WHERE id = ?", big)["product_id"])
        assertEquals(0, n("SELECT count(*) FROM stock_count WHERE practice_id = ?", c2.practice))
    }

    @Test
    @DisplayName("AC93: property: startpunt = verwacht A + verwacht B x f, ketenfactor = product van factoren, artikel-aantal x f; 500 willekeurige gevallen")
    fun property() {
        val r = Random(42)
        repeat(500) {
            val expA = BigDecimal(r.nextInt(2_000_000)).movePointLeft(3)
            val expB = BigDecimal(r.nextInt(2_000_000)).movePointLeft(3)
            val f = BigDecimal(1 + r.nextInt(999_999)).movePointLeft(r.nextInt(7))
            val g = BigDecimal(1 + r.nextInt(9_999)).movePointLeft(r.nextInt(4))
            val upp = BigDecimal(1 + r.nextInt(5_000)).movePointLeft(r.nextInt(4))
            val start = MergeMath.startpoint(expA, expB, f)
            assertEquals(expA + (expB * f).setScale(3, java.math.RoundingMode.HALF_UP), start)
            assertTrue(start >= expA && start.scale() == 3)
            val chain = MergeMath.chainFactor(g, f)
            assertEquals(0, (g * f).setScale(6, java.math.RoundingMode.HALF_UP).compareTo(chain)); assertTrue(chain.signum() >= 0 && chain.scale() == 6)
            val u = MergeMath.articleUnits(upp, f)
            assertEquals(0, (upp * f).setScale(6, java.math.RoundingMode.HALF_UP).compareTo(u))
            assertEquals(u.signum() > 0 && u <= BigDecimal("10000"), MergeMath.articleUnitsValid(u))
        }
        eq("5.5", MergeMath.startpoint(BigDecimal("3"), BigDecimal("250"), BigDecimal("0.01")))
        assertNull(MergeMath.checkFactor(BigDecimal("0.5")))
    }

    @Test
    @DisplayName("AC94: verbruik van A telt ontvangsten van A + B x f (tellingen van B niet); het artikel van B wijst naar A met aantal x f")
    fun usageAfterMerge() {
        val c = ctx()
        val a = product(c, "Doel"); val b = product(c, "Bron", unit = "stuk"); val sup = supplier(c)
        stock(c, b, "100", 60); stock(c, b, "100", 30); stock(c, a, "100", 10)
        sql("INSERT INTO stock_count(id, practice_id, product_id, kind, counted_qty, counted_on, user_id, expected_qty_at_count) VALUES (?, ?, ?, 'physical', 1, ?, ?, 1)", UUID.randomUUID(), c.practice, b, Date.valueOf(today().minusDays(40)), c.user)
        sql("INSERT INTO stock_count(id, practice_id, product_id, kind, counted_qty, counted_on, user_id, expected_qty_at_count) VALUES (?, ?, ?, 'physical', 90, ?, ?, 1)", UUID.randomUUID(), c.practice, b, Date.valueOf(today().minusDays(20)), c.user)
        val art = article(c, sup, "B-SKU", b, "4")
        merge(c, a, b, "0.1", token(c, a, b, "0.1")).andExpect(status().isOk)
        val e = one("SELECT method, daily_usage::text du, data_points FROM consumption_estimate WHERE product_id = ?", a)
        // ontvangsten: B 100 x 0,1 = 10 (60 dgn), B 10 (30 dgn), A 100 (10 dgn): (10 + 10) / 50 dagen = 0,4 (de tellingen van B tellen niet)
        assertEquals("orders", e["method"]); eq("0.4", e["du"]); assertEquals(3, (e["data_points"] as Number).toInt())
        val r = one("SELECT product_id, units_per_pack::text u FROM supplier_article WHERE id = ?", art); assertEquals(a, r["product_id"]); eq("0.4", r["u"])
    }
}
