// implements: [T28, A11, N1, AC81, AC82]
package nl.voorraad.stock

import nl.voorraad.support.MutableClock
import nl.voorraad.support.Pg
import nl.voorraad.support.Sessions
import nl.voorraad.support.SpringIT
import nl.voorraad.support.TestClockConfig
import nl.voorraad.support.Users
import org.junit.jupiter.api.Assertions.assertTrue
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
import java.sql.Date
import java.time.LocalDate
import java.util.UUID

@AutoConfigureMockMvc
@Import(TestClockConfig::class)
class DashboardTest : SpringIT() {
    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var encoder: PasswordEncoder
    @Autowired lateinit var clock: MutableClock

    private fun sql(q: String, vararg args: Any?) = Pg.owner().use { c ->
        c.prepareStatement(q).use { st -> args.forEachIndexed { i, a -> st.setObject(i + 1, a) }; st.executeUpdate() }
    }

    private fun category(practice: UUID, name: String): UUID = UUID.randomUUID().also { sql("INSERT INTO category(id, practice_id, name) VALUES (?, ?, ?)", it, practice, name) }

    private fun product(practice: UUID, cat: UUID, name: String, tracking: Boolean = true, price: Long? = null): UUID = UUID.randomUUID().also {
        sql("INSERT INTO product(id, practice_id, name, category_id, stock_unit, tracking, last_unit_price_cents) VALUES (?, ?, ?, ?, 'doos', ?, ?)", it, practice, name, cat, tracking, price)
    }

    private fun estimate(practice: UUID, product: UUID, status: String, expected: String, usage: String? = "0.5", point: String? = "5", out: LocalDate? = null) = sql(
        "INSERT INTO consumption_estimate(product_id, practice_id, daily_usage, method, expected_qty, reorder_point_qty, predicted_stockout_on, stock_status) VALUES (?, ?, ?::numeric, 'orders', ?::numeric, ?::numeric, ?, ?)",
        product, practice, usage, expected, point, out?.let(Date::valueOf), status,
    )

    private fun receipt(practice: UUID, user: UUID, product: UUID, daysAgo: Long) {
        val inv = UUID.randomUUID(); val line = UUID.randomUUID()
        sql("INSERT INTO invoice(id, practice_id, file_key, file_sha256, mime, status, uploaded_by, extraction_model) VALUES (?, ?, ?, ?, 'application/pdf', 'booked', ?, 'x')", inv, practice, UUID.randomUUID().toString(), (UUID.randomUUID().toString() + UUID.randomUUID()).replace("-", ""), user)
        sql("INSERT INTO invoice_line(id, practice_id, invoice_id, line_no, raw_description, quantity, line_total_cents, line_type, product_id, match_status, units_per_pack) VALUES (?, ?, ?, 1, 'r', 10, 100, 'product', ?, 'confirmed', 1)", line, practice, inv, product)
        sql(
            "INSERT INTO stock_movement(id, practice_id, product_id, type, qty_delta, order_qty, units_per_pack_used, occurred_on, invoice_line_id, user_id) VALUES (?, ?, ?, 'receipt', 10, 10, 1, ?, ?, ?)",
            UUID.randomUUID(), practice, product, Date.valueOf(LocalDate.ofInstant(clock.instant(), java.time.ZoneId.of("Europe/Amsterdam")).minusDays(daysAgo)), line, user,
        )
    }

