// implements: [A23, DR7, AS19, S9, AC105-AC108, T33] — bestellijst: reorder_now/out per leverancier van de laatste ontvangst, met DR7-voorstel; JSON of CSV
package nl.voorraad.stock

import com.fasterxml.jackson.annotation.JsonInclude
import nl.voorraad.common.ApiException
import nl.voorraad.common.PracticeTime
import nl.voorraad.tenant.TenantContext
import nl.voorraad.tenant.TenantTx
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.math.BigDecimal
import java.math.RoundingMode
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

@JsonInclude(JsonInclude.Include.NON_NULL)
data class OrderArticle(val id: UUID, val sku: String?, val orderUnit: String, val unitsPerPack: BigDecimal, val packs: Int)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class OrderItem(
    val productId: UUID, val name: String, val unit: String, val status: String, val expectedQty: BigDecimal, val reorderPoint: BigDecimal?, val dailyUsage: BigDecimal?,
    val suggestedUnits: Int, val article: OrderArticle?, val lastUnitPriceCents: Long?, val lineTotalCents: Long?, val alertId: UUID?, val alertStatus: String?,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class OrderGroup(val supplierId: UUID?, val supplierName: String?, val items: List<OrderItem>, val subtotalCents: Long?)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class OrderList(val generatedOn: LocalDate, val groups: List<OrderGroup>, val totalCents: Long)

@Service
class OrderListService(private val jdbc: JdbcTemplate, private val clock: Clock) {
    private data class Row(
        val id: UUID, val name: String, val unit: String, val price: Long?, val expected: BigDecimal, val usage: BigDecimal?, val point: BigDecimal?, val status: String,
        val supplierId: UUID?, val supplierName: String?, val sku: String?, val alertId: UUID?, val alertStatus: String?,
    )

    @TenantTx(readOnly = true)
    fun list(): OrderList {
        val practiceId = TenantContext.current()
        val today = PracticeTime.today(clock, ZoneId.of(jdbc.queryForObject("SELECT timezone FROM practice WHERE id = ?", String::class.java, practiceId)!!))
        val rows = jdbc.query(
            """SELECT p.id, p.name, p.stock_unit, p.last_unit_price_cents, e.expected_qty, e.daily_usage, e.reorder_point_qty, e.stock_status,
                      lr.supplier_id, s.name, lr.sku, al.id, al.status
               FROM product p
               JOIN consumption_estimate e ON e.product_id = p.id AND e.practice_id = p.practice_id
               LEFT JOIN LATERAL (
                   SELECT i.supplier_id, l.supplier_sku AS sku FROM stock_movement m
                   JOIN invoice_line l ON l.id = m.invoice_line_id JOIN invoice i ON i.id = l.invoice_id
                   WHERE m.product_id = p.id AND m.practice_id = p.practice_id AND m.type = 'receipt' AND m.qty_delta > 0
                     AND NOT EXISTS (SELECT 1 FROM stock_movement x WHERE x.type = 'reversal' AND x.invoice_line_id = m.invoice_line_id)
                   ORDER BY m.occurred_on DESC, m.created_at DESC LIMIT 1) lr ON true
               LEFT JOIN supplier s ON s.id = lr.supplier_id AND s.practice_id = p.practice_id
               LEFT JOIN LATERAL (
                   SELECT a.id, a.status FROM alert a WHERE a.product_id = p.id AND a.practice_id = p.practice_id AND a.status IN ('open', 'acknowledged')
                     AND a.kind IN ('reorder_now', 'out_of_stock') ORDER BY a.created_at DESC LIMIT 1) al ON true
               WHERE p.practice_id = ? AND p.status = 'active' AND p.tracking AND e.stock_status IN ('reorder_now', 'out')""",
            { rs, _ ->
                Row(
                    rs.getObject(1, UUID::class.java), rs.getString(2), rs.getString(3), rs.getLong(4).takeUnless { rs.wasNull() }, rs.getBigDecimal(5), rs.getBigDecimal(6), rs.getBigDecimal(7),
                    rs.getString(8), rs.getObject(9, UUID::class.java), rs.getString(10), rs.getString(11), rs.getObject(12, UUID::class.java), rs.getString(13),
                )
            },
            practiceId,
        )
        val items = rows.mapNotNull { r ->
            val status = StockStatus.valueOf(r.status.uppercase())
            val need = Reorder.need(Assessment(status, r.point, null), r.expected, r.usage) ?: return@mapNotNull null
            val suggested = Reorder.suggested(need)
            val article = r.supplierId?.let { articleFor(practiceId, r.id, it, r.sku) }?.let { a -> a.copy(packs = Reorder.packs(BigDecimal(suggested), a.unitsPerPack)) }
            val units = if (article != null) BigDecimal(article.packs).multiply(article.unitsPerPack) else BigDecimal(suggested)
            val total = r.price?.let { units.multiply(BigDecimal(it)).setScale(0, RoundingMode.HALF_UP).toLong() }
            r.supplierId to OrderItem(r.id, r.name, r.unit, r.status, r.expected, r.point, r.usage, suggested, article, r.price, total, r.alertId, r.alertStatus) to r.supplierName
        }
        val rank = mapOf("out" to 0, "reorder_now" to 1)
        val groups = items.groupBy { it.first.first to it.second }.map { (key, list) ->
            val sorted = list.map { it.first.second }.sortedWith(compareBy({ rank.getValue(it.status) }, { it.name.lowercase() }))
            val totals = sorted.mapNotNull { it.lineTotalCents }
            OrderGroup(key.first, key.second, sorted, if (totals.isEmpty()) null else totals.sum())
        }.sortedWith(compareBy({ it.supplierName == null }, { it.supplierName?.lowercase() ?: "" }))
        return OrderList(today, groups, groups.sumOf { it.subtotalCents ?: 0L })
    }

    /** Het laatst gebruikte artikel van deze leverancier voor het product (sku van de laatste ontvangst gaat voor). */
    private fun articleFor(practiceId: UUID, productId: UUID, supplierId: UUID, sku: String?): OrderArticle? = jdbc.query(
        """SELECT id, supplier_sku, order_unit, units_per_pack FROM supplier_article
           WHERE practice_id = ? AND product_id = ? AND supplier_id = ?
           ORDER BY (supplier_sku IS NOT DISTINCT FROM ?) DESC, last_seen_at DESC, id LIMIT 1""",
        { rs, _ -> OrderArticle(rs.getObject(1, UUID::class.java), rs.getString(2), rs.getString(3), rs.getBigDecimal(4), 0) }, practiceId, productId, supplierId, sku,
    ).firstOrNull()
}

/** CSV voor Excel (nl): BOM, ; als scheiding, komma als decimaalteken; tekstvelden die met een formuleteken beginnen krijgen een ' (CSV-injectie). */
object OrderCsv {
    private const val SEP = ";"
    private val HEADER = listOf(
        "Leverancier", "Product", "SKU", "Verwacht", "Eenheid", "Voorgesteld aantal (eenheden)", "Besteleenheid", "Aantal verpakkingen", "Laatste prijs per eenheid (EUR)", "Regeltotaal (EUR)",
    )

    fun text(value: String?): String {
        val v = value ?: ""
        val safe = if (v.isNotEmpty() && v[0] in "=+-@\t\r") "'$v" else v
        return if (safe.any { it == ';' || it == '"' || it == '\n' || it == '\r' }) "\"" + safe.replace("\"", "\"\"") + "\"" else safe
    }

    private fun euro(cents: Long?): String = cents?.let { BigDecimal(it).movePointLeft(2).setScale(2).toPlainString().replace('.', ',') } ?: ""

    fun render(list: OrderList): ByteArray {
        val sb = StringBuilder("﻿").append(HEADER.joinToString(SEP)).append("\r\n")
        for (g in list.groups) for (i in g.items) {
            sb.append(
                listOf(
                    text(g.supplierName ?: "Onbekend"), text(i.name), text(i.article?.sku), i.expectedQty.setScale(3, RoundingMode.HALF_UP).toPlainString().replace('.', ','), text(i.unit),
                    i.suggestedUnits.toString(), text(i.article?.orderUnit), i.article?.packs?.toString() ?: "", euro(i.lastUnitPriceCents), euro(i.lineTotalCents),
                ).joinToString(SEP),
            ).append("\r\n")
        }
        return sb.toString().toByteArray(Charsets.UTF_8)
    }
}

@RestController
class OrderListController(private val service: OrderListService) {
    @GetMapping("/api/order-list")
    @Operation(
        summary = "Bestellijst (A23)",
        responses = [ApiResponse(responseCode = "200", content = [Content(mediaType = "application/json", schema = Schema(implementation = OrderList::class)), Content(mediaType = "text/csv")])],
    )
    fun list(@RequestParam(required = false) format: String?): ResponseEntity<Any> {
        if (format != null && format != "csv" && format != "json") throw ApiException(HttpStatus.BAD_REQUEST, "validatie", "Onbekend formaat", "format")
        val list = service.list()
        if (format != "csv") return ResponseEntity.ok(list)
        return ResponseEntity.ok()
            .contentType(MediaType.parseMediaType("text/csv; charset=UTF-8"))
            .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"bestellijst-${list.generatedOn}.csv\"")
            .body(OrderCsv.render(list))
    }
}
