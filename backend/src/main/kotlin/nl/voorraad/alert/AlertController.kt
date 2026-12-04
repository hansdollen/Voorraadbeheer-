// implements: [A15, A16, E12, W5, AC101-AC104, T32] — meldingen: lijst, bevestigen (besteld), snoozen
package nl.voorraad.alert

import com.fasterxml.jackson.annotation.JsonInclude
import nl.voorraad.audit.AuditAction
import nl.voorraad.audit.AuditService
import nl.voorraad.auth.currentSessionUser
import nl.voorraad.common.ApiException
import nl.voorraad.common.NotFoundException
import nl.voorraad.common.PracticeTime
import nl.voorraad.tenant.TenantContext
import nl.voorraad.tenant.TenantTx
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import tools.jackson.databind.json.JsonMapper
import java.math.BigDecimal
import java.sql.Date
import java.sql.Timestamp
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

@JsonInclude(JsonInclude.Include.NON_NULL)
data class AlertView(
    val id: UUID, val kind: String, val status: String, val overdue: Boolean, val createdAt: String,
    val snoozedUntil: String? = null, val acknowledgedAt: String? = null, val resolvedAt: String? = null,
    val productId: UUID? = null, val productName: String? = null, val unit: String? = null, val expectedQty: BigDecimal? = null,
    val stockStatus: String? = null, val predictedStockoutOn: String? = null,
    val invoiceId: UUID? = null, val invoiceNumber: String? = null,
)

data class SnoozeRequest(val until: String? = null)

private val STATUSES = setOf("open", "acknowledged", "snoozed", "resolved")
private const val MAX_SNOOZE_DAYS = 30L
private const val LIST_LIMIT = 500

@Service
class AlertService(private val jdbc: JdbcTemplate, private val audit: AuditService, private val clock: Clock) {
    private val json = JsonMapper.builder().build()

    private fun zone(practiceId: UUID) = ZoneId.of(jdbc.queryForObject("SELECT timezone FROM practice WHERE id = ?", String::class.java, practiceId)!!)

    private val select = """
        SELECT a.id, a.kind, a.status, a.overdue, a.created_at, a.snoozed_until, a.acknowledged_at, a.resolved_at,
               a.product_id, p.name, p.stock_unit, e.expected_qty, e.stock_status, e.predicted_stockout_on, a.invoice_id, i.invoice_number
        FROM alert a
        LEFT JOIN product p ON p.id = a.product_id AND p.practice_id = a.practice_id
        LEFT JOIN consumption_estimate e ON e.product_id = a.product_id AND e.practice_id = a.practice_id
        LEFT JOIN invoice i ON i.id = a.invoice_id AND i.practice_id = a.practice_id
        WHERE a.practice_id = ?"""

    private fun view(rs: java.sql.ResultSet) = AlertView(
        id = rs.getObject(1, UUID::class.java), kind = rs.getString(2), status = rs.getString(3), overdue = rs.getBoolean(4), createdAt = rs.getTimestamp(5).toInstant().toString(),
        snoozedUntil = rs.getDate(6)?.toString(), acknowledgedAt = rs.getTimestamp(7)?.toInstant()?.toString(), resolvedAt = rs.getTimestamp(8)?.toInstant()?.toString(),
        productId = rs.getObject(9, UUID::class.java), productName = rs.getString(10), unit = rs.getString(11), expectedQty = rs.getBigDecimal(12),
        stockStatus = rs.getString(13), predictedStockoutOn = rs.getDate(14)?.toString(), invoiceId = rs.getObject(15, UUID::class.java), invoiceNumber = rs.getString(16),
    )

    @TenantTx(readOnly = true)
    fun list(status: String?): List<AlertView> {
        val st = status ?: "open"
        if (st != "all" && st !in STATUSES) throw ApiException(HttpStatus.BAD_REQUEST, "validatie", "Onbekende status", "status")
        val practiceId = TenantContext.current()
        val filter = if (st == "all") "" else " AND a.status = ?"
        val args = if (st == "all") arrayOf<Any>(practiceId) else arrayOf<Any>(practiceId, st)
        return jdbc.query(
            "$select$filter ORDER BY CASE a.kind WHEN 'out_of_stock' THEN 0 WHEN 'reorder_now' THEN 1 WHEN 'extraction_failed' THEN 2 ELSE 3 END, lower(coalesce(p.name, i.invoice_number, '')), a.created_at, a.id LIMIT $LIST_LIMIT",
            { rs, _ -> view(rs) }, *args,
        )
    }

