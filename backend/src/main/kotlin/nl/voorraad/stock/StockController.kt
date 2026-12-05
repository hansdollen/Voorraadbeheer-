// implements: [A12, A13, A14, A27, E9, E10, W3, W8, W12, AS26, AS30, AS37, AC84-AC89, AC137-AC141, T29, T40] — tellen (alles-of-niets), handmatig bijstellen en historie per product
package nl.voorraad.stock

import com.fasterxml.jackson.annotation.JsonInclude
import nl.voorraad.audit.AuditAction
import nl.voorraad.audit.AuditService
import nl.voorraad.auth.currentSessionUser
import nl.voorraad.common.ApiException
import nl.voorraad.common.NotFoundException
import nl.voorraad.common.PracticeTime
import nl.voorraad.common.UuidV7
import nl.voorraad.tenant.TenantContext
import nl.voorraad.tenant.TenantTx
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import tools.jackson.databind.json.JsonMapper
import java.math.BigDecimal
import java.math.RoundingMode
import java.sql.Date
import java.sql.Timestamp
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

data class CountLine(val productId: UUID? = null, val countedQty: BigDecimal? = null, val countedOn: LocalDate? = null)
data class CountResult(
    val productId: UUID, val countId: UUID, val countedOn: LocalDate, val countedQty: BigDecimal, val expectedBefore: BigDecimal, val correction: BigDecimal,
    val expectedAfter: BigDecimal, val status: String,
)

data class AdjustRequest(val productId: UUID? = null, val qtyDelta: BigDecimal? = null, val reason: String? = null)
data class AdjustResult(val movementId: UUID, val productId: UUID, val qtyDelta: BigDecimal, val expectedQty: BigDecimal, val status: String)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class MovementView(
    val id: UUID, val type: String, val qtyDelta: BigDecimal, val orderQty: BigDecimal?, val unitsPerPackUsed: BigDecimal?, val occurredOn: LocalDate, val invoiceId: UUID?,
    val reason: String?, val userName: String?, val createdAt: String,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class CountView(
    val id: UUID, val kind: String, val countedQty: BigDecimal, val countedOn: LocalDate, val expectedQtyAtCount: BigDecimal, val userName: String?,
    val source: String, val voidedAt: String?, val voidedByName: String?, val voidReason: String?,
)

data class VoidRequest(val reason: String? = null, val newCountedQty: BigDecimal? = null)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class VoidResult(val voidedCountId: UUID, val productId: UUID, val newCountId: UUID?, val expectedQty: BigDecimal, val status: String)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class ReceiptView(val occurredOn: LocalDate, val orderQty: BigDecimal?, val qty: BigDecimal, val unitPriceCents: Long?, val supplierName: String?, val invoiceId: UUID?)

data class UsageView(val perDay: BigDecimal?, val method: String, val dataPoints: Int, val windowDays: Int, val countInconsistent: Boolean)
data class SeriesPoint(val date: LocalDate, val expectedQty: BigDecimal)
data class ProductHistory(val movements: List<MovementView>, val counts: List<CountView>, val receipts: List<ReceiptView>, val usage: UsageView, val series: List<SeriesPoint>, val truncated: Boolean)

internal data class Staged(val productId: UUID, val countId: UUID, val on: LocalDate, val counted: BigDecimal, val expected: BigDecimal, val correction: BigDecimal)

private const val MAX_LINES = 500
private const val HISTORY_LIMIT = 200
private val MAX_QTY = BigDecimal("999999999.999")

private fun unprocessable(m: String) = ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "bedrijfsregel", m)
private fun invalid(m: String, field: String? = null) = ApiException(HttpStatus.BAD_REQUEST, "validatie", m, field)

@Service
class StockService(private val jdbc: JdbcTemplate, private val audit: AuditService, private val estimate: EstimateService, private val clock: Clock) {
    private val json = JsonMapper.builder().build()

