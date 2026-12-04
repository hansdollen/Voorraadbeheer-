// implements: [A5, DR4, DR5, DR6, DR8, E7, E9, W1, W2, W10, X3, X5, X6, AC37, AC38, AC39, AC40, AC44, AC45, T16] — boeken in één transactie
package nl.voorraad.invoice

import nl.voorraad.audit.AuditAction
import nl.voorraad.audit.AuditService
import nl.voorraad.common.ApiException
import nl.voorraad.common.ConflictException
import nl.voorraad.common.NotFoundException
import nl.voorraad.common.PracticeTime
import nl.voorraad.common.UuidV7
import nl.voorraad.extraction.normName
import nl.voorraad.product.LineMatcher
import nl.voorraad.product.PackConversion
import nl.voorraad.stock.EstimateService
import nl.voorraad.tenant.TenantContext
import nl.voorraad.tenant.TenantTx
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import tools.jackson.databind.json.JsonMapper
import java.math.BigDecimal
import java.sql.Date
import java.sql.Timestamp
import java.time.Clock
import java.time.ZoneId
import java.util.UUID
import kotlin.math.abs

data class BookRequest(val confirmMismatch: Boolean? = null)

private class BookLine(
    val id: UUID, val lineNo: Int, val description: String, val sku: String?, val quantity: BigDecimal, val unitRaw: String?, val priceCents: Long?,
    val totalCents: Long?, val type: String, val productId: UUID?, val status: String?, val confidence: BigDecimal?, val unitsPerPack: BigDecimal?,
)

private val BOOK_STATUS_LABEL = mapOf(
    "uploaded" to "wordt gelezen", "extracting" to "wordt gelezen", "extraction_failed" to "uitlezen mislukt",
    "booked" to "geboekt", "rejected" to "afgewezen", "reversed" to "teruggedraaid",
)

private fun unprocessable(message: String) = ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "bedrijfsregel", message)

