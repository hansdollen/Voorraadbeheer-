// implements: [T28, E11, N5, AC78, AC79, AC80, AC83, DR2, DR3, DR9]
package nl.voorraad.stock

import nl.voorraad.support.MutableClock
import nl.voorraad.support.Pg
import nl.voorraad.support.Sessions
import nl.voorraad.support.SpringIT
import nl.voorraad.support.TestClockConfig
import nl.voorraad.support.Users
import nl.voorraad.tenant.TenantContext
import nl.voorraad.tenant.TenantTx
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.HttpMethod.POST
import org.springframework.mock.web.MockHttpSession
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.stereotype.Service
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.result.MockMvcResultMatchers.status
import java.math.BigDecimal
import java.sql.Date
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

@Service
class EstimateProbe(private val estimate: EstimateService) {
    @TenantTx
    fun recompute(vararg ids: UUID) = estimate.recompute(ids.toList())
}

@AutoConfigureMockMvc
@Import(TestClockConfig::class)
class EstimateTest : SpringIT() {
    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var encoder: PasswordEncoder
    @Autowired lateinit var clock: MutableClock
    @Autowired lateinit var probe: EstimateProbe

    private val glove = UUID.fromString("0193a000-0000-7000-8000-000000000001")
    private val start = Instant.parse("2026-12-04T09:00:00Z") // niet terug in de tijd: sessies ouder dan de gebruiker worden geweigerd
    private val originalClock = Instant.parse("2026-12-04T09:00:00Z")

    @BeforeEach fun fixClock() = clock.set(start)
    @AfterEach fun restoreClock() = clock.set(originalClock)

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

    private fun estimate(product: UUID): Map<String, Any?>? = rows("SELECT *, expected_qty::text eq, daily_usage::text du FROM consumption_estimate WHERE product_id = ?", product).singleOrNull()
    private fun eq(expected: String, actual: Any?) = assertEquals(0, BigDecimal(expected).compareTo(BigDecimal(actual.toString())), "verwacht $expected, kreeg $actual")

    private class Ctx(val practice: UUID, val user: UUID, var session: MockHttpSession, val login: () -> MockHttpSession)
    private fun ctx(role: String = "R1"): Ctx = Users.create(encoder, role = role).let { u -> Ctx(u.practiceId, u.id, Sessions.of(u, role, clock)) { Sessions.of(u, role, clock) } }

    /** Sessies gelden maximaal 12 uur: na een sprong in de tijd opnieuw "inloggen". */
    private fun later(c: Ctx, d: Duration) { clock.advance(d); c.session = c.login() }

    private fun supplier(c: Ctx, name: String, lead: Int? = null): UUID = UUID.randomUUID().also {
        sql("INSERT INTO supplier(id, practice_id, name, lead_time_days) VALUES (?, ?, ?, ?)", it, c.practice, name, lead)
    }

    private fun product(c: Ctx, name: String, lead: Int? = null, safety: Int? = null, override: String? = null): UUID = UUID.randomUUID().also {
        sql(
            "INSERT INTO product(id, practice_id, name, category_id, stock_unit, lead_time_days, safety_days, usage_override_per_day) VALUES (?, ?, ?, ?, 'doos', ?, ?, ?::numeric)",
            it, c.practice, name, glove, lead, safety, override,
        )
    }