    private fun get(practiceId: UUID, id: UUID): AlertView =
        jdbc.query("$select AND a.id = ?", { rs, _ -> view(rs) }, practiceId, id).firstOrNull() ?: throw NotFoundException()

    /** Zet de rij vast tegen gelijktijdige wijziging en geeft de huidige status (404 voor onbekend of vreemd). */
    private fun lockStatus(practiceId: UUID, id: UUID): String =
        jdbc.query("SELECT status FROM alert WHERE id = ? AND practice_id = ? FOR UPDATE", { rs, _ -> rs.getString(1) }, id, practiceId).firstOrNull() ?: throw NotFoundException()

    @TenantTx
    fun ack(userId: UUID, id: UUID): AlertView {
        val practiceId = TenantContext.current()
        val status = lockStatus(practiceId, id)
        when (status) {
            "open" -> Unit
            "acknowledged" -> throw ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "bedrijfsregel", "Deze melding is al bevestigd")
            else -> throw ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "bedrijfsregel", "Deze melding kan niet meer bevestigd worden (status $status)")
        }
        jdbc.update("UPDATE alert SET status = 'acknowledged', acknowledged_at = ? WHERE id = ? AND practice_id = ?", Timestamp.from(clock.instant()), id, practiceId)
        audit.record(userId, AuditAction.ALERT_ACK, "alert", id, before = json.writeValueAsString(mapOf("status" to status)), after = json.writeValueAsString(mapOf("status" to "acknowledged")))
        return get(practiceId, id)
    }

    @TenantTx
    fun snooze(userId: UUID, id: UUID, req: SnoozeRequest): AlertView {
        val practiceId = TenantContext.current()
        val until = try { LocalDate.parse(req.until ?: throw ApiException(HttpStatus.BAD_REQUEST, "validatie", "Kies een datum", "until")) } catch (e: java.time.format.DateTimeParseException) {
            throw ApiException(HttpStatus.BAD_REQUEST, "validatie", "Ongeldige datum", "until")
        }
        val today = PracticeTime.today(clock, zone(practiceId))
        if (!until.isAfter(today)) throw ApiException(HttpStatus.BAD_REQUEST, "validatie", "Kies een datum na vandaag", "until")
        if (until.isAfter(today.plusDays(MAX_SNOOZE_DAYS))) throw ApiException(HttpStatus.BAD_REQUEST, "validatie", "Snooze maximaal 30 dagen", "until")
        val status = lockStatus(practiceId, id)
        if (status != "open" && status != "acknowledged") throw ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "bedrijfsregel", "Deze melding kan niet gesnoozed worden (status $status)")
        jdbc.update("UPDATE alert SET status = 'snoozed', snoozed_until = ?, acknowledged_at = NULL WHERE id = ? AND practice_id = ?", Date.valueOf(until), id, practiceId)
        audit.record(
            userId, AuditAction.ALERT_SNOOZE, "alert", id,
            before = json.writeValueAsString(mapOf("status" to status)), after = json.writeValueAsString(mapOf("status" to "snoozed", "until" to until.toString())),
        )
        return get(practiceId, id)
    }
}

@RestController
class AlertController(private val service: AlertService) {
    @GetMapping("/api/alerts")
    fun list(@RequestParam(required = false) status: String?): List<AlertView> = service.list(status)

    @PostMapping("/api/alerts/{id}/ack")
    fun ack(@PathVariable id: UUID): AlertView = service.ack(currentSessionUser().userId, id)

    @PostMapping("/api/alerts/{id}/snooze")
    fun snooze(@PathVariable id: UUID, @RequestBody req: SnoozeRequest): AlertView = service.snooze(currentSessionUser().userId, id, req)
}
