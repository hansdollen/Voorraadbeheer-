// implements: [A4, AC34, AC35, DR4, DR6, T15] — regels controleren: alleen in needs_review, optimistic locking (version), product kiezen/nieuw/negeren
package nl.voorraad.invoice

import nl.voorraad.audit.AuditAction
import nl.voorraad.audit.AuditGuard
import nl.voorraad.audit.AuditService
import nl.voorraad.common.ApiException
import nl.voorraad.common.NotFoundException
import nl.voorraad.common.UuidV7
import nl.voorraad.product.PackConversion
import nl.voorraad.product.PackProblem
import nl.voorraad.tenant.TenantContext
import nl.voorraad.tenant.TenantTx
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import tools.jackson.databind.json.JsonMapper
import java.math.BigDecimal
import java.sql.Timestamp
import java.time.Clock
import java.util.UUID

data class NewProduct(val name: String?, val categoryId: UUID?, val stockUnit: String?)

data class LineEdit(
    val lineNo: Int? = null, val add: Boolean? = null, val description: String? = null, val quantity: BigDecimal? = null, val unitPriceCents: Long? = null, val lineTotalCents: Long? = null, val lineType: String? = null,
    val productId: UUID? = null, val unitsPerPack: BigDecimal? = null, val newProduct: NewProduct? = null, val ignore: Boolean? = null,
)

data class LinesUpdate(val version: Int?, val lines: List<LineEdit>?)

const val STALE_MESSAGE = "Iemand anders heeft deze factuur gewijzigd — herladen"
private val LINE_TYPES = setOf("product", "shipping", "discount", "deposit", "other")
private val MAX_QTY = BigDecimal("10000")
private const val MAX_CENTS = 10_000_000L
private val STATUS_LABEL = mapOf(
    "uploaded" to "wordt gelezen", "extracting" to "wordt gelezen", "extraction_failed" to "uitlezen mislukt",
    "booked" to "geboekt", "rejected" to "afgewezen", "reversed" to "teruggedraaid",
)

private fun bad(message: String, field: String) = ApiException(HttpStatus.BAD_REQUEST, "validatie", message, field)
private fun rule(message: String, field: String? = null) = ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "bedrijfsregel", message, field)

private class Line(
    val id: UUID, val lineNo: Int, val quantity: BigDecimal, val unitPriceCents: Long?, val lineTotalCents: Long?, val lineType: String,
    val productId: UUID?, val matchStatus: String?, val unitsPerPack: BigDecimal?,
)

