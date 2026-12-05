// implements: [A11, E11, N1, AC81, AC82, AC140, T40] — voorraaddashboard: alles uit E11 + een gegroepeerde bewegingen-query, geen herberekening bij het lezen
package nl.voorraad.stock

import com.fasterxml.jackson.annotation.JsonInclude
import nl.voorraad.common.ApiException
import nl.voorraad.common.PracticeTime
import nl.voorraad.tenant.TenantContext
import nl.voorraad.tenant.TenantTx
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.math.BigDecimal
import java.math.RoundingMode
import java.sql.Date
import java.time.Clock
import java.time.ZoneId
import java.util.UUID

@JsonInclude(JsonInclude.Include.NON_NULL)
data class StockItem(
    val productId: UUID, val name: String, val categoryId: UUID, val categoryName: String, val unit: String, val expectedQty: BigDecimal,
    val dailyUsage: BigDecimal?, val method: String, val countInconsistent: Boolean, val avgOrderIntervalDays: BigDecimal?, val ordersLast365: Int,
    val counted: Boolean, val reorderPoint: BigDecimal?, val status: String, val predictedStockoutOn: String?, val lastReceiptOn: String?, val lastPriceCents: Long?,
)

data class StockCounters(val ok: Int, val reorderSoon: Int, val reorderNow: Int, val out: Int, val unknown: Int)
data class StockDashboard(val counters: StockCounters, val items: List<StockItem>)

private val STATUSES = setOf("ok", "reorder_soon", "reorder_now", "out", "unknown")

@Service
class DashboardService(private val jdbc: JdbcTemplate, private val clock: Clock) {
    @TenantTx(readOnly = true)
    fun stock(category: UUID?, status: String?): StockDashboard {
        if (status != null && status !in STATUSES) throw ApiException(HttpStatus.BAD_REQUEST, "validatie", "Onbekende status", "status")
        val practiceId = TenantContext.current()
        val zone = ZoneId.of(jdbc.queryForObject("SELECT timezone FROM practice WHERE id = ?", String::class.java, practiceId)!!)
        val from = Date.valueOf(PracticeTime.today(clock, zone).minusDays(ConsumptionEstimator.WINDOW_DAYS))
        val all = jdbc.query(
            """SELECT p.id, p.name, p.category_id, c.name AS category_name, p.stock_unit, p.last_unit_price_cents,
                      e.expected_qty, e.daily_usage, e.method, e.count_inconsistent, e.reorder_point_qty, coalesce(e.stock_status, 'unknown') AS stock_status, e.predicted_stockout_on,
                      coalesce(r.orders_365, 0) AS orders_365, r.first_on, r.last_on, r.last_any,
                      EXISTS (SELECT 1 FROM stock_count sc WHERE sc.product_id = p.id AND sc.voided_at IS NULL) AS counted,
                      coalesce((SELECT sum(m.qty_delta) FROM stock_movement m WHERE m.product_id = p.id), 0) AS on_hand
               FROM product p
               JOIN category c ON c.id = p.category_id
               LEFT JOIN consumption_estimate e ON e.product_id = p.id
               LEFT JOIN (SELECT m.product_id,
                                 count(*) FILTER (WHERE m.occurred_on >= ?) AS orders_365,
                                 min(m.occurred_on) FILTER (WHERE m.occurred_on >= ?) AS first_on,
                                 max(m.occurred_on) FILTER (WHERE m.occurred_on >= ?) AS last_on,
                                 max(m.occurred_on) AS last_any
                          FROM stock_movement m
                          WHERE m.type = 'receipt' AND m.qty_delta > 0
                            AND NOT EXISTS (SELECT 1 FROM stock_movement x WHERE x.type = 'reversal' AND x.invoice_line_id = m.invoice_line_id)
                          GROUP BY m.product_id) r ON r.product_id = p.id
               WHERE p.practice_id = ? AND p.status = 'active' AND p.tracking ${if (category != null) "AND p.category_id = ?" else ""}""",
            { rs, _ ->
                val orders = rs.getInt("orders_365")
                val first = rs.getDate("first_on")?.toLocalDate()
                val last = rs.getDate("last_on")?.toLocalDate()
                val interval = if (orders >= 2 && first != null && last != null) {
                    BigDecimal(java.time.temporal.ChronoUnit.DAYS.between(first, last)).divide(BigDecimal(orders - 1), 1, RoundingMode.HALF_UP)
                } else null
                StockItem(
                    rs.getObject("id", UUID::class.java), rs.getString("name"), rs.getObject("category_id", UUID::class.java), rs.getString("category_name"), rs.getString("stock_unit"),
                    (rs.getBigDecimal("expected_qty") ?: rs.getBigDecimal("on_hand").max(BigDecimal.ZERO)).setScale(3, RoundingMode.HALF_UP),
                    rs.getBigDecimal("daily_usage"), rs.getString("method") ?: "insufficient_data", rs.getBoolean("count_inconsistent"), interval, orders,
                    rs.getBoolean("counted"), rs.getBigDecimal("reorder_point_qty"), rs.getString("stock_status"), rs.getDate("predicted_stockout_on")?.toString(),
                    rs.getDate("last_any")?.toString(), rs.getLong("last_unit_price_cents").takeUnless { rs.wasNull() },
                )
            },
            *listOfNotNull<Any>(from, from, from, practiceId, category).toTypedArray(),
        )
        val counters = StockCounters(
            all.count { it.status == "ok" }, all.count { it.status == "reorder_soon" }, all.count { it.status == "reorder_now" },
            all.count { it.status == "out" }, all.count { it.status == "unknown" },
        )
        val rank = mapOf("out" to 0, "reorder_now" to 1, "reorder_soon" to 2, "unknown" to 3, "ok" to 4)
        val items = all.filter { status == null || it.status == status }
            .sortedWith(compareBy<StockItem>({ rank.getValue(it.status) }, { it.predictedStockoutOn ?: "9999-12-31" }, { it.name.lowercase() }))
        return StockDashboard(counters, items)
    }
}

@RestController
@RequestMapping("/api/dashboard")
class DashboardController(private val service: DashboardService) {
    @GetMapping("/stock")
    fun stock(@RequestParam(required = false) category: UUID?, @RequestParam(required = false) status: String?): StockDashboard = service.stock(category, status)
}
