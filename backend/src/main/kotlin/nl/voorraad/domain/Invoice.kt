// implements: [E4, E5, DR4, DR5]
package nl.voorraad.domain

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.Table
import jakarta.persistence.Version
import org.hibernate.annotations.JdbcTypeCode
import org.hibernate.type.SqlTypes
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

@Entity
@Table(name = "invoice")
class Invoice(
    @Column(name = "practice_id", nullable = false, updatable = false) var practiceId: UUID = UUID(0, 0),
    @Column(name = "supplier_id") var supplierId: UUID? = null,
    @Column(name = "invoice_number") var invoiceNumber: String? = null,
    @Column(name = "invoice_date") var invoiceDate: LocalDate? = null,
    @Column(name = "is_credit_note", nullable = false) var isCreditNote: Boolean = false,
    @Column(name = "total_excl_cents") var totalExclCents: Long? = null,
    @Column(name = "vat_cents") var vatCents: Long? = null,
    @Column(name = "total_incl_cents") var totalInclCents: Long? = null,
    @Column(name = "currency", nullable = false, length = 3) @JdbcTypeCode(SqlTypes.CHAR) var currency: String = "EUR",
    @Column(name = "file_key", nullable = false) var fileKey: String = "",
    @Column(name = "file_sha256", nullable = false, length = 64) @JdbcTypeCode(SqlTypes.CHAR) var fileSha256: String = "",
    @Column(name = "mime", nullable = false) var mime: String = "",
    @Column(name = "source", nullable = false) var source: String = "upload",
    @Column(name = "status", nullable = false) var status: String = "uploaded",
    @Column(name = "uploaded_by", nullable = false) var uploadedBy: UUID = UUID(0, 0),
    @Column(name = "booked_by") var bookedBy: UUID? = null,
    @Column(name = "booked_at") var bookedAt: Instant? = null,
    @Column(name = "extraction_model", nullable = false) var extractionModel: String = "",
    @Column(name = "prompt_version") var promptVersion: String? = null,
    @Column(name = "extraction_error") var extractionError: String? = null,
    @Column(name = "extraction_attempts", nullable = false) var extractionAttempts: Int = 0,
    @Column(name = "next_attempt_at") var nextAttemptAt: Instant? = null,
    @Column(name = "sum_check", nullable = false) var sumCheck: String = "unknown",
    @Column(name = "status_reason") var statusReason: String? = null,
    @Column(name = "created_at", nullable = false, updatable = false) var createdAt: Instant = Instant.now(),
    @Column(name = "updated_at", nullable = false) var updatedAt: Instant = Instant.now(),
    @Version @Column(name = "version", nullable = false) var version: Int = 0,
) : BaseEntity()

@Entity
@Table(name = "invoice_line")
class InvoiceLine(
    @Column(name = "practice_id", nullable = false, updatable = false) var practiceId: UUID = UUID(0, 0),
    @Column(name = "invoice_id", nullable = false, updatable = false) var invoiceId: UUID = UUID(0, 0),
    @Column(name = "line_no", nullable = false) var lineNo: Int = 1,
    @Column(name = "raw_description", nullable = false) var rawDescription: String = "",
    @Column(name = "supplier_sku") var supplierSku: String? = null,
    @Column(name = "quantity", nullable = false, precision = 10, scale = 3) var quantity: BigDecimal = BigDecimal.ZERO,
    @Column(name = "unit_raw") var unitRaw: String? = null,
    @Column(name = "unit_price_cents") var unitPriceCents: Long? = null,
    @Column(name = "discount_cents", nullable = false) var discountCents: Long = 0,
    @Column(name = "line_total_cents") var lineTotalCents: Long? = null,
    @Column(name = "vat_rate", precision = 4, scale = 2) var vatRate: BigDecimal? = null,
    @Column(name = "line_type", nullable = false) var lineType: String = "product",
    @Column(name = "product_id") var productId: UUID? = null,
    @Column(name = "match_status") var matchStatus: String? = null,
    @Column(name = "ai_confidence", precision = 3, scale = 2) var aiConfidence: BigDecimal? = null,
    @Column(name = "units_per_pack", precision = 12, scale = 6) var unitsPerPack: BigDecimal? = null,
    @Column(name = "edited_by_user", nullable = false) var editedByUser: Boolean = false,
) : BaseEntity()
