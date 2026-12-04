// implements: [T29, A12, A13, A14, E9, E10, W3, W8, AS26, AC84, AC85, AC86, AC87, AC88, AC89]
package nl.voorraad.stock

import nl.voorraad.support.MutableClock
import nl.voorraad.support.Pg
import nl.voorraad.support.Sessions
import nl.voorraad.support.SpringIT
import nl.voorraad.support.TestClockConfig
import nl.voorraad.support.Users
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.HttpMethod.GET
import org.springframework.http.HttpMethod.POST
import org.springframework.mock.web.MockHttpSession
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.ResultActions
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.math.BigDecimal
import java.sql.Date
import java.time.LocalDate
import java.util.UUID

@AutoConfigureMockMvc
@Import(TestClockConfig::class)
class StockCountTest : SpringIT() {
    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var encoder: PasswordEncoder
    @Autowired lateinit var clock: MutableClock

    @org.junit.jupiter.api.AfterEach fun restoreClock() = clock.set(java.time.Instant.parse("2026-12-04T09:00:00Z"))

    private val glove = UUID.fromString("0193a000-0000-7000-8000-000000000001")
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

    private fun count(q: String, vararg args: Any?) = (rows(q, *args).single().values.single() as Number).toInt()
    private fun eq(expected: String, actual: Any?) = assertEquals(0, BigDecimal(expected).compareTo(BigDecimal(actual.toString())), "verwacht $expected, kreeg $actual")

    private class Ctx(val practice: UUID, val user: UUID, val session: MockHttpSession)
    private fun ctx(role: String = "R2"): Ctx = Users.create(encoder, role = role).let { Ctx(it.practiceId, it.id, Sessions.of(it, role, clock)) }

    private fun product(c: Ctx, name: String, status: String? = null): UUID = UUID.randomUUID().also {
        sql("INSERT INTO product(id, practice_id, name, category_id, stock_unit) VALUES (?, ?, ?, ?, 'doos')", it, c.practice, name, glove)
        if (status == "merged") {
            val target = UUID.randomUUID()
            sql("INSERT INTO product(id, practice_id, name, category_id, stock_unit) VALUES (?, ?, ?, ?, 'doos')", target, c.practice, "doel $name", glove)
            sql("UPDATE product SET status = 'merged', merged_into = ?, merge_factor = 1, merged_at = ? WHERE id = ?", target, Date.valueOf(today()), it)
        }
    }

