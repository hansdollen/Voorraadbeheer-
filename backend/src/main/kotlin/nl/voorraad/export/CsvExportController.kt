// implements: [A29, W13, TH16, AS32, N10, S7, T37, AC129, AC130, AC131, AC132, AC155] — CSV-exports in Excel-NL-formaat (voorraad, bewegingen, factuurregels), met audit export.csv
package nl.voorraad.export

import nl.voorraad.audit.AuditAction
import nl.voorraad.audit.AuditService
import nl.voorraad.auth.currentSessionUser
import nl.voorraad.common.ApiException
import nl.voorraad.common.PracticeTime
import nl.voorraad.stock.DashboardService
import nl.voorraad.tenant.TenantContext
import nl.voorraad.tenant.TenantTx
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Content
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
import java.sql.Date
import java.time.Clock
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

/** AS32: puntkomma, decimale komma, dd-mm-jjjj, UTF-8 met BOM. TH16: tekstcellen die met een formuleteken beginnen krijgen een '. */
object NlCsv {
    private const val SEP = ";"
    private val DATE = DateTimeFormatter.ofPattern("dd-MM-yyyy")

    /** Tekstcel: = + - @ tab of CR vooraan -> ' ervoor; ; " CR LF -> aanhalen. */
    fun text(value: String?): String {
        val v = value ?: ""
        val safe = if (v.isNotEmpty() && v[0] in "=+-@\t\r") "'$v" else v
        return if (safe.any { it == ';' || it == '"' || it == '\n' || it == '\r' }) "\"" + safe.replace("\"", "\"\"") + "\"" else safe
    }

    /** Getalcel: decimale komma, geen overbodige nullen; blijft een getal (geen '). */
    fun number(value: BigDecimal?): String = value?.stripTrailingZeros()?.let { if (it.scale() < 0) it.setScale(0) else it }?.toPlainString()?.replace('.', ',') ?: ""

    fun euro(cents: Long?): String = cents?.let { BigDecimal(it).movePointLeft(2).setScale(2).toPlainString().replace('.', ',') } ?: ""

    fun date(d: LocalDate?): String = d?.format(DATE) ?: ""

    fun render(header: List<String>, rows: List<List<String>>): ByteArray {
        val sb = StringBuilder("﻿").append(header.joinToString(SEP)).append("\r\n")
        for (r in rows) sb.append(r.joinToString(SEP)).append("\r\n")
        return sb.toString().toByteArray(Charsets.UTF_8)
    }
}

/** A29-periode: from en to verplicht (ISO), beide inclusief, from <= to, maximaal 7 jaar (to < from + 7 jaar). */
data class Period(val from: LocalDate, val to: LocalDate) {
    companion object {
        private fun bad(field: String, msg: String) = ApiException(HttpStatus.BAD_REQUEST, "validatie", msg, field)

        private fun parse(field: String, raw: String?): LocalDate {
            if (raw.isNullOrBlank()) throw bad(field, "Kies een begin- en einddatum")
            return try { LocalDate.parse(raw) } catch (e: DateTimeParseException) { throw bad(field, "Ongeldige datum (jjjj-mm-dd)") }
        }

        fun of(from: String?, to: String?): Period {
            val f = parse("from", from)
            val t = parse("to", to)
            if (f.isAfter(t)) throw bad("from", "Begindatum ligt na de einddatum")
            if (!t.isBefore(f.plusYears(7))) throw bad("to", "Kies een periode van maximaal 7 jaar")
            return Period(f, t)
        }
    }
}

data class CsvFile(val name: String, val bytes: ByteArray)

private val METHOD_NL = mapOf("manual" to "Handmatig", "counts" to "Tellingen", "orders" to "Bestellingen", "insufficient_data" to "Te weinig gegevens")
private val STATUS_NL = mapOf("ok" to "Op voorraad", "reorder_soon" to "Binnenkort bestellen", "reorder_now" to "Nu bestellen", "out" to "Op", "unknown" to "Onbekend")
private val TYPE_NL = mapOf(
    "receipt" to "Ontvangst", "count_correction" to "Telling", "count_void" to "Telling ingetrokken", "manual_adjustment" to "Correctie", "reversal" to "Teruggedraaid",
)

