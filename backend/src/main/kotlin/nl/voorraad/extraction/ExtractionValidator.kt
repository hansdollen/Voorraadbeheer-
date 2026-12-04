// implements: [TH3, AC28, AC29, T13] — modeluitvoer is onbetrouwbare data: alleen bekende velden, binnen grenzen, anders null + waarschuwing
package nl.voorraad.extraction

import tools.jackson.core.JacksonException
import tools.jackson.databind.DeserializationFeature
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.math.BigDecimal
import java.time.LocalDate
import java.time.format.DateTimeParseException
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

const val MAX_LINES = 200
const val MAX_QUANTITY = 10_000L
const val MAX_CENTS = 10_000_000L // 100.000,00 EUR
private val TOP_FIELDS = setOf(
    "supplier_name", "supplier_vat", "invoice_number", "invoice_date", "is_credit_note", "currency",
    "total_excl_cents", "vat_cents", "total_incl_cents", "lines", "warnings",
)
private val LINE_FIELDS = setOf(
    "line_no", "description", "supplier_sku", "quantity", "unit", "unit_price_cents", "discount_cents", "line_total_cents",
    "vat_rate", "line_type", "category_suggestion", "product_match",
)
private val LINE_TYPES = setOf("product", "shipping", "discount", "deposit", "other")
private val VAT_RATES = setOf(0, 9, 21)
private val MIN_DATE: LocalDate = LocalDate.of(2000, 1, 1)
private val SAFE_NAME = Regex("[^A-Za-z0-9_]")