@Service
class ReviewService(
    private val jdbc: JdbcTemplate,
    private val audit: AuditService,
    private val query: InvoiceQueryService,
    private val clock: Clock,
) {
    private val json = JsonMapper.builder().build()

    @TenantTx
    fun updateLines(invoiceId: UUID, userId: UUID, req: LinesUpdate): InvoiceDetail {
        val version = req.version ?: throw bad("Verplicht veld ontbreekt", "version")
        val edits = req.lines?.takeIf { it.isNotEmpty() } ?: throw bad("Verplicht veld ontbreekt", "lines")
        if (edits.size > 200) throw bad("Te veel regels", "lines")

        // rij-lock: twee gelijktijdige opslagen met dezelfde version -> de tweede ziet de nieuwe version (409)
        val head = jdbc.query("SELECT status, version, total_excl_cents FROM invoice WHERE id = ? FOR UPDATE", { rs, _ ->
            Triple(rs.getString(1), rs.getInt(2), rs.getLong(3).takeUnless { rs.wasNull() })
        }, invoiceId).firstOrNull() ?: throw NotFoundException()
        if (head.first != "needs_review") throw rule("Factuur is niet meer te bewerken (status ${STATUS_LABEL[head.first] ?: head.first})")
        if (head.second != version) throw ApiException(HttpStatus.CONFLICT, "verouderd", STALE_MESSAGE)

        val lines = jdbc.query("SELECT * FROM invoice_line WHERE invoice_id = ? ORDER BY line_no", { rs, _ ->
            Line(
                rs.getObject("id", UUID::class.java), rs.getInt("line_no"), rs.getBigDecimal("quantity"),
                rs.getLong("unit_price_cents").takeUnless { rs.wasNull() }, rs.getLong("line_total_cents").takeUnless { rs.wasNull() },
                rs.getString("line_type"), rs.getObject("product_id", UUID::class.java), rs.getString("match_status"), rs.getBigDecimal("units_per_pack"),
            )
        }, invoiceId).associateBy { it.lineNo }

        edits.forEachIndexed { i, e -> validate(i, e, lines) }
        val existingEdits = edits.filter { it.add != true }
        if (existingEdits.map { it.lineNo }.toSet().size != existingEdits.size) throw bad("Regel staat dubbel in het verzoek", "lines")
        if (lines.size + edits.count { it.add == true } > 200) throw bad("Te veel regels", "lines")

        val practiceId = TenantContext.current()
        val changed = mutableListOf<Int>()
        var nextNo = (lines.keys.maxOrNull() ?: 0) + 1
        for ((i, e) in edits.withIndex()) {
            if (e.add == true) {
                val no = nextNo++
                val (productId, status, units) = resolveChoice(e, null, null, null, userId, practiceId, i)
                jdbc.update(
                    """
                    INSERT INTO invoice_line (id, practice_id, invoice_id, line_no, raw_description, quantity, unit_price_cents, line_total_cents,
                        line_type, product_id, match_status, units_per_pack, edited_by_user)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, true)
                    """.trimIndent(),
                    UuidV7.next(clock.millis()), practiceId, invoiceId, no, e.description!!.trim(), e.quantity, e.unitPriceCents, e.lineTotalCents,
                    e.lineType, productId, status, units,
                )
                changed += no
                continue
            }
            val old = lines.getValue(e.lineNo!!)
            val (productId, status, units) = resolveChoice(e, old.productId, old.matchStatus, old.unitsPerPack, userId, practiceId, i)
            val q = e.quantity ?: old.quantity
            val price = e.unitPriceCents ?: old.unitPriceCents
            val total = e.lineTotalCents ?: old.lineTotalCents
            val type = e.lineType ?: old.lineType
            val isChanged = q.compareTo(old.quantity) != 0 || price != old.unitPriceCents || total != old.lineTotalCents || type != old.lineType ||
                productId != old.productId || status != old.matchStatus || !sameDecimal(units, old.unitsPerPack)
            if (!isChanged) continue
            changed += old.lineNo
            jdbc.update(
                """
                UPDATE invoice_line SET quantity = ?, unit_price_cents = ?, line_total_cents = ?, line_type = ?, product_id = ?, match_status = ?,
                       units_per_pack = ?, edited_by_user = true
                WHERE id = ?
                """.trimIndent(),
                q, price, total, type, productId, status, units, old.id,
            )
        }

        if (changed.isEmpty()) {
            AuditGuard.unchanged()
            return query.detail(invoiceId)
        }
        val totals = jdbc.queryForList("SELECT line_total_cents FROM invoice_line WHERE invoice_id = ?", Long::class.javaObjectType, invoiceId)
        val sum = SumCheck.check(totals, head.third)
        jdbc.update(
            "UPDATE invoice SET sum_check = ?, version = version + 1, updated_at = ? WHERE id = ?",
            sum, Timestamp.from(clock.instant()), invoiceId,
        )
        audit.record(
            userId, AuditAction.INVOICE_LINES_EDIT, "invoice", invoiceId,
            after = json.writeValueAsString(mapOf("lines" to changed, "version" to version + 1, "sum_check" to sum)),
        )
        return query.detail(invoiceId)
    }

    /** Productkeuze: negeren, bestaand (eigen praktijk, actief) of nieuw; anders blijft de huidige koppeling. */
    private fun resolveChoice(
        e: LineEdit, productId: UUID?, status: String?, units: BigDecimal?, userId: UUID, practiceId: UUID, i: Int,
    ): Triple<UUID?, String?, BigDecimal?> = when {
        e.ignore == true -> Triple(null, "ignored", e.unitsPerPack ?: units)
        e.productId != null -> {
            // FK naar product negeert RLS: praktijk hier expliciet controleren (DV23)
            val ok = jdbc.queryForObject(
                "SELECT count(*) FROM product WHERE id = ? AND practice_id = ? AND status = 'active'", Long::class.java, e.productId, practiceId,
            )!! > 0
            if (!ok) throw rule("Onbekend product", "lines[$i].productId")
            Triple(e.productId, "confirmed", e.unitsPerPack ?: units)
        }
        e.newProduct != null -> Triple(createProduct(userId, practiceId, e.newProduct, i), "new_product", e.unitsPerPack ?: BigDecimal.ONE)
        else -> Triple(productId, status, e.unitsPerPack ?: units)
    }

    private fun validate(i: Int, e: LineEdit, lines: Map<Int, Line>) {
        val f = "lines[$i]"
        if (e.add == true) {
            if (e.description.isNullOrBlank() || e.description.trim().length > 500) throw bad("Omschrijving is verplicht (max 500 tekens)", "$f.description")
            if (e.quantity == null) throw bad("Verplicht veld ontbreekt", "$f.quantity")
            if (e.lineType == null) throw bad("Verplicht veld ontbreekt", "$f.lineType")
        } else {
            val no = e.lineNo ?: throw bad("Verplicht veld ontbreekt", "$f.lineNo")
            if (no !in lines) throw bad("Onbekend regelnummer", "$f.lineNo")
        }
        e.quantity?.let { if (it.abs() > MAX_QTY || it.stripTrailingZeros().scale() > 3) throw bad("Aantal moet tussen -10.000 en 10.000 liggen (max 3 decimalen)", "$f.quantity") }
        e.unitPriceCents?.let { if (it !in 0..MAX_CENTS) throw bad("Prijs moet tussen 0 en 100.000 EUR liggen", "$f.unitPriceCents") }
        e.lineTotalCents?.let { if (it !in -MAX_CENTS..MAX_CENTS) throw bad("Regeltotaal buiten bereik", "$f.lineTotalCents") }
        e.lineType?.let { if (it !in LINE_TYPES) throw bad("Onbekend regeltype", "$f.lineType") }
        when (PackConversion.problem(e.unitsPerPack ?: BigDecimal.ONE)) {
            PackProblem.MISSING -> throw rule("Vul aantal per verpakking in", "$f.unitsPerPack") // DR8/AC42: 0 -> 422
            PackProblem.OUT_OF_RANGE -> throw bad("Aantal per verpakking moet hoogstens 10.000 zijn (max 6 decimalen)", "$f.unitsPerPack")
            null -> {}
        }
        if (listOf(e.productId != null, e.newProduct != null, e.ignore == true).count { it } > 1) {
            throw bad("Kies één: bestaand product, nieuw product of negeren", f)
        }
        e.newProduct?.let { p ->
            if (p.name.isNullOrBlank() || p.name.trim().length > 200) throw bad("Naam is verplicht (max 200 tekens)", "$f.newProduct.name")
            if (p.categoryId == null) throw bad("Verplicht veld ontbreekt", "$f.newProduct.categoryId")
            if (p.stockUnit.isNullOrBlank() || p.stockUnit.trim().length > 30) throw bad("Eenheid is verplicht (max 30 tekens)", "$f.newProduct.stockUnit")
        }
    }

    private fun createProduct(userId: UUID, practiceId: UUID, p: NewProduct, i: Int): UUID {
        // categorie: standaard (practice_id null) of eigen; RLS verbergt die van andere praktijken
        val visible = jdbc.queryForObject("SELECT count(*) FROM category WHERE id = ?", Long::class.java, p.categoryId)!! > 0
        if (!visible) throw rule("Onbekende categorie", "lines[$i].newProduct.categoryId")
        val id = UuidV7.next(clock.millis())
        val now = Timestamp.from(clock.instant())
        jdbc.update(
            "INSERT INTO product (id, practice_id, name, category_id, stock_unit, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?)",
            id, practiceId, p.name!!.trim(), p.categoryId, p.stockUnit!!.trim(), now, now,
        )
        audit.record(
            userId, AuditAction.PRODUCT_CREATE, "product", id,
            after = json.writeValueAsString(mapOf("name" to p.name.trim(), "category_id" to p.categoryId.toString(), "stock_unit" to p.stockUnit.trim())),
        )
        return id
    }

    private fun sameDecimal(a: BigDecimal?, b: BigDecimal?) = if (a == null || b == null) a == b else a.compareTo(b) == 0
}
