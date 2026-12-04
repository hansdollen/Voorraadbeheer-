// implements: [A2, A3, AC25, AC26, T12] — lijst (filters, 25 per pagina) en detail (regels, signed URL 5 min, duplicaat-hints)
package nl.voorraad.invoice

import nl.voorraad.common.ApiException
import nl.voorraad.common.NotFoundException
import nl.voorraad.product.LineMatcher
import nl.voorraad.storage.FileStore
import nl.voorraad.storage.SIGNED_URL_TTL
import nl.voorraad.tenant.TenantTx
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import java.math.BigDecimal
import java.sql.Date
import java.sql.ResultSet
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

const val INVOICE_PAGE_SIZE = 25
val INVOICE_STATUSES = setOf("uploaded", "extracting", "needs_review", "extraction_failed", "booked", "rejected", "reversed")

data class InvoiceSummary(
    val id: UUID, val status: String, val supplierId: UUID?, val supplierName: String?, val invoiceNumber: String?,
    val invoiceDate: LocalDate?, val totalInclCents: Long?, val sumCheck: String, val isCreditNote: Boolean, val createdAt: Instant,
)

data class InvoicePage(val items: List<InvoiceSummary>, val page: Int, val size: Int, val total: Long)

data class InvoiceLineView(
    val id: UUID, val lineNo: Int, val rawDescription: String, val supplierSku: String?, val quantity: BigDecimal, val unitRaw: String?,
    val unitPriceCents: Long?, val discountCents: Long, val lineTotalCents: Long?, val vatRate: BigDecimal?, val lineType: String,
    val productId: UUID?, val matchStatus: String?, val aiConfidence: BigDecimal?, val unitsPerPack: BigDecimal?, val editedByUser: Boolean,
    /** S3 (T22): naam en voorraadeenheid van het gekoppelde product, voor de combobox en de live omrekening. */
    val productName: String? = null, val productStockUnit: String? = null,
    /** DR6: staat de koppeling klaar (anders alleen als optie tonen). */
    val preselected: Boolean = LineMatcher.preselected(matchStatus, aiConfidence),
)

data class FileLink(val url: String, val expiresAt: Instant, val mime: String)
data class DuplicateHint(val id: UUID, val invoiceNumber: String?, val invoiceDate: LocalDate?, val status: String)

data class InvoiceDetail(
    val id: UUID, val status: String, val supplierId: UUID?, val supplierName: String?, val invoiceNumber: String?, val invoiceDate: LocalDate?,
    val isCreditNote: Boolean, val totalExclCents: Long?, val vatCents: Long?, val totalInclCents: Long?, val currency: String, val sumCheck: String,
    val statusReason: String?, val extractionError: String?, val version: Int, val createdAt: Instant, val bookedAt: Instant?,
    val lines: List<InvoiceLineView>, val file: FileLink, val duplicateHints: List<DuplicateHint>,
)

private fun ResultSet.uuid(c: String): UUID? = getObject(c, UUID::class.java)
private fun ResultSet.longOrNull(c: String): Long? = getLong(c).takeUnless { wasNull() }
private fun ResultSet.date(c: String): LocalDate? = getDate(c)?.toLocalDate()

@Service
class InvoiceQueryService(private val jdbc: JdbcTemplate, private val files: FileStore, private val clock: Clock) {
    @TenantTx(readOnly = true)
    fun list(page: Int, status: String?, supplierId: UUID?, from: LocalDate?, to: LocalDate?): InvoicePage {
        if (page !in 0..10_000) throw ApiException(HttpStatus.BAD_REQUEST, "validatie", "Ongeldige waarde", "page")
        if (status != null && status !in INVOICE_STATUSES) throw ApiException(HttpStatus.BAD_REQUEST, "validatie", "Onbekende status", "status")
        if (from != null && to != null && to.isBefore(from)) throw ApiException(HttpStatus.BAD_REQUEST, "validatie", "Einddatum ligt voor begindatum", "to")
        val where = "WHERE (?::text IS NULL OR i.status = ?) AND (?::uuid IS NULL OR i.supplier_id = ?) " +
            "AND (?::date IS NULL OR i.invoice_date >= ?) AND (?::date IS NULL OR i.invoice_date <= ?)"
        val f = from?.let(Date::valueOf)
        val t = to?.let(Date::valueOf)
        val args = arrayOf<Any?>(status, status, supplierId, supplierId, f, f, t, t)
        val total = jdbc.queryForObject("SELECT count(*) FROM invoice i $where", Long::class.java, *args)!!
        val items = jdbc.query(
            """SELECT i.*, s.name AS supplier_name FROM invoice i LEFT JOIN supplier s ON s.id = i.supplier_id $where
               ORDER BY i.invoice_date DESC NULLS FIRST, i.created_at DESC, i.id LIMIT $INVOICE_PAGE_SIZE OFFSET ?""",
            { rs, _ ->
                InvoiceSummary(
                    rs.uuid("id")!!, rs.getString("status"), rs.uuid("supplier_id"), rs.getString("supplier_name"), rs.getString("invoice_number"),
                    rs.date("invoice_date"), rs.longOrNull("total_incl_cents"), rs.getString("sum_check"), rs.getBoolean("is_credit_note"),
                    rs.getTimestamp("created_at").toInstant(),
                )
            },
            *args, page.toLong() * INVOICE_PAGE_SIZE,
        )
        return InvoicePage(items, page, INVOICE_PAGE_SIZE, total)
    }