class ExtractionValidator(private val knownProducts: Set<UUID>) {
    private val json = JsonMapper.builder().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).build()

    fun validate(raw: String): ValidatedExtraction {
        val root = try { json.readTree(raw) } catch (_: JacksonException) { throw InvalidExtractionException("Antwoord is geen geldige JSON") }
        if (root == null || !root.isObject) throw InvalidExtractionException("Antwoord is geen JSON-object")
        val w = mutableListOf<String>()
        unknownFields(root, TOP_FIELDS, "factuur", w)

        val linesNode = root["lines"]?.takeIf { it.isArray }
        if (linesNode != null && linesNode.size() > MAX_LINES) w += "Meer dan $MAX_LINES regels; alleen de eerste $MAX_LINES zijn overgenomen"
        val lines = linesNode?.take(MAX_LINES)?.mapIndexedNotNull { i, n -> if (n.isObject) line(i + 1, n, w) else null }.orEmpty()

        val modelWarnings = root["warnings"]?.takeIf { it.isArray }?.filter { it.isString }?.take(10)?.map { "Model: " + text(it, 200)!! }.orEmpty()
        return ValidatedExtraction(
            supplierName = text(root["supplier_name"], 200),
            supplierVat = text(root["supplier_vat"], 30),
            invoiceNumber = text(root["invoice_number"], 100),
            invoiceDate = date(root["invoice_date"], w),
            isCreditNote = root["is_credit_note"]?.takeIf { it.isBoolean }?.booleanValue() ?: false,
            currency = text(root["currency"], 3)?.takeIf { it.matches(Regex("[A-Z]{3}")) } ?: "EUR",
            totalExclCents = cents(root["total_excl_cents"], -MAX_CENTS, "Totaal excl. btw", w),
            vatCents = cents(root["vat_cents"], -MAX_CENTS, "Btw-bedrag", w),
            totalInclCents = cents(root["total_incl_cents"], -MAX_CENTS, "Totaal incl. btw", w),
            lines = lines,
            warnings = w + modelWarnings,
        )
    }

    private fun line(no: Int, n: JsonNode, w: MutableList<String>): ValidatedLine {
        val p = "Regel $no"
        unknownFields(n, LINE_FIELDS, p, w)
        n["product_match"]?.takeIf { it.isObject }?.let { unknownFields(it, setOf("product_id", "confidence"), "$p productmatch", w) }
        val qty = n["quantity"]?.takeIf { !it.isNull }?.let { q ->
            val d = if (q.isNumber) q.decimalValue() else null
            if (d != null && d.signum() >= 0 && d <= BigDecimal.valueOf(MAX_QUANTITY) && d.scale() <= 3) d.stripTrailingZeros().let { if (it.scale() < 0) it.setScale(0) else it }
            else { w += "$p: aantal ongeldig of buiten 0–$MAX_QUANTITY, leeggelaten"; null }
        }
        val price = n["unit_price_cents"]?.takeIf { !it.isNull }?.let { v ->
            val c = integral(v)
            if (c != null && c in 0..MAX_CENTS) c else { w += "$p: prijs ongeldig of boven 100.000 EUR, leeggelaten"; null }
        }
        val type = text(n["line_type"], 20)?.takeIf { it in LINE_TYPES } ?: "other"
        val vat = n["vat_rate"]?.takeIf { !it.isNull }?.let { v ->
            val c = integral(v)?.toInt()
            if (c != null && c in VAT_RATES) BigDecimal(c) else { w += "$p: btw-tarief onbekend, leeggelaten"; null }
        }
        val match = n["product_match"]
        val pid = match?.get("product_id")?.takeIf { it.isString }?.asString()?.let { runCatching { UUID.fromString(it) }.getOrNull() }
        val conf = match?.get("confidence")?.takeIf { it.isNumber }?.decimalValue()
        val validMatch = pid != null && pid in knownProducts && conf != null && conf.signum() >= 0 && conf <= BigDecimal.ONE
        return ValidatedLine(
            lineNo = no,
            description = text(n["description"], 500) ?: "",
            supplierSku = text(n["supplier_sku"], 100),
            quantity = qty,
            unit = text(n["unit"], 30),
            unitPriceCents = price,
            discountCents = cents(n["discount_cents"], 0, "$p korting", w) ?: 0,
            lineTotalCents = cents(n["line_total_cents"], -MAX_CENTS, "$p regeltotaal", w),
            vatRate = vat,
            lineType = type,
            categorySuggestion = text(n["category_suggestion"], 100),
            productId = if (validMatch) pid else null,
            confidence = if (validMatch) conf else null,
        )
    }

    private fun unknownFields(n: JsonNode, allowed: Set<String>, where: String, w: MutableList<String>) {
        n.propertyNames().filter { it !in allowed }.forEach { w += "Onbekend veld genegeerd ($where): ${it.take(40).replace(SAFE_NAME, "_")}" }
    }

    /** Alleen hele getallen (centen); 1234.56 of "1.234,56" is fout. */
    private fun integral(v: JsonNode): Long? = when {
        v.isIntegralNumber && v.canConvertToLong() -> v.longValue()
        v.isNumber && v.decimalValue().stripTrailingZeros().scale() <= 0 -> runCatching { v.decimalValue().longValueExact() }.getOrNull()
        else -> null
    }

    private fun cents(v: JsonNode?, min: Long, label: String, w: MutableList<String>): Long? {
        if (v == null || v.isNull) return null
        val c = integral(v)
        return when {
            c == null -> { w += "$label: bedrag is geen heel aantal centen, leeggelaten"; null }
            c !in min..MAX_CENTS -> { w += "$label: bedrag buiten bereik, leeggelaten"; null }
            else -> c
        }
    }

    private fun date(v: JsonNode?, w: MutableList<String>): LocalDate? {
        val s = text(v, 10) ?: return null
        val d = try { LocalDate.parse(s) } catch (_: DateTimeParseException) { null }
        if (d == null || d < MIN_DATE || d > LocalDate.of(2100, 1, 1)) { w += "Factuurdatum ongeldig, leeggelaten"; return null }
        return d
    }

    private fun text(v: JsonNode?, max: Int): String? =
        v?.takeIf { it.isString }?.asString()?.replace(Regex("\\p{Cntrl}"), " ")?.trim()?.take(max)?.ifEmpty { null }
}