    private fun zone(practiceId: UUID) = ZoneId.of(jdbc.queryForObject("SELECT timezone FROM practice WHERE id = ?", String::class.java, practiceId)!!)

    private fun productStatus(practiceId: UUID, id: UUID): String? =
        jdbc.query("SELECT status FROM product WHERE id = ? AND practice_id = ?", { rs, _ -> rs.getString(1) }, id, practiceId).firstOrNull()

    private fun estimateRow(productId: UUID): Pair<BigDecimal, String>? =
        jdbc.query("SELECT expected_qty, stock_status FROM consumption_estimate WHERE product_id = ?", { rs, _ -> rs.getBigDecimal(1) to rs.getString(2) }, productId).firstOrNull()

    /** A12: alles of niets; één ongeldige regel geeft 422 met het regelnummer en slaat niets op. */
    @TenantTx
    fun count(userId: UUID, lines: List<CountLine>): List<CountResult> {
        if (lines.isEmpty()) throw invalid("Geen regels om op te slaan")
        if (lines.size > MAX_LINES) throw invalid("Maximaal $MAX_LINES regels per keer")
        val practiceId = TenantContext.current()
        val today = PracticeTime.today(clock, zone(practiceId))
        val seen = mutableSetOf<UUID>()
        lines.forEachIndexed { i, l ->
            val n = i + 1
            val q = l.countedQty ?: throw unprocessable("Regel $n: vul het aantal in")
            if (q.signum() < 0) throw unprocessable("Regel $n: aantal moet 0 of meer zijn")
            if (q.stripTrailingZeros().scale() > 3) throw unprocessable("Regel $n: maximaal 3 decimalen")
            if (q > MAX_QTY) throw unprocessable("Regel $n: aantal is te groot")
            if ((l.countedOn ?: today).isAfter(today)) throw unprocessable("Regel $n: datum niet in de toekomst")
            val status = l.productId?.let { productStatus(practiceId, it) } ?: throw unprocessable("Regel $n: product onbekend")
            if (status == "merged") throw unprocessable("Regel $n: product is samengevoegd")
            if (!seen.add(l.productId)) throw unprocessable("Regel $n: product staat dubbel")
        }
        val staged = lines.map { l ->
            val s = insertCount(practiceId, userId, l.productId!!, l.countedQty!!, l.countedOn ?: today, "manual")
            audit.record(
                userId, AuditAction.STOCK_COUNT, "stock_count", s.countId,
                before = json.writeValueAsString(mapOf("expectedQty" to s.expected.toPlainString())),
                after = json.writeValueAsString(mapOf("productId" to s.productId.toString(), "countedQty" to s.counted.toPlainString(), "countedOn" to s.on.toString(), "correction" to s.correction.toPlainString())),
            )
            s
        }
        estimate.recompute(lines.map { it.productId!! })
        return staged.map {
            val after = estimateRow(it.productId)
            CountResult(it.productId, it.countId, it.on, it.counted, it.expected, it.correction, after?.first ?: it.counted, after?.second ?: "unknown")
        }
    }

    /** Fysieke telling + count_correction (verschil met DR1 op de telldag); gedeeld door A12, A27 (corrigeren) en A28 (import). */
    internal fun insertCount(practiceId: UUID, userId: UUID, productId: UUID, qty: BigDecimal, on: LocalDate, source: String): Staged {
        // A27/E9: zelfde slot als intrekken, zodat een telling nooit tegelijk met het intrekken van de vorige wordt vastgelegd
        jdbc.query("SELECT 1 FROM product WHERE id = ? AND practice_id = ? FOR UPDATE", { _, _ -> 1 }, productId, practiceId)
        val now = clock.instant()
        val counted = qty.setScale(3, RoundingMode.HALF_UP)
        val expected = estimate.expectedOn(productId, on)
        val correction = counted - expected
        val countId = UuidV7.next(now.toEpochMilli())
        jdbc.update(
            "INSERT INTO stock_count (id, practice_id, product_id, kind, counted_qty, counted_on, user_id, expected_qty_at_count, created_at, source) VALUES (?, ?, ?, 'physical', ?, ?, ?, ?, ?, ?)",
            countId, practiceId, productId, counted, Date.valueOf(on), userId, expected, Timestamp.from(now), source,
        )
        if (correction.signum() != 0) {
            jdbc.update(
                "INSERT INTO stock_movement (id, practice_id, product_id, type, qty_delta, occurred_on, stock_count_id, user_id, created_at) VALUES (?, ?, ?, 'count_correction', ?, ?, ?, ?, ?)",
                UuidV7.next(now.toEpochMilli()), practiceId, productId, correction, Date.valueOf(on), countId, userId, Timestamp.from(now),
            )
        }
        return Staged(productId, countId, on, counted, expected, correction)
    }