@Service
class CsvExportService(
    private val jdbc: JdbcTemplate,
    private val dashboard: DashboardService,
    private val audit: AuditService,
    private val clock: Clock,
) {
    private fun today(): LocalDate =
        PracticeTime.today(clock, ZoneId.of(jdbc.queryForObject("SELECT timezone FROM practice WHERE id = ?", String::class.java, TenantContext.current())!!))

    private fun record(type: String, period: Period?) {
        val after = buildString {
            append("{\"type\":\"").append(type).append('"')
            if (period != null) append(",\"from\":\"").append(period.from).append("\",\"to\":\"").append(period.to).append('"')
            append('}')
        }
        audit.record(currentSessionUser().userId, AuditAction.EXPORT_CSV, "export", TenantContext.current(), after = after)
    }

    @TenantTx
    fun stock(): CsvFile {
        val items = dashboard.stock(null, null).items
        val rows = items.map { i ->
            listOf(
                NlCsv.text(i.name), NlCsv.text(i.categoryName), NlCsv.text(i.unit), NlCsv.number(i.expectedQty), NlCsv.number(i.dailyUsage),
                METHOD_NL[i.method] ?: i.method, NlCsv.number(i.reorderPoint), STATUS_NL[i.status] ?: i.status,
                NlCsv.date(i.predictedStockoutOn?.let(LocalDate::parse)), NlCsv.date(i.lastReceiptOn?.let(LocalDate::parse)), NlCsv.euro(i.lastPriceCents),
            )
        }
        record("stock", null)
        return CsvFile(
            "voorraad-${today()}.csv",
            NlCsv.render(
                listOf("Product", "Categorie", "Eenheid", "Verwacht", "Verbruik per dag", "Methode", "Bestelpunt", "Status", "Op naar verwachting", "Laatste ontvangst", "Laatste prijs (EUR)"),
                rows,
            ),
        )
    }

    @TenantTx
    fun movements(period: Period): CsvFile {
        val rows = jdbc.query(
            """SELECT m.occurred_on, p.name, m.type, m.qty_delta, p.stock_unit, i.invoice_number, m.reason, u.name AS user_name
               FROM stock_movement m
               JOIN product p ON p.id = m.product_id
               LEFT JOIN invoice_line l ON l.id = m.invoice_line_id
               LEFT JOIN invoice i ON i.id = l.invoice_id
               LEFT JOIN app_user u ON u.id = m.user_id
               WHERE m.practice_id = ? AND m.occurred_on BETWEEN ? AND ?
               ORDER BY m.occurred_on, m.created_at, m.id""",
            { rs, _ ->
                val type = rs.getString("type")
                val source = when (type) {
                    "receipt", "reversal" -> "Factuur " + (rs.getString("invoice_number") ?: "zonder nummer")
                    "count_correction", "count_void" -> "Telling"
                    else -> "Handmatig"
                }
                listOf(
                    NlCsv.date(rs.getDate("occurred_on").toLocalDate()), NlCsv.text(rs.getString("name")), TYPE_NL[type] ?: type, NlCsv.number(rs.getBigDecimal("qty_delta")),
                    NlCsv.text(rs.getString("stock_unit")), NlCsv.text(source), NlCsv.text(rs.getString("reason")), NlCsv.text(rs.getString("user_name")),
                )
            },
            TenantContext.current(), Date.valueOf(period.from), Date.valueOf(period.to),
        )
        record("movements", period)
        return CsvFile("bewegingen-${period.from}-${period.to}.csv", NlCsv.render(listOf("Datum", "Product", "Type", "Aantal", "Eenheid", "Bron", "Reden", "Gebruiker"), rows))
    }

    /** Alleen geboekte facturen met factuurdatum in de periode (DV47). */
    @TenantTx
    fun invoiceLines(period: Period): CsvFile {
        val rows = jdbc.query(
            """SELECT s.name AS supplier, i.invoice_number, i.invoice_date, l.line_no, l.raw_description, l.supplier_sku, l.quantity, l.unit_price_cents,
                      l.discount_cents, l.line_total_cents, l.vat_rate, p.name AS product
               FROM invoice_line l
               JOIN invoice i ON i.id = l.invoice_id
               LEFT JOIN supplier s ON s.id = i.supplier_id
               LEFT JOIN product p ON p.id = l.product_id
               WHERE l.practice_id = ? AND i.status = 'booked' AND i.invoice_date BETWEEN ? AND ?
               ORDER BY i.invoice_date, s.name, i.invoice_number, l.line_no""",
            { rs, _ ->
                fun cents(col: String) = rs.getLong(col).takeUnless { rs.wasNull() }
                listOf(
                    NlCsv.text(rs.getString("supplier")), NlCsv.text(rs.getString("invoice_number")), NlCsv.date(rs.getDate("invoice_date")?.toLocalDate()), rs.getInt("line_no").toString(),
                    NlCsv.text(rs.getString("raw_description")), NlCsv.text(rs.getString("supplier_sku")), NlCsv.number(rs.getBigDecimal("quantity")),
                    NlCsv.euro(cents("unit_price_cents")), NlCsv.euro(cents("discount_cents")), NlCsv.euro(cents("line_total_cents")), NlCsv.number(rs.getBigDecimal("vat_rate")),
                    NlCsv.text(rs.getString("product")),
                )
            },
            TenantContext.current(), Date.valueOf(period.from), Date.valueOf(period.to),
        )
        record("invoice-lines", period)
        return CsvFile(
            "factuurregels-${period.from}-${period.to}.csv",
            NlCsv.render(
                listOf("Leverancier", "Factuurnummer", "Factuurdatum", "Regel", "Omschrijving", "SKU", "Aantal", "Stukprijs (EUR)", "Korting (EUR)", "Regeltotaal (EUR)", "Btw (%)", "Product"),
                rows,
            ),
        )
    }
}

@RestController
class CsvExportController(private val service: CsvExportService) {
    private fun send(f: CsvFile): ResponseEntity<ByteArray> = ResponseEntity.ok()
        .contentType(MediaType.parseMediaType("text/csv; charset=UTF-8"))
        .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"${f.name}\"")
        .body(f.bytes)

    @GetMapping("/api/exports/stock.csv")
    @Operation(summary = "Voorraad-CSV (A29)", responses = [ApiResponse(responseCode = "200", content = [Content(mediaType = "text/csv")])])
    fun stock(): ResponseEntity<ByteArray> = send(service.stock())

    @GetMapping("/api/exports/movements.csv")
    @Operation(summary = "Bewegingen-CSV (A29)", responses = [ApiResponse(responseCode = "200", content = [Content(mediaType = "text/csv")])])
    fun movements(@RequestParam(required = false) from: String?, @RequestParam(required = false) to: String?): ResponseEntity<ByteArray> =
        send(service.movements(Period.of(from, to)))

    @GetMapping("/api/exports/invoice-lines.csv")
    @Operation(summary = "Factuurregels-CSV (A29)", responses = [ApiResponse(responseCode = "200", content = [Content(mediaType = "text/csv")])])
    fun invoiceLines(@RequestParam(required = false) from: String?, @RequestParam(required = false) to: String?): ResponseEntity<ByteArray> =
        send(service.invoiceLines(Period.of(from, to)))
}