@Service
class BookingService(
    private val jdbc: JdbcTemplate,
    private val audit: AuditService,
    private val query: InvoiceQueryService,
    private val clock: Clock,
    private val estimate: EstimateService,
) {
    private val json = JsonMapper.builder().build()

    /** Alles of niets: een fout halverwege laat de factuur in needs_review zonder bewegingen (AC45). */
    @TenantTx
    fun book(invoiceId: UUID, userId: UUID, req: BookRequest): InvoiceDetail {
        val practiceId = TenantContext.current()
        data class Head(val status: String, val supplierId: UUID?, val supplierName: String?, val number: String?, val credit: Boolean, val totalExcl: Long?)
        val head = jdbc.query(
            """SELECT i.status, i.supplier_id, s.name, i.invoice_number, i.is_credit_note, i.total_excl_cents
               FROM invoice i LEFT JOIN supplier s ON s.id = i.supplier_id WHERE i.id = ? FOR UPDATE OF i""",
            { rs, _ ->
                Head(
                    rs.getString(1), rs.getObject(2, UUID::class.java), rs.getString(3), rs.getString(4), rs.getBoolean(5),
                    rs.getLong(6).takeUnless { rs.wasNull() },
                )
            },
            invoiceId,
        ).firstOrNull() ?: throw NotFoundException()
        if (head.status != "needs_review") throw unprocessable("Factuur kan niet geboekt worden (status ${BOOK_STATUS_LABEL[head.status] ?: head.status})")

        // DR5/X3: zelfde leverancier + nummer maar één keer geboekt
        if (head.supplierId != null && head.number != null) {
            jdbc.query(
                "SELECT id FROM invoice WHERE supplier_id = ? AND invoice_number = ? AND status = 'booked' AND id <> ? LIMIT 1",
                { rs, _ -> rs.getObject(1, UUID::class.java) }, head.supplierId, head.number, invoiceId,
            ).firstOrNull()?.let { throw ConflictException("Factuur ${head.number} van ${head.supplierName} is al geboekt", "/api/invoices/$it") }
        }

        val lines = jdbc.query("SELECT * FROM invoice_line WHERE invoice_id = ? ORDER BY line_no", { rs, _ ->
            BookLine(
                rs.getObject("id", UUID::class.java), rs.getInt("line_no"), rs.getString("raw_description"), rs.getString("supplier_sku")?.trim()?.ifEmpty { null },
                rs.getBigDecimal("quantity"), rs.getString("unit_raw"), rs.getLong("unit_price_cents").takeUnless { rs.wasNull() },
                rs.getLong("line_total_cents").takeUnless { rs.wasNull() }, rs.getString("line_type"), rs.getObject("product_id", UUID::class.java),
                rs.getString("match_status"), rs.getBigDecimal("ai_confidence"), rs.getBigDecimal("units_per_pack"),
            )
        }, invoiceId)

        // X6 + DR8: elke productregel moet een product en een aantal per verpakking hebben
        val receipts = lines.filter { it.type == "product" && it.status != "ignored" }.map { l ->
            val resolved = l.productId != null && (l.status in setOf("auto_sku", "confirmed", "new_product") || (l.status == "ai_suggested" && LineMatcher.preselected(l.status, l.confidence)))
            if (!resolved) throw unprocessable("Regel ${l.lineNo} heeft nog geen product")
            val productStatus = jdbc.query("SELECT status FROM product WHERE id = ? AND practice_id = ?", { rs, _ -> rs.getString(1) }, l.productId, practiceId).firstOrNull()
                ?: throw unprocessable("Regel ${l.lineNo} heeft nog geen product")
            if (productStatus == "merged") throw unprocessable("Regel ${l.lineNo}: product is samengevoegd, kies het product opnieuw")
            if (l.quantity.signum() == 0) throw unprocessable("Regel ${l.lineNo}: vul het aantal in")
            val upp = l.unitsPerPack ?: head.supplierId?.let { article(practiceId, it, l)?.second }
            if (PackConversion.problem(upp) != null) throw unprocessable("Regel ${l.lineNo}: vul aantal per verpakking in")
            l to upp!!
        }

        // DR4: afwijkend totaal alleen met expliciete bevestiging
        val sum = SumCheck.check(lines.map { it.totalCents }, head.totalExcl)
        if (sum == "mismatch" && req.confirmMismatch != true) {
            val diff = abs(lines.sumOf { it.totalCents ?: 0 } - head.totalExcl!!)
            throw unprocessable("Totaal wijkt $diff cent af — bevestig om toch te boeken")
        }

        val now = clock.instant()
        val zone = ZoneId.of(jdbc.queryForObject("SELECT timezone FROM practice WHERE id = ?", String::class.java, practiceId)!!)
        val today = Date.valueOf(PracticeTime.today(clock, zone))
        for ((l, upp) in receipts) {
            jdbc.update(
                """INSERT INTO stock_movement (id, practice_id, product_id, type, qty_delta, order_qty, units_per_pack_used, occurred_on, invoice_line_id, user_id, created_at)
                   VALUES (?, ?, ?, 'receipt', ?, ?, ?, ?, ?, ?, ?)""",
                UuidV7.next(now.toEpochMilli()), practiceId, l.productId, PackConversion.receiptQty(l.quantity, upp, head.credit),
                if (head.credit) l.quantity.abs().negate() else l.quantity, upp, today, l.id, userId, Timestamp.from(now),
            )
            jdbc.update("UPDATE invoice_line SET units_per_pack = ? WHERE id = ?", upp, l.id)
            // E6: laatste prijs per voorraadeenheid; gearchiveerd product wordt weer actief bij een nieuwe factuurregel
            val price = l.priceCents?.takeIf { !head.credit && it > 0 }?.let { PackConversion.pricePerStockUnit(it, upp) }
            jdbc.update(
                "UPDATE product SET last_unit_price_cents = coalesce(?, last_unit_price_cents), status = CASE WHEN status = 'archived' THEN 'active' ELSE status END, updated_at = ?, version = version + 1 WHERE id = ?",
                price, Timestamp.from(now), l.productId,
            )
            if (head.supplierId != null) learn(practiceId, head.supplierId, l, upp, now)
        }

        estimate.recompute(receipts.mapNotNull { it.first.productId }) // E11 synchroon (N5), binnen dezelfde transactie
        jdbc.update(
            "UPDATE alert SET status = 'resolved', resolved_at = ? WHERE invoice_id = ? AND status IN ('open', 'acknowledged', 'snoozed')",
            Timestamp.from(now), invoiceId,
        )
        jdbc.update(
            "UPDATE invoice SET status = 'booked', booked_by = ?, booked_at = ?, sum_check = ?, updated_at = ?, version = version + 1 WHERE id = ?",
            userId, Timestamp.from(now), sum, Timestamp.from(now), invoiceId,
        )
        audit.record(
            userId, if (sum == "mismatch") AuditAction.INVOICE_BOOK_WITH_MISMATCH else AuditAction.INVOICE_BOOK, "invoice", invoiceId,
            after = json.writeValueAsString(mapOf("status" to "booked", "sum_check" to sum, "receipts" to receipts.size)),
        )
        return query.detail(invoiceId)
    }

    /** E7-sleutel: (leverancier, sku), of zonder sku (leverancier, genormaliseerde omschrijving). */
    private fun article(practiceId: UUID, supplierId: UUID, l: BookLine): Pair<UUID, BigDecimal>? =
        if (l.sku != null) {
            jdbc.query(
                "SELECT product_id, units_per_pack FROM supplier_article WHERE practice_id = ? AND supplier_id = ? AND supplier_sku = ?",
                { rs, _ -> rs.getObject(1, UUID::class.java) to rs.getBigDecimal(2) }, practiceId, supplierId, l.sku,
            ).firstOrNull()
        } else {
            jdbc.query(
                "SELECT product_id, units_per_pack FROM supplier_article WHERE practice_id = ? AND supplier_id = ? AND supplier_sku IS NULL AND normalized_description = ?",
                { rs, _ -> rs.getObject(1, UUID::class.java) to rs.getBigDecimal(2) }, practiceId, supplierId, normName(l.description),
            ).firstOrNull()
        }

    /** DR6 stap 3 / W2: bevestigde koppeling leren; volgende factuur met dezelfde sku koppelt automatisch. */
    private fun learn(practiceId: UUID, supplierId: UUID, l: BookLine, upp: BigDecimal, now: java.time.Instant) {
        val conflict = if (l.sku != null) "(practice_id, supplier_id, supplier_sku) WHERE supplier_sku IS NOT NULL"
        else "(practice_id, supplier_id, normalized_description) WHERE supplier_sku IS NULL"
        jdbc.update(
            """INSERT INTO supplier_article (id, practice_id, supplier_id, supplier_sku, normalized_description, order_unit, units_per_pack, product_id, confirmed_count, last_seen_at)
               VALUES (?, ?, ?, ?, ?, ?, ?, ?, 1, ?)
               ON CONFLICT $conflict DO UPDATE SET product_id = EXCLUDED.product_id, units_per_pack = EXCLUDED.units_per_pack,
                   confirmed_count = supplier_article.confirmed_count + 1, last_seen_at = EXCLUDED.last_seen_at, version = supplier_article.version + 1""",
            UuidV7.next(now.toEpochMilli()), practiceId, supplierId, l.sku, normName(l.description).take(500), (l.unitRaw ?: "stuk").take(50), upp, l.productId,
            Timestamp.from(now),
        )
    }
}