    /**
     * A27 (PA4): de laatste niet-ingetrokken telling van een product intrekken, met reden; met [VoidRequest.newCountedQty] meteen een
     * nieuwe telling op dezelfde datum (corrigeren). Het grootboek krijgt count_void = -(count_correction van die telling).
     */
    @TenantTx
    fun void(userId: UUID, countId: UUID, req: VoidRequest): VoidResult {
        val reason = req.reason?.trim()
        if (reason == null || reason.length !in 3..200) throw invalid("Geef een reden van 3 tot 200 tekens", "reason")
        val newQty = req.newCountedQty
        if (newQty != null) {
            if (newQty.signum() < 0) throw invalid("Aantal moet 0 of meer zijn", "newCountedQty")
            if (newQty.stripTrailingZeros().scale() > 3 || newQty > MAX_QTY) throw invalid("Aantal is ongeldig (maximaal 3 decimalen)", "newCountedQty")
        }
        val practiceId = TenantContext.current()
        data class C(val productId: UUID, val kind: String, val qty: BigDecimal, val on: LocalDate, val voided: Boolean)
        val c = jdbc.query(
            "SELECT product_id, kind, counted_qty, counted_on, voided_at IS NOT NULL FROM stock_count WHERE id = ? AND practice_id = ? FOR UPDATE",
            { rs, _ -> C(rs.getObject(1, UUID::class.java), rs.getString(2), rs.getBigDecimal(3), rs.getDate(4).toLocalDate(), rs.getBoolean(5)) }, countId, practiceId,
        ).firstOrNull() ?: throw NotFoundException()
        // gelijktijdige intrekkingen of tellingen op hetzelfde product na elkaar
        jdbc.queryForObject("SELECT 1 FROM product WHERE id = ? AND practice_id = ? FOR UPDATE", Int::class.java, c.productId, practiceId)
        if (c.voided) throw unprocessable("Deze telling is al ingetrokken")
        if (c.kind == "merge") throw unprocessable("Een startpunt van samenvoegen kun je niet intrekken")
        if (productStatus(practiceId, c.productId) == "merged") throw unprocessable("Product is samengevoegd")
        val latest = jdbc.queryForObject(
            "SELECT id FROM stock_count WHERE product_id = ? AND practice_id = ? AND voided_at IS NULL ORDER BY counted_on DESC, created_at DESC, id DESC LIMIT 1",
            UUID::class.java, c.productId, practiceId,
        )
        if (latest != countId) throw unprocessable("Alleen de laatste telling kan worden ingetrokken of gecorrigeerd")
        val now = clock.instant()
        jdbc.update("UPDATE stock_count SET voided_at = ?, voided_by = ?, void_reason = ? WHERE id = ? AND practice_id = ?", Timestamp.from(now), userId, reason, countId, practiceId)
        val booked = jdbc.queryForObject(
            "SELECT coalesce(sum(qty_delta), 0) FROM stock_movement WHERE stock_count_id = ? AND practice_id = ? AND type = 'count_correction'", BigDecimal::class.java, countId, practiceId,
        )!!
        if (booked.signum() != 0) {
            jdbc.update(
                "INSERT INTO stock_movement (id, practice_id, product_id, type, qty_delta, occurred_on, stock_count_id, user_id, reason, created_at) VALUES (?, ?, ?, 'count_void', ?, ?, ?, ?, ?, ?)",
                UuidV7.next(now.toEpochMilli()), practiceId, c.productId, booked.negate(), Date.valueOf(c.on), countId, userId, reason, Timestamp.from(now),
            )
        }
        val fresh = newQty?.let { insertCount(practiceId, userId, c.productId, it, c.on, "manual") }
        audit.record(
            userId, AuditAction.STOCK_COUNT_VOID, "stock_count", countId,
            before = json.writeValueAsString(mapOf("productId" to c.productId.toString(), "countedQty" to c.qty.toPlainString(), "countedOn" to c.on.toString())),
            after = json.writeValueAsString(
                listOfNotNull(
                    "reason" to reason, "voidCorrection" to booked.negate().toPlainString(),
                    fresh?.let { "newCountId" to it.countId.toString() }, fresh?.let { "newCountedQty" to it.counted.toPlainString() },
                ).toMap(),
            ),
        )
        estimate.recompute(listOf(c.productId))
        val after = estimateRow(c.productId)
        return VoidResult(countId, c.productId, fresh?.countId, after?.first ?: BigDecimal.ZERO.setScale(3), after?.second ?: "unknown")
    }

