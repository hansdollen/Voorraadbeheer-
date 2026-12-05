// implements: [T40, A27, W12, E9, E10, DR1, DR2, AS30, AS37, AS27, PA4, AC137, AC138, AC139, AC140, AC141]
package nl.voorraad.stock

import nl.voorraad.support.MutableClock
import nl.voorraad.support.Pg
import nl.voorraad.support.Sessions
import nl.voorraad.support.SpringIT
import nl.voorraad.support.TestClockConfig
import nl.voorraad.support.Users
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.HttpMethod.GET
import org.springframework.http.HttpMethod.POST
import org.springframework.mock.web.MockHttpServletResponse
import org.springframework.mock.web.MockHttpSession
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.math.BigDecimal
import java.sql.Date
import java.time.LocalDate
import java.util.UUID

@AutoConfigureMockMvc
@Import(TestClockConfig::class)
class CountVoidTest : SpringIT() {
    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var encoder: PasswordEncoder
    @Autowired lateinit var clock: MutableClock

    private val glove = UUID.fromString("0193a000-0000-7000-8000-000000000001")
    private val today = LocalDate.of(2026, 12, 4)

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

    private fun eq(expected: String, actual: Any?) = assertEquals(0, BigDecimal(expected).compareTo(BigDecimal(actual.toString())), "verwacht $expected, kreeg $actual")

    private class Ctx(val practice: UUID, val user: UUID, val session: MockHttpSession)
    private fun ctx(role: String = "R2", practice: UUID? = null): Ctx =
        Users.create(encoder, role = role, practiceId = practice).let { Ctx(it.practiceId, it.id, Sessions.of(it, role, clock)) }

    /** Product met doorlooptijd 3 + marge 7 (bestelpunt = verbruik x 10). */
    private fun product(c: Ctx, name: String = "Composiet A2"): UUID = UUID.randomUUID().also {
        sql("INSERT INTO product(id, practice_id, name, category_id, stock_unit, lead_time_days, safety_days) VALUES (?, ?, ?, ?, 'stuk', 3, 7)", it, c.practice, name, glove)
    }

