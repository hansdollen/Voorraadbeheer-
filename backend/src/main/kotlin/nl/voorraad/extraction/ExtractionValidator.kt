// implements: [TH3, AC28, AC29, T13] — skelet (rood)
package nl.voorraad.extraction

import java.math.BigDecimal
import java.time.LocalDate
import java.util.UUID

class InvalidExtractionException(message: String) : RuntimeException(message)

data class ValidatedLine(
    val lineNo: Int, val description: String, val supplierSku: String?, val quantity: BigDecimal?, val unit: String?,
    val unitPriceCents: Long?, val discountCents: Long, val lineTotalCents: Long?, val vatRate: BigDecimal?, val lineType: String,
    val categorySuggestion: String?, val productId: UUID?, val confidence: BigDecimal?,
)

data class ValidatedExtraction(
    val supplierName: String?, val supplierVat: String?, val invoiceNumber: String?, val invoiceDate: LocalDate?, val isCreditNote: Boolean,
    val currency: String, val totalExclCents: Long?, val vatCents: Long?, val totalInclCents: Long?, val lines: List<ValidatedLine>, val warnings: List<String>,
)

class ExtractionValidator(@Suppress("unused") private val knownProducts: Set<UUID>) {
    fun validate(@Suppress("UNUSED_PARAMETER") raw: String): ValidatedExtraction = TODO("T13")
}