    /** A13: handmatige bijstelling (breuk, verlopen, uitgeleend) met verplichte reden. */
    @TenantTx
    fun adjust(userId: UUID, req: AdjustRequest): AdjustResult {
        val productId = req.productId ?: throw invalid("Product is verplicht", "productId")
        val qty = req.qtyDelta ?: throw invalid("Vul het aantal in", "qtyDelta")
        if (qty.signum() == 0) throw invalid("Aantal mag niet 0 zijn", "qtyDelta")
        if (qty.stripTrailingZeros().scale() > 3 || qty.abs() > MAX_QTY) throw invalid("Aantal is ongeldig (maximaal 3 decimalen)", "qtyDelta")
        val reason = req.reason?.trim()
        if (reason == null || reason.length !in 3..200) throw invalid("Reden is verplicht (3 tot 200 tekens)", "reason")
        val practiceId = TenantContext.current()
        val status = productStatus(practiceId, productId) ?: throw NotFoundException()
        if (status == "merged") throw unprocessable("Product is samengevoegd")
        val now = clock.instant()
        val today = PracticeTime.today(clock, zone(practiceId))
        val id = UuidV7.next(now.toEpochMilli())
        jdbc.update(
            "INSERT INTO stock_movement (id, practice_id, product_id, type, qty_delta, occurred_on, user_id, reason, created_at) VALUES (?, ?, ?, 'manual_adjustment', ?, ?, ?, ?, ?)",
            id, practiceId, productId, qty.setScale(3, RoundingMode.HALF_UP), Date.valueOf(today), userId, reason, Timestamp.from(now),
        )
        audit.record(userId, AuditAction.STOCK_ADJUST, "stock_movement", id, after = json.writeValueAsString(mapOf("productId" to productId.toString(), "qtyDelta" to qty.toPlainString(), "reason" to reason)))
        estimate.recompute(listOf(productId))
        val after = estimateRow(productId)
        return AdjustResult(id, productId, qty, after?.first ?: BigDecimal.ZERO.setScale(3), after?.second ?: "unknown")
    }