    private fun invoice(c: Ctx, supplier: UUID?, status: String = "needs_review"): UUID = UUID.randomUUID().also {
        sql(
            "INSERT INTO invoice(id, practice_id, supplier_id, file_key, file_sha256, mime, status, uploaded_by, extraction_model) VALUES (?, ?, ?, ?, ?, 'application/pdf', ?, ?, 'x')",
            it, c.practice, supplier, UUID.randomUUID().toString(), (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", ""), status, c.user,
        )
    }

    private fun line(c: Ctx, invoice: UUID, no: Int, qty: String, product: UUID?): UUID = UUID.randomUUID().also {
        sql(
            "INSERT INTO invoice_line(id, practice_id, invoice_id, line_no, raw_description, quantity, line_total_cents, line_type, product_id, match_status, units_per_pack, unit_raw) " +
                "VALUES (?, ?, ?, ?, 'regel', ?::numeric, 1000, 'product', ?, ?, 1, 'doos')",
            it, c.practice, invoice, no, qty, product, if (product != null) "confirmed" else null,
        )
    }

    /** Ontvangst zoals de boeking die zet, met occurred_on [daysAgo] dagen vóór vandaag. */
    private fun receipt(c: Ctx, product: UUID, supplier: UUID?, qty: String, daysAgo: Long) {
        val inv = invoice(c, supplier, "booked")
        val l = line(c, inv, 1, qty, product)
        sql(
            "INSERT INTO stock_movement(id, practice_id, product_id, type, qty_delta, order_qty, units_per_pack_used, occurred_on, invoice_line_id, user_id) VALUES (?, ?, ?, 'receipt', ?::numeric, ?::numeric, 1, ?, ?, ?)",
            UUID.randomUUID(), c.practice, product, qty, qty, Date.valueOf(today().minusDays(daysAgo)), l, c.user,
        )
    }

    private fun book(c: Ctx, id: UUID) = Sessions.send(mvc, POST, "/api/invoices/$id/book", c.session, "{}")

    @Test
    @DisplayName("AC78: boeken zet synchroon per geraakt product een E11-rij; een mislukte boeking laat geen E11-rij achter")
    fun bookingCreatesEstimates() {
        val c = ctx()
        val a = product(c, "Handschoenen nitril M"); val b = product(c, "Desinfectie 1L"); val d = product(c, "Mondkapjes")
        val ok = invoice(c, null)
        line(c, ok, 1, "10", a); line(c, ok, 2, "2", b)
        assertNull(estimate(a))
        book(c, ok).andExpect(status().isOk)
        val ea = estimate(a)!!
        eq("10", ea["eq"]); assertEquals("insufficient_data", ea["method"]); assertEquals("unknown", ea["stock_status"]); assertNull(ea["du"])
        eq("2", estimate(b)!!["eq"])
        // tweede factuur 30 dagen later: verbruik uit ontvangsten (10/30), verwacht = 20 - 31 dagen x 0,3333
        later(c, Duration.ofDays(30))
        val second = invoice(c, null); line(c, second, 1, "10", a)
        book(c, second).andExpect(status().isOk)
        val e2 = estimate(a)!!
        assertEquals("orders", e2["method"]); eq("0.3333", e2["du"]); assertEquals(2, (e2["data_points"] as Number).toInt()); assertEquals(30, (e2["window_days"] as Number).toInt())
        eq("9.668", e2["eq"])
        // alles of niets: regel 2 heeft geen product -> 422 en dus ook geen E11-rij voor product d
        val bad = invoice(c, null)
        line(c, bad, 1, "5", d); line(c, bad, 2, "1", null)
        book(c, bad).andExpect(status().isUnprocessableContent)
        assertNull(estimate(d))
    }

    @Test
    @DisplayName("AC79: terugdraaien herberekent E11: verwacht terug, en de teruggedraaide ontvangst telt niet meer mee in het verbruik")
    fun reversalRecomputes() {
        val c = ctx()
        val p = product(c, "Handschoenen nitril M")
        val first = invoice(c, null); line(c, first, 1, "10", p)
        book(c, first).andExpect(status().isOk)
        later(c, Duration.ofDays(30))
        val second = invoice(c, null); line(c, second, 1, "20", p)
        book(c, second).andExpect(status().isOk)
        assertEquals("orders", estimate(p)!!["method"])
        Sessions.send(mvc, POST, "/api/invoices/$second/reverse", c.session, """{"reason":"Dubbel geboekt"}""").andExpect(status().isOk)
        val e = estimate(p)!!
        assertEquals("insufficient_data", e["method"]); assertNull(e["du"])
        eq("10", e["eq"])
        Sessions.send(mvc, POST, "/api/invoices/$first/reverse", c.session, """{"reason":"Ook fout"}""").andExpect(status().isOk)
        eq("0", estimate(p)!!["eq"])
    }

    @Test
    @DisplayName("AC80: doorlooptijd product > leverancier (laatste ontvangst) > praktijk; marge product (ook 0) > praktijk; zichtbaar in bestelpunt en status")
    fun leadTimePrecedence() {
        val c = ctx()
        val plain = supplier(c, "Zonder doorlooptijd"); val ten = supplier(c, "Tien dagen", lead = 10)
        // verbruik 1/dag (override), 20 ontvangen 1 dag geleden; anker = dag vóór de ontvangst (AS9) -> 2 dagen verbruik -> verwacht 18
        val a = product(c, "A praktijkstandaard", override = "1")
        val b = product(c, "B leverancier", override = "1")
        val d = product(c, "C product wint van leverancier", lead = 15, override = "1")
        val e = product(c, "D marge 0 wint van praktijk", lead = 15, safety = 0, override = "1")
        receipt(c, a, plain, "20", 1); receipt(c, b, ten, "20", 1); receipt(c, d, ten, "20", 1); receipt(c, e, ten, "20", 1)
        probe.let { p -> TenantContext.runAs(c.practice) { p.recompute(a, b, d, e) } }
        // praktijkstandaard 3 + 7 = 10 -> 18 > 10 + 7 -> ok
        eq("10", estimate(a)!!["reorder_point_qty"]); assertEquals("ok", estimate(a)!!["stock_status"])
        // leverancier 10 + marge 7 = 17 -> 18 <= 17 + 7 -> reorder_soon
        eq("17", estimate(b)!!["reorder_point_qty"]); assertEquals("reorder_soon", estimate(b)!!["stock_status"])
        // product 15 + 7 = 22 -> 18 <= 22 -> reorder_now
        eq("22", estimate(d)!!["reorder_point_qty"]); assertEquals("reorder_now", estimate(d)!!["stock_status"])
        // product 15 + marge 0 = 15 -> 18 <= 22 -> reorder_soon
        eq("15", estimate(e)!!["reorder_point_qty"]); assertEquals("reorder_soon", estimate(e)!!["stock_status"])
        eq("18", estimate(a)!!["eq"]); assertEquals("manual", estimate(a)!!["method"])
        // niet gevolgd of samengevoegd -> geen E11-rij
        sql("UPDATE product SET tracking = false WHERE id = ?", a)
        TenantContext.runAs(c.practice) { probe.recompute(a) }
        assertNull(estimate(a))
    }

    @Test
    @DisplayName("AC83: ontvangsten van een samengevoegd product tellen x merge_factor mee voor het verbruik, maar niet in de voorraadsom van het doelproduct")
    fun mergedReceipts() {
        val c = ctx()
        val a = product(c, "Doelproduct")
        val b = UUID.randomUUID()
        sql(
            "INSERT INTO product(id, practice_id, name, category_id, stock_unit, status, merged_into, merge_factor, merged_at) VALUES (?, ?, 'Samengevoegd', ?, 'doos', 'merged', ?, 2, ?)",
            b, c.practice, glove, a, Date.valueOf(today().minusDays(20)),
        )
        receipt(c, b, null, "10", 60); receipt(c, b, null, "10", 30)
        receipt(c, a, null, "100", 10)
        TenantContext.runAs(c.practice) { probe.recompute(a, b) }
        val e = estimate(a)!!
        // (10x2 + 10x2) / 50 dagen (60 -> 10 geleden) = 0,8; B-ontvangsten zitten niet in de voorraadsom: 100 - 0,8 x 11 = 91,2
        assertEquals("orders", e["method"]); eq("0.8", e["du"]); eq("91.2", e["eq"]); assertEquals(3, (e["data_points"] as Number).toInt())
        assertNull(estimate(b))
    }
}
