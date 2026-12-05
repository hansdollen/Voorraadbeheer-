// implements: [T28, T40, E11, DR1, DR2, DR3, N5, PA4, AC78, AC79, AC80, AC83] — E11 herberekenen per product, synchroon in de transactie van de aanroeper
package nl.voorraad.stock

import nl.voorraad.common.PracticeTime
import nl.voorraad.common.UuidV7
import nl.voorraad.tenant.TenantContext
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import java.math.BigDecimal
import java.sql.Date
import java.sql.Timestamp
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

@Service
class EstimateService(private val jdbc: JdbcTemplate, private val clock: Clock) {
    private data class Settings(val zone: ZoneId, val leadDays: Int, val safetyDays: Int)

    private fun settings(practiceId: UUID): Settings = jdbc.queryForObject(
        "SELECT timezone, default_lead_time_days, default_safety_days FROM practice WHERE id = ?",
        { rs, _ -> Settings(ZoneId.of(rs.getString(1)), rs.getInt(2), rs.getInt(3)) }, practiceId,
    )

    /** Moet binnen een tenant-transactie draaien (RLS). Producten die niet (meer) gevolgd worden, krijgen geen E11-rij. */
    fun recompute(productIds: Collection<UUID>) {
        if (productIds.isEmpty()) return
        val practiceId = TenantContext.current()
        val s = settings(practiceId)
        productIds.distinct().forEach { recomputeOne(practiceId, it, s) }
    }

    /** J1/T31: alle gevolgde producten van de praktijk. */
    fun recomputeAll() {
        val practiceId = TenantContext.current()
        val s = settings(practiceId)
        jdbc.queryForList("SELECT id FROM product WHERE practice_id = ? AND status = 'active' AND tracking", UUID::class.java, practiceId)
            .filterNotNull().forEach { recomputeOne(practiceId, it, s) }
    }

    private fun recomputeOne(practiceId: UUID, productId: UUID, s: Settings) {
        data class P(val lead: Int?, val safety: Int?, val override: BigDecimal?, val tracking: Boolean, val status: String)
        val p = jdbc.query(
            "SELECT lead_time_days, safety_days, usage_override_per_day, tracking, status FROM product WHERE id = ? AND practice_id = ?",
            { rs, _ ->
                P(rs.getInt(1).takeUnless { rs.wasNull() }, rs.getInt(2).takeUnless { rs.wasNull() }, rs.getBigDecimal(3), rs.getBoolean(4), rs.getString(5))
            },
            productId, practiceId,
        ).firstOrNull()
        if (p == null || p.status == "merged" || !p.tracking) {
            jdbc.update("DELETE FROM consumption_estimate WHERE product_id = ? AND practice_id = ?", productId, practiceId)
            resolveAlerts(practiceId, productId, null)
            return
        }
        val today = PracticeTime.today(clock, s.zone)
        val (counts, own, merged) = load(practiceId, productId)
        val usage = ConsumptionEstimator.usage(today, p.override, counts, own + merged)
        val expected = Expected.qty(today, counts, own, usage.perDay)
        val lead = Reorder.leadTimeDays(p.lead, lastSupplierLead(practiceId, productId), s.leadDays)
        val safety = p.safety ?: s.safetyDays
        val a = Reorder.assess(today, expected, usage.perDay, lead, safety)
        jdbc.update(
            """INSERT INTO consumption_estimate (product_id, practice_id, daily_usage, method, data_points, window_days, expected_qty, reorder_point_qty, predicted_stockout_on,
                                                 stock_status, computed_at, count_inconsistent)
               VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
               ON CONFLICT (product_id) DO UPDATE SET daily_usage = EXCLUDED.daily_usage, method = EXCLUDED.method, data_points = EXCLUDED.data_points,
                   window_days = EXCLUDED.window_days, expected_qty = EXCLUDED.expected_qty, reorder_point_qty = EXCLUDED.reorder_point_qty,
                   predicted_stockout_on = EXCLUDED.predicted_stockout_on, stock_status = EXCLUDED.stock_status, computed_at = EXCLUDED.computed_at,
                   count_inconsistent = EXCLUDED.count_inconsistent""",
            productId, practiceId, usage.perDay, usage.method.name.lowercase(), usage.dataPoints, usage.windowDays, expected,
            a.reorderPoint?.setScale(3, java.math.RoundingMode.HALF_UP), a.predictedStockoutOn?.let(Date::valueOf), a.status.name.lowercase(),
            Timestamp.from(clock.instant()), usage.countInconsistent,
        )
        syncAlerts(practiceId, productId, a.status)
    }

    /** E12: status reorder_now/out opent een melding (max 1 per product+soort); ok/reorder_soon sluit ze; unknown laat ze zoals ze zijn. */
    private fun syncAlerts(practiceId: UUID, productId: UUID, status: StockStatus) {
        val kind = when (status) {
            StockStatus.REORDER_NOW -> "reorder_now"
            StockStatus.OUT -> "out_of_stock"
            StockStatus.OK, StockStatus.REORDER_SOON -> { resolveAlerts(practiceId, productId, null); return }
            StockStatus.UNKNOWN -> return
        }
        resolveAlerts(practiceId, productId, kind)
        val now = Timestamp.from(clock.instant())
        jdbc.update(
            "INSERT INTO alert (id, practice_id, product_id, kind, status, created_at) VALUES (?, ?, ?, ?, 'open', ?) ON CONFLICT DO NOTHING",
            UuidV7.next(now.time), practiceId, productId, kind, now,
        )
    }