    private fun receipt(c: Ctx, product: UUID, qty: String, on: LocalDate) {
        val inv = UUID.randomUUID(); val line = UUID.randomUUID()
        sql("INSERT INTO invoice(id, practice_id, file_key, file_sha256, mime, status, uploaded_by, extraction_model) VALUES (?, ?, ?, ?, 'application/pdf', 'booked', ?, 'x')", inv, c.practice, UUID.randomUUID().toString(), (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", ""), c.user)
        sql("INSERT INTO invoice_line(id, practice_id, invoice_id, line_no, raw_description, quantity, unit_price_cents, line_total_cents, line_type, product_id, match_status, units_per_pack) VALUES (?, ?, ?, 1, 'r', ?::numeric, 100, 100, 'product', ?, 'confirmed', 1)", line, c.practice, inv, qty, product)
        sql(
            "INSERT INTO stock_movement(id, practice_id, product_id, type, qty_delta, order_qty, units_per_pack_used, occurred_on, invoice_line_id, user_id) VALUES (?, ?, ?, 'receipt', ?::numeric, ?::numeric, 1, ?, ?, ?)",
            UUID.randomUUID(), c.practice, product, qty, qty, Date.valueOf(on), line, c.user,
        )
    }

    /** Telling via A12; geeft het id van de telling terug. */
    private fun count(c: Ctx, product: UUID, qty: String, on: LocalDate): UUID {
        val body = Sessions.send(mvc, POST, "/api/stock-counts", c.session, """[{"productId":"$product","countedQty":$qty,"countedOn":"$on"}]""")
            .andExpect(status().isCreated).andReturn().response.contentAsString
        return UUID.fromString(Regex("\"countId\":\"([^\"]+)\"").find(body)!!.groupValues[1])
    }

    private fun void(c: Ctx, id: UUID, reason: String?, newQty: String? = null): MockHttpServletResponse {
        val fields = listOfNotNull(reason?.let { "\"reason\":\"$it\"" }, newQty?.let { "\"newCountedQty\":$it" })
        return Sessions.send(mvc, POST, "/api/stock-counts/$id/void", c.session, "{${fields.joinToString(",")}}").andReturn().response
    }

    private fun estimate(product: UUID) = rows("SELECT * FROM consumption_estimate WHERE product_id = ?", product).single()

    @Test
    @DisplayName("AC137 (W12): telling 12 op 01-03, 80 op 15-03; corrigeren naar 8 (typfout) -> 80 ingetrokken, count_void = -(correctie van 80), nieuwe telling 8 op 15-03 is anker, verbruik (12-8)/14 = 0,2857, E11 en meldingen herberekend, audit stock.count_void")
    fun correct() {
        val c = ctx()
        val p = product(c)
        count(c, p, "12", LocalDate.of(2026, 3, 1))
        val wrong = count(c, p, "80", LocalDate.of(2026, 3, 15))
        val correctionOf80 = rows("SELECT qty_delta FROM stock_movement WHERE stock_count_id = ? AND type = 'count_correction'", wrong).single()["qty_delta"] as BigDecimal
        eq("68", correctionOf80) // telling 12 zonder verbruik -> verwacht 12, telling 80: +68
        eq("80", estimate(p)["expected_qty"]) // (12 - 80) / 14 < 0 -> telling onlogisch, geen ontvangsten -> verbruik onbekend; anker 80
        val res = void(c, wrong, "typfout", "8")
        assertEquals(200, res.status, res.contentAsString)
        val voided = rows("SELECT * FROM stock_count WHERE id = ?", wrong).single()
        assertNotNull(voided["voided_at"]); assertEquals(c.user, voided["voided_by"]); assertEquals("typfout", voided["void_reason"])
        eq("80", voided["counted_qty"])
        val voidMove = rows("SELECT * FROM stock_movement WHERE stock_count_id = ? AND type = 'count_void'", wrong).single()
        eq("-68", voidMove["qty_delta"]); assertEquals(Date.valueOf("2026-03-15"), voidMove["occurred_on"]); assertEquals(c.user, voidMove["user_id"])
        val fresh = rows("SELECT * FROM stock_count WHERE product_id = ? AND voided_at IS NULL ORDER BY counted_on DESC, created_at DESC", p).first()
        eq("8", fresh["counted_qty"]); assertEquals(Date.valueOf("2026-03-15"), fresh["counted_on"]); assertEquals("manual", fresh["source"]); assertEquals("physical", fresh["kind"])
        val e = estimate(p)
        assertEquals("counts", e["method"]); eq("0.2857", e["daily_usage"])
        // verwacht vandaag: 8 - 0,2857 x 264 dagen < 0 -> 0 -> op; melding out_of_stock open
        eq("0", e["expected_qty"]); assertEquals("out", e["stock_status"])
        assertEquals(1, rows("SELECT 1 FROM alert WHERE product_id = ? AND kind = 'out_of_stock' AND status = 'open'", p).size)
        val audit = rows("SELECT * FROM audit_event WHERE entity_id = ? AND action = 'stock.count_void'", wrong).single()
        assertEquals(c.user, audit["user_id"])
        assertTrue(audit["before"].toString().contains("\"countedQty\": \"80.000\""), audit["before"].toString())
        assertTrue(audit["after"].toString().contains("\"reason\": \"typfout\"") && audit["after"].toString().contains("\"newCountedQty\": \"8.000\""), audit["after"].toString())
        Sessions.send(mvc, GET, "/api/products/$p/history", c.session, null).andExpect(status().isOk)
            .andExpect(jsonPath("$.counts.length()").value(3))
            .andExpect(jsonPath("$.counts[0].countedQty").value("8.000")).andExpect(jsonPath("$.counts[0].voidedAt").doesNotExist())
            .andExpect(jsonPath("$.counts[1].countedQty").value("80.000")).andExpect(jsonPath("$.counts[1].voidedAt").exists())
            .andExpect(jsonPath("$.counts[1].voidReason").value("typfout")).andExpect(jsonPath("$.counts[1].voidedByName").value("Test Gebruiker"))
            .andExpect(jsonPath("$.counts[0].source").value("manual"))
            .andExpect(jsonPath("$.movements[?(@.type == 'count_void')].qtyDelta").value("-68.000"))
    }

    @Test
    @DisplayName("AC138: reden 2, 3, 200, 201 tekens -> 400, ok, ok, 400 (na trim); new_counted_qty -1 -> 400, 0 ok; meer dan 3 decimalen -> 400")
    fun boundaries() {
        val c = ctx()
        fun fresh(): UUID = count(c, product(c), "5", today)
        assertEquals(400, void(c, fresh(), "ab").status)
        assertEquals(400, void(c, fresh(), "  ab  ").status)
        assertEquals(400, void(c, fresh(), null).status)
        assertEquals(200, void(c, fresh(), "abc").status)
        assertEquals(200, void(c, fresh(), "x".repeat(200)).status)
        val tooLong = void(c, fresh(), "x".repeat(201))
        assertEquals(400, tooLong.status); assertTrue(tooLong.contentAsString.contains("Geef een reden van 3 tot 200 tekens"), tooLong.contentAsString)
        val neg = void(c, fresh(), "typfout", "-1")
        assertEquals(400, neg.status); assertTrue(neg.contentAsString.contains("0 of meer"), neg.contentAsString)
        assertEquals(400, void(c, fresh(), "typfout", "1.0005").status)
        val zero = fresh()
        assertEquals(200, void(c, zero, "typfout", "0").status)
        val p0 = rows("SELECT product_id FROM stock_count WHERE id = ?", zero).single()["product_id"]
        eq("0", rows("SELECT counted_qty FROM stock_count WHERE product_id = ? AND voided_at IS NULL", p0).single()["counted_qty"])
        assertEquals(0, rows("SELECT 1 FROM stock_count WHERE voided_at IS NOT NULL AND void_reason = 'ab'").size, "mislukte intrekking schrijft niets")
    }

    @Test
    @DisplayName("AC139: oudere telling terwijl een nieuwere geldt -> 422; samenvoeg-startpunt -> 422; al ingetrokken -> 422; telling van praktijk B -> 404; onbekend id -> 404")
    fun stateRules() {
        val c = ctx()
        val p = product(c)
        val older = count(c, p, "12", LocalDate.of(2026, 11, 1))
        val newer = count(c, p, "10", LocalDate.of(2026, 11, 15))
        val r1 = void(c, older, "typfout")
        assertEquals(422, r1.status); assertTrue(r1.contentAsString.contains("Alleen de laatste telling"), r1.contentAsString)
        assertEquals(200, void(c, newer, "typfout").status)
        val again = void(c, newer, "typfout")
        assertEquals(422, again.status); assertTrue(again.contentAsString.contains("al ingetrokken"), again.contentAsString)
        assertEquals(200, void(c, older, "ook fout").status, "na intrekken van de nieuwere is de oudere de laatste")
        val merge = UUID.randomUUID()
        sql("INSERT INTO stock_count(id, practice_id, product_id, kind, counted_qty, counted_on, user_id, expected_qty_at_count) VALUES (?, ?, ?, 'merge', 3, ?, ?, 3)", merge, c.practice, p, Date.valueOf(today), c.user)
        val m = void(c, merge, "typfout")
        assertEquals(422, m.status); assertTrue(m.contentAsString.contains("Een startpunt van samenvoegen kun je niet intrekken"), m.contentAsString)
        val b = ctx()
        val foreign = count(b, product(b), "4", today)
        assertEquals(404, void(c, foreign, "typfout").status)
        assertEquals(404, void(c, UUID.randomUUID(), "typfout").status)
        assertNull(rows("SELECT voided_at FROM stock_count WHERE id = ?", foreign).single()["voided_at"])
    }

    @Test
    @DisplayName("AC140: DR2 negeert ingetrokken tellingen (2 tellingen waarvan 1 ingetrokken -> terugval op ontvangsten); enige telling ingetrokken -> 'ongeteld', anker 0 op dag vóór eerste ontvangst; E12 zoals na een telling")
    fun rulesIgnoreVoided() {
        val c = ctx()
        val p = product(c)
        receipt(c, p, "30", LocalDate.of(2026, 10, 1)); receipt(c, p, "30", LocalDate.of(2026, 10, 31))
        count(c, p, "40", LocalDate.of(2026, 11, 10))
        val second = count(c, p, "35", LocalDate.of(2026, 11, 20))
        assertEquals("counts", estimate(p)["method"]); eq("0.5000", estimate(p)["daily_usage"]) // (40 - 35) / 10
        assertEquals(200, void(c, second, "dubbel geteld").status)
        // 1 geldige telling -> geen tellingmethode; ontvangsten: 30 over 30 dagen = 1/dag
        var e = estimate(p)
        assertEquals("orders", e["method"]); eq("1.0000", e["daily_usage"])
        // anker = telling 40 op 10-11; 24 dagen x 1 -> 16; bestelpunt 10 -> binnenkort (16 <= 10 + 7)
        eq("16", e["expected_qty"]); assertEquals("reorder_soon", e["stock_status"])
        val q = product(c, "Alleen telling")
        receipt(c, q, "20", LocalDate.of(2026, 11, 1)); receipt(c, q, "20", LocalDate.of(2026, 11, 21))
        val only = count(c, q, "35", LocalDate.of(2026, 11, 24))
        eq("25", estimate(q)["expected_qty"]) // 35 - 1/dag x 10 dagen
        assertEquals(200, void(c, only, "verkeerd product").status)
        // zonder telling: 0 op 31-10 + 40 ontvangen - 1/dag x 34 dagen = 6 -> bestelpunt 10 -> nu bestellen, melding open
        e = estimate(q)
        eq("6", e["expected_qty"]); assertEquals("reorder_now", e["stock_status"])
        assertEquals(1, rows("SELECT 1 FROM alert WHERE product_id = ? AND kind = 'reorder_now' AND status = 'open'", q).size)
        // telling 35 op 24-11 had correctie 35 - (40 - 24) = +19; intrekken boekt -19
        eq("-19", rows("SELECT qty_delta FROM stock_movement WHERE product_id = ? AND type = 'count_void'", q).single()["qty_delta"])
        Sessions.send(mvc, GET, "/api/dashboard/stock", c.session, null).andExpect(status().isOk)
            .andExpect(jsonPath("$.items[?(@.name == 'Alleen telling')].counted").value(false))
            .andExpect(jsonPath("$.items[?(@.name == 'Composiet A2')].counted").value(true))
    }

    @Test
    @DisplayName("AC141: anon 401; P1 en P2 200; P2 trekt telling van P1 in -> voided_by = P2 en audit met P2, before/after")
    fun roles() {
        val p1 = ctx("R1"); val p2 = ctx("R2", p1.practice)
        val p = product(p1)
        val byOwner = count(p1, p, "7", today)
        assertEquals(401, Sessions.send(mvc, POST, "/api/stock-counts/$byOwner/void", MockHttpSession(), "{\"reason\":\"typfout\"}").andReturn().response.status)
        val res = void(p2, byOwner, "typfout")
        assertEquals(200, res.status)
        assertEquals(p2.user, rows("SELECT voided_by FROM stock_count WHERE id = ?", byOwner).single()["voided_by"])
        val audit = rows("SELECT * FROM audit_event WHERE entity_id = ? AND action = 'stock.count_void'", byOwner).single()
        assertEquals(p2.user, audit["user_id"]); assertNotNull(audit["before"]); assertNotNull(audit["after"])
        val other = count(p1, product(p1, "ander"), "3", today)
        assertEquals(200, void(p1, other, "typfout").status)
    }
}