    /** RLS: een factuur van een andere praktijk bestaat hier niet -> 404 (geen bestaan lekken). */
    @TenantTx(readOnly = true)
    fun detail(id: UUID): InvoiceDetail {
        val head = jdbc.query("SELECT i.*, s.name AS supplier_name FROM invoice i LEFT JOIN supplier s ON s.id = i.supplier_id WHERE i.id = ?", { rs, _ -> rs.toMap() }, id)
            .firstOrNull() ?: throw NotFoundException()
        // LEFT JOIN onder RLS: een product van een andere praktijk is onzichtbaar, dus naam/eenheid blijven dan leeg (DV23)
        val lines = jdbc.query(
            "SELECT l.*, p.name AS product_name, p.stock_unit AS product_stock_unit FROM invoice_line l " +
                "LEFT JOIN product p ON p.id = l.product_id AND p.practice_id = l.practice_id WHERE l.invoice_id = ? ORDER BY l.line_no",
            { rs, _ ->
            InvoiceLineView(
                rs.uuid("id")!!, rs.getInt("line_no"), rs.getString("raw_description"), rs.getString("supplier_sku"), rs.getBigDecimal("quantity"),
                rs.getString("unit_raw"), rs.longOrNull("unit_price_cents"), rs.getLong("discount_cents"), rs.longOrNull("line_total_cents"),
                rs.getBigDecimal("vat_rate"), rs.getString("line_type"), rs.uuid("product_id"), rs.getString("match_status"),
                rs.getBigDecimal("ai_confidence"), rs.getBigDecimal("units_per_pack"), rs.getBoolean("edited_by_user"),
                rs.getString("product_name"), rs.getString("product_stock_unit"),
            )
        }, id)
        val supplierId = head["supplier_id"] as UUID?
        val number = head["invoice_number"] as String?
        val hints = if (supplierId == null || number == null) emptyList() else jdbc.query(
            "SELECT id, invoice_number, invoice_date, status FROM invoice WHERE supplier_id = ? AND invoice_number = ? AND id <> ? AND status NOT IN ('rejected', 'reversed') ORDER BY created_at",
            { rs, _ -> DuplicateHint(rs.uuid("id")!!, rs.getString("invoice_number"), rs.date("invoice_date"), rs.getString("status")) },
            supplierId, number, id,
        )
        val mime = head["mime"] as String
        val file = FileLink(files.signedUrl(head["file_key"] as String, mime).toString(), clock.instant().plus(SIGNED_URL_TTL), mime)
        return InvoiceDetail(
            id, head["status"] as String, supplierId, head["supplier_name"] as String?, number, head["invoice_date"] as LocalDate?,
            head["is_credit_note"] as Boolean, head["total_excl_cents"] as Long?, head["vat_cents"] as Long?, head["total_incl_cents"] as Long?,
            head["currency"] as String, head["sum_check"] as String, head["status_reason"] as String?, head["extraction_error"] as String?,
            head["version"] as Int, head["created_at"] as Instant, head["booked_at"] as Instant?, lines, file, hints,
        )
    }

    private fun ResultSet.toMap(): Map<String, Any?> = mapOf(
        "supplier_id" to uuid("supplier_id"), "invoice_number" to getString("invoice_number"), "invoice_date" to date("invoice_date"),
        "mime" to getString("mime"), "file_key" to getString("file_key"), "status" to getString("status"), "supplier_name" to getString("supplier_name"),
        "is_credit_note" to getBoolean("is_credit_note"), "total_excl_cents" to longOrNull("total_excl_cents"), "vat_cents" to longOrNull("vat_cents"),
        "total_incl_cents" to longOrNull("total_incl_cents"), "currency" to getString("currency"), "sum_check" to getString("sum_check"),
        "status_reason" to getString("status_reason"), "extraction_error" to getString("extraction_error"), "version" to getInt("version"),
        "created_at" to getTimestamp("created_at").toInstant(), "booked_at" to getTimestamp("booked_at")?.toInstant(),
    )
}