    @Test
    @DisplayName("AC81: A11 per product met alle velden, tellers, sortering, filters en alleen eigen praktijk (P1 en P2); zonder E11-rij unknown; samengevoegd en niet-gevolgd ontbreken")
    fun dashboard() {
        val r2 = Users.create(encoder, role = "R2"); val r1 = Users.create(encoder, role = "R1", practiceId = r2.practiceId)
        val other = Users.create(encoder, role = "R2")
        val p = r2.practiceId
        val handschoenen = category(p, "Handschoenen"); val desinfectie = category(p, "Desinfectie")
        val today = LocalDate.ofInstant(clock.instant(), java.time.ZoneId.of("Europe/Amsterdam"))
        val ok = product(p, handschoenen, "Mondmaskers", price = 12); estimate(p, ok, "ok", "40")
        val soon = product(p, handschoenen, "Nitril M", price = 695); estimate(p, soon, "reorder_soon", "7.5", out = today.plusDays(15))
        val now = product(p, desinfectie, "Alcohol 70%"); estimate(p, now, "reorder_now", "4", out = today.plusDays(8))
        val out = product(p, desinfectie, "Spuiten 5ml"); estimate(p, out, "out", "0", out = today)
        val ok2 = product(p, handschoenen, "Wattenrollen"); estimate(p, ok2, "ok", "25")
        val unknown = product(p, handschoenen, "Zonder E11-rij") // geen consumption_estimate -> unknown
        val merged = product(p, handschoenen, "Samengevoegd")
        sql("UPDATE product SET status = 'merged', merged_into = ?, merge_factor = 1, merged_at = ? WHERE id = ?", ok, Date.valueOf(today.minusDays(5)), merged)
        val untracked = product(p, handschoenen, "Niet gevolgd", tracking = false); estimate(p, untracked, "ok", "9")
        // 2 ontvangsten, 20 dagen uit elkaar -> gem. 20,0 dagen, 2 in 365 d
        receipt(p, r2.id, soon, 30); receipt(p, r2.id, soon, 10)
        receipt(p, r2.id, now, 5) // precies 1 ontvangst: wel geteld, geen gemiddelde tussentijd
        sql("INSERT INTO stock_count(id, practice_id, product_id, kind, counted_qty, counted_on, user_id, expected_qty_at_count) VALUES (?, ?, ?, 'physical', 8, ?, ?, 8)", UUID.randomUUID(), p, soon, Date.valueOf(today.minusDays(3)), r2.id)
        // andere praktijk
        val oc = category(other.practiceId, "Handschoenen"); val foreign = product(other.practiceId, oc, "Vreemd product"); estimate(other.practiceId, foreign, "out", "0")

        for ((u, role) in listOf(r2 to "R2", r1 to "R1")) {
            val s = Sessions.of(u, role, clock)
            Sessions.send(mvc, GET, "/api/dashboard/stock", s).andExpect(status().isOk)
                .andExpect(jsonPath("$.counters.ok").value(2)).andExpect(jsonPath("$.counters.reorderSoon").value(1)).andExpect(jsonPath("$.counters.reorderNow").value(1))
                .andExpect(jsonPath("$.counters.out").value(1)).andExpect(jsonPath("$.counters.unknown").value(1))
                .andExpect(jsonPath("$.items.length()").value(6))
                .andExpect(jsonPath("$.items[0].name").value("Spuiten 5ml")).andExpect(jsonPath("$.items[1].name").value("Alcohol 70%"))
                .andExpect(jsonPath("$.items[2].name").value("Nitril M")).andExpect(jsonPath("$.items[3].name").value("Zonder E11-rij")).andExpect(jsonPath("$.items[4].name").value("Mondmaskers")).andExpect(jsonPath("$.items[5].name").value("Wattenrollen"))
                .andExpect(jsonPath("$.items[2].unit").value("doos")).andExpect(jsonPath("$.items[2].expectedQty").value("7.500"))
                .andExpect(jsonPath("$.items[2].dailyUsage").value("0.5000")).andExpect(jsonPath("$.items[2].method").value("orders"))
                .andExpect(jsonPath("$.items[2].avgOrderIntervalDays").value("20.0")).andExpect(jsonPath("$.items[2].ordersLast365").value(2))
                .andExpect(jsonPath("$.items[2].counted").value(true)).andExpect(jsonPath("$.items[2].reorderPoint").value("5.000"))
                .andExpect(jsonPath("$.items[2].predictedStockoutOn").value(today.plusDays(15).toString())).andExpect(jsonPath("$.items[2].lastReceiptOn").value(today.minusDays(10).toString()))
                .andExpect(jsonPath("$.items[2].lastPriceCents").value(695)).andExpect(jsonPath("$.items[3].status").value("unknown")).andExpect(jsonPath("$.items[3].counted").value(false))
                .andExpect(jsonPath("$.items[4].ordersLast365").value(0)).andExpect(jsonPath("$.items[4].avgOrderIntervalDays").doesNotExist())
                .andExpect(jsonPath("$.items[1].ordersLast365").value(1)).andExpect(jsonPath("$.items[1].avgOrderIntervalDays").doesNotExist())
            // filters: categorie en status
            Sessions.send(mvc, GET, "/api/dashboard/stock?category=$desinfectie", s).andExpect(status().isOk)
                .andExpect(jsonPath("$.items.length()").value(2)).andExpect(jsonPath("$.counters.out").value(1)).andExpect(jsonPath("$.counters.ok").value(0))
            Sessions.send(mvc, GET, "/api/dashboard/stock?status=reorder_now", s).andExpect(status().isOk)
                .andExpect(jsonPath("$.items.length()").value(1)).andExpect(jsonPath("$.items[0].name").value("Alcohol 70%")).andExpect(jsonPath("$.counters.ok").value(2))
            Sessions.send(mvc, GET, "/api/dashboard/stock?status=bestaatniet", s).andExpect(status().isBadRequest)
        }
        // de andere praktijk ziet alleen zijn eigen product
        Sessions.send(mvc, GET, "/api/dashboard/stock", Sessions.of(other, "R2", clock)).andExpect(status().isOk)
            .andExpect(jsonPath("$.items.length()").value(1)).andExpect(jsonPath("$.items[0].name").value("Vreemd product"))
    }

    @Test
    @DisplayName("AC82/N1: 2.000 producten, A11 p95 < 800 ms (rooktest; k6 volgt in T36)")
    fun performance() {
        val r2 = Users.create(encoder, role = "R2"); val p = r2.practiceId
        val cat = category(p, "Alles")
        sql("INSERT INTO product(id, practice_id, name, category_id, stock_unit) SELECT gen_random_uuid(), ?, 'Product ' || g, ?, 'stuk' FROM generate_series(1, 2000) g", p, cat)
        sql(
            "INSERT INTO consumption_estimate(product_id, practice_id, daily_usage, method, expected_qty, reorder_point_qty, stock_status) " +
                "SELECT id, practice_id, 0.5, 'orders', 10, 5, (ARRAY['ok','reorder_soon','reorder_now','out','unknown'])[1 + (abs(hashtext(name)) % 5)] FROM product WHERE practice_id = ?", p,
        )
        val s = Sessions.of(r2, "R2", clock)
        Sessions.send(mvc, GET, "/api/dashboard/stock", s).andExpect(status().isOk).andExpect(jsonPath("$.items.length()").value(2000)) // opwarmen
        val times = (1..20).map {
            val t0 = System.nanoTime()
            Sessions.send(mvc, GET, "/api/dashboard/stock", s).andExpect(status().isOk)
            (System.nanoTime() - t0) / 1_000_000
        }.sorted()
        val p95 = times[(times.size * 95 / 100).coerceAtMost(times.size - 1)]
        assertTrue(p95 < 800, "p95 $p95 ms, alle: $times")
    }
}
