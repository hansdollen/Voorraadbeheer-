// implements: [T31, E12, AC95]
package nl.voorraad.stock

import nl.voorraad.support.MutableClock
import nl.voorraad.support.Pg
import nl.voorraad.support.SpringIT
import nl.voorraad.support.TestClockConfig
import nl.voorraad.tenant.TenantContext
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.context.annotation.Import
import java.sql.Date
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

@Import(TestClockConfig::class)
class AlertSyncTest : SpringIT() {
    @Autowired lateinit var clock: MutableClock
    @Autowired lateinit var probe: EstimateProbe

    private val glove = UUID.fromString("0193a000-0000-7000-8000-000000000001")
    private val original = Instant.parse("2026-12-04T09:00:00Z")

    @BeforeEach fun fix() = clock.set(original)
    @AfterEach fun restore() = clock.set(original)

    private fun today(): LocalDate = LocalDate.ofInstant(clock.instant(), ZoneId.of("Europe/Amsterdam"))

    private fun sql(q: String, vararg args: Any?) = Pg.owner().use { c ->
        c.prepareStatement(q).use { st -> args.forEachIndexed { i, a -> st.setObject(i + 1, a) }; st.executeUpdate() }
    }

    private fun alerts(product: UUID): List<Pair<String, String>> = Pg.owner().use { c ->
        c.prepareStatement("SELECT kind, status FROM alert WHERE product_id = ? ORDER BY created_at, kind").use { st ->
            st.setObject(1, product)
            st.executeQuery().use { rs -> generateSequence { if (rs.next()) rs.getString(1) to rs.getString(2) else null }.toList() }
        }
    }

    private fun open(product: UUID) = alerts(product).filter { it.second == "open" }

    private fun product(practice: UUID, override: String? = "1"): UUID = UUID.randomUUID().also {
        sql(
            "INSERT INTO product(id, practice_id, name, category_id, stock_unit, lead_time_days, safety_days, usage_override_per_day) VALUES (?, ?, 'Handschoen', ?, 'doos', 3, 7, ?::numeric)",
            it, practice, glove, override,
        )
    }

    private fun count(practice: UUID, user: UUID, product: UUID, qty: String) =
        sql(
            "INSERT INTO stock_count(id, practice_id, product_id, kind, counted_qty, counted_on, user_id, expected_qty_at_count) VALUES (?, ?, ?, 'physical', ?::numeric, ?, ?, 0)",
            UUID.randomUUID(), practice, product, qty, Date.valueOf(today()), user,
        )

    private fun recompute(practice: UUID, p: UUID) = TenantContext.runAs(practice) { probe.recompute(p) }

    @Test
    @DisplayName("AC95: E11 opent een melding bij reorder_now/out (max 1 open per product+soort), sluit bij ok/reorder_soon, laat unknown ongemoeid en sluit bij niet meer gevolgd")
    fun alertsFollowStatus() {
        val (practice, user) = Pg.newPractice()
        val p = product(practice) // punt = 1 x (3 + 7) = 10, bijna-grens 17

        count(practice, user, p, "5"); recompute(practice, p)
        assertEquals(listOf("reorder_now" to "open"), alerts(p))
        val first = Pg.owner().use { c -> c.prepareStatement("SELECT id FROM alert WHERE product_id = ?").use { st -> st.setObject(1, p); st.executeQuery().use { rs -> rs.next(); rs.getObject(1) } } }

        clock.advance(Duration.ofDays(1)); recompute(practice, p); recompute(practice, p) // verwacht 4: nog steeds reorder_now, dezelfde melding
        assertEquals(1, alerts(p).size)
        assertEquals(first, Pg.owner().use { c -> c.prepareStatement("SELECT id FROM alert WHERE product_id = ?").use { st -> st.setObject(1, p); st.executeQuery().use { rs -> rs.next(); rs.getObject(1) } } })

        count(practice, user, p, "0"); recompute(practice, p) // out: reorder_now dicht, out_of_stock open
        assertEquals(listOf("out_of_stock" to "open"), open(p))
        assertEquals(setOf("reorder_now" to "resolved", "out_of_stock" to "open"), alerts(p).toSet())

        clock.advance(Duration.ofDays(1)); count(practice, user, p, "100"); recompute(practice, p) // ok: alles dicht
        assertEquals(0, open(p).size)
        assertEquals(setOf("reorder_now" to "resolved", "out_of_stock" to "resolved"), alerts(p).toSet())

        clock.advance(Duration.ofDays(1)); count(practice, user, p, "12"); recompute(practice, p) // reorder_soon (<= 17): geen melding
        assertEquals(0, open(p).size)

        // unknown: geen verbruik bekend -> bestaande melding blijft staan
        val u = product(practice, override = null)
        sql("INSERT INTO alert(id, practice_id, product_id, kind, status) VALUES (?, ?, ?, 'reorder_now', 'open')", UUID.randomUUID(), practice, u)
        recompute(practice, u)
        assertEquals(listOf("reorder_now" to "open"), alerts(u))

        // niet meer gevolgd -> melding dicht
        sql("UPDATE product SET tracking = false WHERE id = ?", u)
        recompute(practice, u)
        assertEquals(listOf("reorder_now" to "resolved"), alerts(u))

        // acknowledged/snoozed meldingen sluiten ook als de status weer ok is
        val q = product(practice)
        count(practice, user, q, "3"); recompute(practice, q)
        sql("UPDATE alert SET status = 'acknowledged', acknowledged_at = now() WHERE product_id = ?", q)
        clock.advance(Duration.ofDays(1)); count(practice, user, q, "500"); recompute(practice, q)
        assertEquals(listOf("reorder_now" to "resolved"), alerts(q))
    }
}
