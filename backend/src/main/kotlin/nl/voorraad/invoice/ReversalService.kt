// implements: [A6, A7, W7, AC46, AC47, AC48, T17] — afwijzen (geen voorraadeffect) en terugdraaien (tegenboekingen, origineel blijft staan)
package nl.voorraad.invoice

import nl.voorraad.audit.AuditAction
import nl.voorraad.audit.AuditService
import nl.voorraad.common.ApiException
import nl.voorraad.common.NotFoundException
import nl.voorraad.common.PracticeTime
import nl.voorraad.common.UuidV7
import nl.voorraad.stock.EstimateService
import nl.voorraad.tenant.TenantContext
import nl.voorraad.tenant.TenantTx
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import tools.jackson.databind.json.JsonMapper
import java.sql.Date
import java.sql.Timestamp
import java.time.Clock
import java.time.ZoneId
import java.util.UUID

data class ReasonRequest(val reason: String? = null)

private val REJECTABLE = setOf("needs_review", "extraction_failed")
private val LABEL = mapOf(
    "uploaded" to "wordt gelezen", "extracting" to "wordt gelezen", "extraction_failed" to "uitlezen mislukt", "needs_review" to "te controleren",
    "booked" to "geboekt", "rejected" to "afgewezen", "reversed" to "teruggedraaid",
)

@Service
class ReversalService(
    private val jdbc: JdbcTemplate,
    private val audit: AuditService,
    private val query: InvoiceQueryService,
    private val clock: Clock,
    private val estimate: EstimateService,
) {
    private val json = JsonMapper.builder().build()

    @TenantTx
    fun reject(invoiceId: UUID, userId: UUID, req: ReasonRequest): InvoiceDetail {
        val reason = reason(req)
        val status = lockStatus(invoiceId)
        if (status !in REJECTABLE) {
            val hint = if (status == "booked") "; gebruik terugdraaien" else ""
            throw unprocessable("Factuur kan niet afgewezen worden (status ${LABEL[status] ?: status})$hint")
        }
        val now = Timestamp.from(clock.instant())
        jdbc.update(
            "UPDATE invoice SET status = 'rejected', status_reason = ?, next_attempt_at = NULL, updated_at = ?, version = version + 1 WHERE id = ?",
            reason, now, invoiceId,
        )
        resolveAlerts(invoiceId, now)
        audit.record(userId, AuditAction.INVOICE_REJECT, "invoice", invoiceId, before = json.writeValueAsString(mapOf("status" to status)), after = json.writeValueAsString(mapOf("status" to "rejected", "reason" to reason)))
        return query.detail(invoiceId)
    }

    /** Alleen P1 (route OWNER). Per ontvangst een tegenboeking met dezelfde upp-snapshot; daarna mag hetzelfde bestand opnieuw (DR5). */
    @TenantTx
    fun reverse(invoiceId: UUID, userId: UUID, req: ReasonRequest): InvoiceDetail {
        val reason = reason(req)
        if (lockStatus(invoiceId) != "booked") throw unprocessable("Alleen geboekte facturen kunnen terug")
        val practiceId = TenantContext.current()
        val now = clock.instant()
        val zone = ZoneId.of(jdbc.queryForObject("SELECT timezone FROM practice WHERE id = ?", String::class.java, practiceId)!!)
        val today = Date.valueOf(PracticeTime.today(clock, zone))
        val n = jdbc.update(
            """INSERT INTO stock_movement (id, practice_id, product_id, type, qty_delta, order_qty, units_per_pack_used, occurred_on, invoice_line_id, user_id, reason, created_at)
               SELECT gen_random_uuid(), m.practice_id, m.product_id, 'reversal', -m.qty_delta, -m.order_qty, m.units_per_pack_used, ?, m.invoice_line_id, ?, ?, ?
               FROM stock_movement m JOIN invoice_line l ON l.id = m.invoice_line_id
               WHERE l.invoice_id = ? AND m.type = 'receipt' AND m.practice_id = ?""",
            today, userId, reason, Timestamp.from(now), invoiceId, practiceId,
        )
        // E11 van de geraakte producten opnieuw, synchroon in dezelfde transactie (N5, AC79)
        estimate.recompute(
            jdbc.queryForList(
                "SELECT DISTINCT m.product_id FROM stock_movement m JOIN invoice_line l ON l.id = m.invoice_line_id WHERE l.invoice_id = ? AND m.practice_id = ?",
                UUID::class.java, invoiceId, practiceId,
            ).filterNotNull(),
        )
        jdbc.update(
            "UPDATE invoice SET status = 'reversed', status_reason = ?, updated_at = ?, version = version + 1 WHERE id = ?",
            reason, Timestamp.from(now), invoiceId,
        )
        audit.record(
            userId, AuditAction.INVOICE_REVERSE, "invoice", invoiceId,
            before = json.writeValueAsString(mapOf("status" to "booked")), after = json.writeValueAsString(mapOf("status" to "reversed", "reason" to reason, "reversals" to n)),
        )
        return query.detail(invoiceId)
    }

    private fun reason(req: ReasonRequest): String {
        val r = req.reason?.trim()
        if (r.isNullOrEmpty()) throw ApiException(HttpStatus.BAD_REQUEST, "validatie", "Reden is verplicht", "reason")
        if (r.length > 500) throw ApiException(HttpStatus.BAD_REQUEST, "validatie", "Reden is te lang (max 500 tekens)", "reason")
        return r
    }

    private fun lockStatus(id: UUID): String =
        jdbc.query("SELECT status FROM invoice WHERE id = ? FOR UPDATE", { rs, _ -> rs.getString(1) }, id).firstOrNull() ?: throw NotFoundException()

    private fun resolveAlerts(id: UUID, now: Timestamp) = jdbc.update(
        "UPDATE alert SET status = 'resolved', resolved_at = ? WHERE invoice_id = ? AND status IN ('open', 'acknowledged', 'snoozed')", now, id,
    )

    private fun unprocessable(m: String) = ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "bedrijfsregel", m)
}