    /** Sluit de open meldingen van het product, behalve die van soort [keep]. */
    private fun resolveAlerts(practiceId: UUID, productId: UUID, keep: String?) {
        jdbc.update(
            "UPDATE alert SET status = 'resolved', resolved_at = ? WHERE practice_id = ? AND product_id = ? AND status IN ('open', 'acknowledged', 'snoozed') AND (?::text IS NULL OR kind <> ?)",
            Timestamp.from(clock.instant()), practiceId, productId, keep, keep,
        )
    }

    /** DR3: doorlooptijd in dagen van het product (product > laatste leverancier > praktijk). */
    fun leadDays(productId: UUID): Int {
        val practiceId = TenantContext.current()
        val own = jdbc.query("SELECT lead_time_days FROM product WHERE id = ? AND practice_id = ?", { rs, _ -> rs.getInt(1).takeUnless { rs.wasNull() } }, productId, practiceId).firstOrNull()
        return Reorder.leadTimeDays(own, lastSupplierLead(practiceId, productId), settings(practiceId).leadDays)
    }

    private data class Loaded(val counts: List<Count>, val own: List<Movement>, val merged: List<Movement>)

    private fun load(practiceId: UUID, productId: UUID): Loaded {
        val counts = jdbc.query(
            "SELECT kind, counted_qty, counted_on FROM stock_count WHERE product_id = ? AND practice_id = ? AND voided_at IS NULL ORDER BY counted_on, created_at, id",
            { rs, i -> Count(if (rs.getString(1) == "merge") CountKind.MERGE else CountKind.PHYSICAL, rs.getBigDecimal(2), rs.getDate(3).toLocalDate(), i.toLong()) },
            productId, practiceId,
        )
        val own = movements(practiceId, productId, BigDecimal.ONE)
        // DR2: ontvangsten van samengevoegde producten tellen x merge_factor mee (DR9); de voorraadsom van dit product (DR1) start uit de merge-telling
        val merged = jdbc.query(
            "SELECT id, merge_factor FROM product WHERE merged_into = ? AND practice_id = ? AND status = 'merged'", { rs, _ -> rs.getObject(1, UUID::class.java) to rs.getBigDecimal(2) },
            productId, practiceId,
        ).flatMap { (id, factor) -> movements(practiceId, id, factor) }
        return Loaded(counts, own, merged)
    }

    private fun overrideOf(practiceId: UUID, productId: UUID): BigDecimal? =
        jdbc.query("SELECT usage_override_per_day FROM product WHERE id = ? AND practice_id = ?", { rs, _ -> rs.getBigDecimal(1) }, productId, practiceId).firstOrNull()

    /** DR1 op een willekeurige datum met het verbruik zoals het nu bekend is (snapshot voor A12; AANNAME bij teruggedateerde tellingen). */
    fun expectedOn(productId: UUID, on: LocalDate): BigDecimal {
        val practiceId = TenantContext.current()
        val today = PracticeTime.today(clock, settings(practiceId).zone)
        val (counts, own, merged) = load(practiceId, productId)
        val usage = ConsumptionEstimator.usage(today, overrideOf(practiceId, productId), counts, own + merged)
        return Expected.qty(on, counts, own, usage.perDay)
    }

    /** A24: verbruik van A nadat B (en wat eerder in B was samengevoegd) is samengevoegd met factor [f]. */
    fun usageAfterMerge(aId: UUID, bId: UUID, f: BigDecimal): BigDecimal? {
        val practiceId = TenantContext.current()
        val today = PracticeTime.today(clock, settings(practiceId).zone)
        val a = load(practiceId, aId)
        val b = load(practiceId, bId)
        val viaB = (movements(practiceId, bId, f) + b.merged.map { it.copy(factor = it.factor.multiply(f)) })
        return ConsumptionEstimator.usage(today, overrideOf(practiceId, aId), a.counts, a.own + a.merged + viaB).perDay
    }

    /** A14: verbruik nu en de verwachte voorraad per [stepDays] over de laatste [spanDays] dagen (+ vandaag). */
    fun series(productId: UUID, spanDays: Int = 84, stepDays: Int = 7): Pair<Usage, List<Pair<LocalDate, BigDecimal>>> {
        val practiceId = TenantContext.current()
        val today = PracticeTime.today(clock, settings(practiceId).zone)
        val (counts, own, merged) = load(practiceId, productId)
        val usage = ConsumptionEstimator.usage(today, overrideOf(practiceId, productId), counts, own + merged)
        val dates = (spanDays downTo 1 step stepDays).map { today.minusDays(it.toLong()) } + today
        return usage to dates.map { it to Expected.qty(it, counts, own, usage.perDay) }
    }

    private fun movements(practiceId: UUID, productId: UUID, factor: BigDecimal): List<Movement> = jdbc.query(
        "SELECT type, qty_delta, occurred_on, invoice_line_id FROM stock_movement WHERE product_id = ? AND practice_id = ?",
        { rs, _ ->
            Movement(
                MovementType.valueOf(rs.getString(1).uppercase()), rs.getBigDecimal(2), rs.getDate(3).toLocalDate(),
                rs.getObject(4, UUID::class.java), factor,
            )
        },
        productId, practiceId,
    )

    /** Doorlooptijd van de leverancier van de laatste ontvangst; null als die geen eigen waarde heeft. */
    private fun lastSupplierLead(practiceId: UUID, productId: UUID): Int? = jdbc.query(
        """SELECT s.lead_time_days FROM stock_movement m JOIN invoice_line l ON l.id = m.invoice_line_id JOIN invoice i ON i.id = l.invoice_id
           JOIN supplier s ON s.id = i.supplier_id AND s.practice_id = m.practice_id
           WHERE m.product_id = ? AND m.practice_id = ? AND m.type = 'receipt' ORDER BY m.occurred_on DESC, m.created_at DESC LIMIT 1""",
        { rs, _ -> rs.getInt(1).takeUnless { rs.wasNull() } }, productId, practiceId,
    ).firstOrNull()
}