    private fun receipt(c: Ctx, product: UUID, qty: String, daysAgo: Long, supplier: UUID? = null, priceCents: Long? = null) {
        val inv = UUID.randomUUID(); val line = UUID.randomUUID()
        sql("INSERT INTO invoice(id, practice_id, supplier_id, file_key, file_sha256, mime, status, uploaded_by, extraction_model) VALUES (?, ?, ?, ?, ?, 'application/pdf', 'booked', ?, 'x')", inv, c.practice, supplier, UUID.randomUUID().toString(), (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", ""), c.user)
        sql("INSERT INTO invoice_line(id, practice_id, invoice_id, line_no, raw_description, quantity, unit_price_cents, line_total_cents, line_type, product_id, match_status, units_per_pack) VALUES (?, ?, ?, 1, 'r', ?::numeric, ?, 100, 'product', ?, 'confirmed', 1)", line, c.practice, inv, qty, priceCents, product)
        sql(
            "INSERT INTO stock_movement(id, practice_id, product_id, type, qty_delta, order_qty, units_per_pack_used, occurred_on, invoice_line_id, user_id) VALUES (?, ?, ?, 'receipt', ?::numeric, ?::numeric, 1, ?, ?, ?)",
            UUID.randomUUID(), c.practice, product, qty, qty, Date.valueOf(today().minusDays(daysAgo)), line, c.user,
        )
    }

    private fun counts(c: Ctx, body: String): ResultActions = Sessions.send(mvc, POST, "/api/stock-counts", c.session, body)
    private fun adjust(c: Ctx, body: String): ResultActions = Sessions.send(mvc, POST, "/api/stock-adjustments", c.session, body)
    private fun line(p: UUID, qty: String, on: LocalDate? = null) = """{"productId":"$p","countedQty":$qty${if (on != null) ""","countedOn":"$on"""" else ""}}"""
    private fun nothingStored(c: Ctx) {
        assertEquals(0, count("SELECT count(*) FROM stock_count WHERE practice_id = ?", c.practice))
        assertEquals(0, count("SELECT count(*) FROM stock_movement WHERE practice_id = ? AND type = 'count_correction'", c.practice))
    }

    @Test
    @DisplayName("AC84: ongeldige regel in een batch -> 422 'Regel <n>: ...', lege lijst 400, niets opgeslagen (alles-of-niets)")
    fun allOrNothing() {
        val c = ctx(); val other = ctx()
        val ok = product(c, "Handschoenen"); val ok2 = product(c, "Mondmaskers"); val merged = product(c, "Oud", status = "merged"); val foreign = product(other, "Vreemd")
        counts(c, "[${line(ok, "5")},${line(ok2, "-1")}]").andExpect(status().isUnprocessableContent).andExpect(jsonPath("$.message").value("Regel 2: aantal moet 0 of meer zijn"))
        counts(c, "[${line(ok, "5", today().plusDays(1))}]").andExpect(status().isUnprocessableContent).andExpect(jsonPath("$.message").value("Regel 1: datum niet in de toekomst"))
        counts(c, "[${line(UUID.randomUUID(), "1")}]").andExpect(status().isUnprocessableContent).andExpect(jsonPath("$.message").value("Regel 1: product onbekend"))
        counts(c, "[${line(ok, "1")},${line(foreign, "1")}]").andExpect(status().isUnprocessableContent).andExpect(jsonPath("$.message").value("Regel 2: product onbekend"))
        counts(c, "[${line(merged, "1")}]").andExpect(status().isUnprocessableContent).andExpect(jsonPath("$.message").value("Regel 1: product is samengevoegd"))
        counts(c, "[${line(ok, "1")},${line(ok, "2")}]").andExpect(status().isUnprocessableContent).andExpect(jsonPath("$.message").value("Regel 2: product staat dubbel"))
        counts(c, "[${line(ok, "1.2345")}]").andExpect(status().isUnprocessableContent).andExpect(jsonPath("$.message").value("Regel 1: maximaal 3 decimalen"))
        counts(c, "[${line(ok, "1000000000")}]").andExpect(status().isUnprocessableContent).andExpect(jsonPath("$.message").value("Regel 1: aantal is te groot"))
        counts(c, "[]").andExpect(status().isBadRequest)
        nothingStored(c)
        // grenzen die wel mogen: 0 en 3 decimalen
        counts(c, "[${line(ok, "0")},${line(ok2, "2.125")}]").andExpect(status().isCreated)
        assertEquals(2, count("SELECT count(*) FROM stock_count WHERE practice_id = ?", c.practice))
    }

    @Test
    @DisplayName("AC85: correctie = geteld - verwacht (snapshot 10 -> -2); gelijk aan verwacht geen beweging; vandaag en verleden ok; latere ontvangsten en het dan bekende verbruik tellen na een gedateerde telling mee")
    fun correction() {
        val c = ctx()
        val p = product(c, "Handschoenen nitril M")
        receipt(c, p, "10", 5)
        counts(c, "[${line(p, "8")}]").andExpect(status().isCreated).andExpect(jsonPath("$[0].expectedBefore").value("10.000")).andExpect(jsonPath("$[0].correction").value("-2.000"))
        val sc = rows("SELECT id, counted_qty::text q, expected_qty_at_count::text e, counted_on, kind FROM stock_count WHERE product_id = ?", p).single()
        eq("8", sc["q"]); eq("10", sc["e"]); assertEquals(Date.valueOf(today()), sc["counted_on"]); assertEquals("physical", sc["kind"])
        val m = rows("SELECT qty_delta::text q, occurred_on, stock_count_id, type FROM stock_movement WHERE product_id = ? AND type = 'count_correction'", p).single()
        eq("-2", m["q"]); assertEquals(Date.valueOf(today()), m["occurred_on"]); assertEquals(sc["id"], m["stock_count_id"])
        // gelijk aan verwacht (8): telling opgeslagen, geen tweede correctie
        counts(c, "[${line(p, "8")}]").andExpect(status().isCreated).andExpect(jsonPath("$[0].correction").value("0.000"))
        assertEquals(2, count("SELECT count(*) FROM stock_count WHERE product_id = ?", p))
        assertEquals(1, count("SELECT count(*) FROM stock_movement WHERE product_id = ? AND type = 'count_correction'", p))
        // gedateerde telling (3 dagen terug): verwacht toen = 10; een latere ontvangst (gisteren +5) telt daarna weer mee
        val q = product(c, "Mondmaskers")
        receipt(c, q, "10", 5)
        counts(c, "[${line(q, "7", today().minusDays(3))}]").andExpect(status().isCreated).andExpect(jsonPath("$[0].expectedBefore").value("10.000"))
        receipt(c, q, "5", 1)
        // anker = telling van 7 op -3; +5 van gisteren telt mee; 2 ontvangsten (10 op -5, 5 op -1) geven verbruik 10/4 = 2,5/dag x 3 dagen -> 7 + 5 - 7,5 = 4,5
        counts(c, "[${line(q, "12")}]").andExpect(status().isCreated).andExpect(jsonPath("$[0].expectedBefore").value("4.500")).andExpect(jsonPath("$[0].correction").value("7.500"))
        counts(c, "[${line(q, "1", today().plusDays(1))}]").andExpect(status().isUnprocessableContent)
    }

    @Test
    @DisplayName("AC86/W3: na telling is verwacht = geteld en E11 herberekend; twee tellingen -> methode counts, verbruik (10-4)/10 = 0,6")
    fun estimateAfterCount() {
        val c = ctx()
        val p = product(c, "Desinfectie 1L")
        counts(c, "[${line(p, "10", today().minusDays(10))}]").andExpect(status().isCreated)
        counts(c, "[${line(p, "4")}]").andExpect(status().isCreated).andExpect(jsonPath("$[0].expectedBefore").value("10.000")).andExpect(jsonPath("$[0].expectedAfter").value("4.000"))
        val e = rows("SELECT method, daily_usage::text du, expected_qty::text eq, data_points FROM consumption_estimate WHERE product_id = ?", p).single()
        assertEquals("counts", e["method"]); eq("0.6", e["du"]); eq("4", e["eq"])
    }

    @Test
    @DisplayName("AC87: A13 correctie: reden 3-200 getrimd, aantal 0 -> 400, onbekend/vreemd product 404, E11 herberekend (10 - 3 = 7)")
    fun adjustments() {
        val c = ctx(); val other = ctx()
        val p = product(c, "Handschoenen"); val foreign = product(other, "Vreemd")
        receipt(c, p, "10", 2)
        fun body(product: UUID, qty: String, reason: String) = """{"productId":"$product","qtyDelta":$qty,"reason":"$reason"}"""
        adjust(c, body(p, "-3", "  Breuk  ")).andExpect(status().isCreated)
        val m = rows("SELECT type, qty_delta::text q, reason, occurred_on, user_id FROM stock_movement WHERE product_id = ? AND type = 'manual_adjustment'", p).single()
        eq("-3", m["q"]); assertEquals("Breuk", m["reason"]); assertEquals(Date.valueOf(today()), m["occurred_on"]); assertEquals(c.user, m["user_id"])
        eq("7", rows("SELECT expected_qty::text e FROM consumption_estimate WHERE product_id = ?", p).single()["e"])
        adjust(c, body(p, "1", "ab")).andExpect(status().isBadRequest)
        adjust(c, body(p, "1", "abc")).andExpect(status().isCreated)
        adjust(c, body(p, "1", "x".repeat(200))).andExpect(status().isCreated)
        adjust(c, body(p, "1", "x".repeat(201))).andExpect(status().isBadRequest)
        adjust(c, body(p, "1", "   ")).andExpect(status().isBadRequest)
        adjust(c, body(p, "0", "geen verschil")).andExpect(status().isBadRequest)
        adjust(c, body(foreign, "1", "poging")).andExpect(status().isNotFound)
        adjust(c, body(UUID.randomUUID(), "1", "poging")).andExpect(status().isNotFound)
        assertEquals(3, count("SELECT count(*) FROM stock_movement WHERE practice_id = ? AND type = 'manual_adjustment'", c.practice))
    }

    @Test
    @DisplayName("AC88: A14 historie met bewegingen, tellingen, ontvangsten (prijs, leverancier), verbruik en reeks; nieuwste eerst; vreemd/onbekend product 404")
    fun history() {
        val c = ctx(); val other = ctx()
        val sup = UUID.randomUUID().also { sql("INSERT INTO supplier(id, practice_id, name) VALUES (?, ?, 'Henry Schein')", it, c.practice) }
        val p = product(c, "Handschoenen"); val foreign = product(other, "Vreemd")
        receipt(c, p, "10", 20, supplier = sup, priceCents = 695); receipt(c, p, "10", 10, supplier = sup, priceCents = 700)
        counts(c, "[${line(p, "12")}]").andExpect(status().isCreated)
        clock.advance(java.time.Duration.ofMinutes(1)) // gelijke created_at geeft geen vaste volgorde
        adjust(c, """{"productId":"$p","qtyDelta":-1,"reason":"Verlopen"}""").andExpect(status().isCreated)
        Sessions.send(mvc, GET, "/api/products/$p/history", c.session).andExpect(status().isOk)
            .andExpect(jsonPath("$.movements.length()").value(4)).andExpect(jsonPath("$.movements[0].type").value("manual_adjustment")).andExpect(jsonPath("$.movements[0].reason").value("Verlopen"))
            .andExpect(jsonPath("$.counts.length()").value(1)).andExpect(jsonPath("$.counts[0].countedQty").value("12.000")).andExpect(jsonPath("$.counts[0].expectedQtyAtCount").value("0.000"))
            .andExpect(jsonPath("$.receipts.length()").value(2)).andExpect(jsonPath("$.receipts[0].unitPriceCents").value(700)).andExpect(jsonPath("$.receipts[0].supplierName").value("Henry Schein"))
            .andExpect(jsonPath("$.usage.method").exists()).andExpect(jsonPath("$.series").isArray).andExpect(jsonPath("$.series[0].date").exists()).andExpect(jsonPath("$.series[0].expectedQty").exists())
        Sessions.send(mvc, GET, "/api/products/$foreign/history", c.session).andExpect(status().isNotFound)
        Sessions.send(mvc, GET, "/api/products/${UUID.randomUUID()}/history", c.session).andExpect(status().isNotFound)
    }

    @Test
    @DisplayName("AC89: audit stock.count per regel (voor/na) en stock.adjust, voor P1 en P2; mislukte batch schrijft niets")
    fun audit() {
        for (role in listOf("R1", "R2")) {
            val c = ctx(role)
            val a = product(c, "A $role"); val b = product(c, "B $role")
            counts(c, "[${line(a, "3")},${line(b, "-3")}]").andExpect(status().isUnprocessableContent)
            assertEquals(0, count("SELECT count(*) FROM audit_event WHERE user_id = ?", c.user))
            counts(c, "[${line(a, "3")},${line(b, "4")}]").andExpect(status().isCreated)
            assertEquals(2, count("SELECT count(*) FROM audit_event WHERE user_id = ? AND action = 'stock.count'", c.user))
            val ev = rows("SELECT entity, after::text a FROM audit_event WHERE user_id = ? AND action = 'stock.count' ORDER BY at, id LIMIT 1", c.user).single()
            assertEquals("stock_count", ev["entity"]); assertEquals(true, ev["a"].toString().contains("countedQty"))
            adjust(c, """{"productId":"$a","qtyDelta":2,"reason":"Terugvonden"}""").andExpect(status().isCreated)
            assertEquals(1, count("SELECT count(*) FROM audit_event WHERE user_id = ? AND action = 'stock.adjust'", c.user))
        }
    }
}