    /** A14: laatste 200 bewegingen, alle tellingen en ontvangsten met prijs; 404 voor een vreemd of onbekend product. */
    @TenantTx(readOnly = true)
    fun history(productId: UUID): ProductHistory {
        val practiceId = TenantContext.current()
        productStatus(practiceId, productId) ?: throw NotFoundException()
        val movements = jdbc.query(
            """SELECT m.id, m.type, m.qty_delta, m.order_qty, m.units_per_pack_used, m.occurred_on, l.invoice_id, m.reason, u.name, m.created_at
               FROM stock_movement m LEFT JOIN invoice_line l ON l.id = m.invoice_line_id LEFT JOIN app_user u ON u.id = m.user_id
               WHERE m.product_id = ? AND m.practice_id = ? ORDER BY m.occurred_on DESC, m.created_at DESC, m.id DESC LIMIT ${HISTORY_LIMIT + 1}""",
            { rs, _ ->
                MovementView(
                    rs.getObject(1, UUID::class.java), rs.getString(2), rs.getBigDecimal(3), rs.getBigDecimal(4), rs.getBigDecimal(5), rs.getDate(6).toLocalDate(),
                    rs.getObject(7, UUID::class.java), rs.getString(8), rs.getString(9), rs.getTimestamp(10).toInstant().toString(),
                )
            },
            productId, practiceId,
        )
        val counts = jdbc.query(
            """SELECT c.id, c.kind, c.counted_qty, c.counted_on, c.expected_qty_at_count, u.name, c.source, c.voided_at, v.name, c.void_reason
               FROM stock_count c LEFT JOIN app_user u ON u.id = c.user_id LEFT JOIN app_user v ON v.id = c.voided_by
               WHERE c.product_id = ? AND c.practice_id = ? ORDER BY c.counted_on DESC, c.created_at DESC, c.id DESC""",
            { rs, _ ->
                CountView(
                    rs.getObject(1, UUID::class.java), rs.getString(2), rs.getBigDecimal(3), rs.getDate(4).toLocalDate(), rs.getBigDecimal(5), rs.getString(6),
                    rs.getString(7), rs.getTimestamp(8)?.toInstant()?.toString(), rs.getString(9), rs.getString(10),
                )
            },
            productId, practiceId,
        )
        val receipts = jdbc.query(
            """SELECT m.occurred_on, m.order_qty, m.qty_delta, l.unit_price_cents, s.name, l.invoice_id
               FROM stock_movement m JOIN invoice_line l ON l.id = m.invoice_line_id JOIN invoice i ON i.id = l.invoice_id LEFT JOIN supplier s ON s.id = i.supplier_id
               WHERE m.product_id = ? AND m.practice_id = ? AND m.type = 'receipt' ORDER BY m.occurred_on DESC, m.created_at DESC LIMIT $HISTORY_LIMIT""",
            { rs, _ -> ReceiptView(rs.getDate(1).toLocalDate(), rs.getBigDecimal(2), rs.getBigDecimal(3), rs.getLong(4).takeUnless { rs.wasNull() }, rs.getString(5), rs.getObject(6, UUID::class.java)) },
            productId, practiceId,
        )
        val (usage, series) = estimate.series(productId)
        return ProductHistory(
            movements.take(HISTORY_LIMIT), counts, receipts,
            UsageView(usage.perDay, usage.method.name.lowercase(), usage.dataPoints, usage.windowDays, usage.countInconsistent),
            series.map { SeriesPoint(it.first, it.second) }, movements.size > HISTORY_LIMIT,
        )
    }
}

@RestController
class StockController(private val service: StockService) {
    @PostMapping("/api/stock-counts")
    @ResponseStatus(HttpStatus.CREATED)
    fun count(@RequestBody lines: List<CountLine>): List<CountResult> = service.count(currentSessionUser().userId, lines)

    @PostMapping("/api/stock-counts/{id}/void")
    fun void(@PathVariable id: UUID, @RequestBody req: VoidRequest): VoidResult = service.void(currentSessionUser().userId, id, req)

    @PostMapping("/api/stock-adjustments")
    @ResponseStatus(HttpStatus.CREATED)
    fun adjust(@RequestBody req: AdjustRequest): AdjustResult = service.adjust(currentSessionUser().userId, req)

    @GetMapping("/api/products/{id}/history")
    fun history(@PathVariable id: UUID): ProductHistory = service.history(id)
}
