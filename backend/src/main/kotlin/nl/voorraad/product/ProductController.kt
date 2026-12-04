// implements: [A8, A9, E6, AS29, AC49, AC50, T18] — producten: zoeken (naam of leveranciersomschrijving), aanmaken, wijzigen
package nl.voorraad.product

import com.fasterxml.jackson.annotation.JsonInclude
import nl.voorraad.audit.AuditAction
import nl.voorraad.audit.AuditGuard
import nl.voorraad.audit.AuditService
import nl.voorraad.auth.currentSessionUser
import nl.voorraad.common.ApiException
import nl.voorraad.common.NotFoundException
import nl.voorraad.common.UuidV7
import nl.voorraad.tenant.TenantContext
import nl.voorraad.tenant.TenantTx
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.math.BigDecimal
import java.sql.ResultSet
import java.sql.Timestamp
import java.time.Clock
import java.util.UUID

@JsonInclude(JsonInclude.Include.NON_NULL)
data class ProductView(
    val id: UUID, val name: String, val categoryId: UUID, val categoryName: String, val stockUnit: String, val leadTimeDays: Int?, val safetyDays: Int?,
    val usageOverridePerDay: BigDecimal?, val tracking: Boolean, val status: String, val lastUnitPriceCents: Long?, val stockOnHand: BigDecimal,
    val hasMovements: Boolean, val version: Int,
)

data class ProductPage(val items: List<ProductView>, val page: Int, val size: Int, val total: Long)

const val PRODUCT_PAGE_SIZE = 50
private val PRODUCT_STATUSES = setOf("active", "archived", "merged")
private val PRODUCT_FIELDS = setOf("name", "categoryId", "stockUnit", "leadTimeDays", "safetyDays", "usageOverridePerDay", "tracking", "status")
private val MAX_USAGE = BigDecimal("10000")

private const val SELECT = """
    SELECT p.*, c.name AS category_name,
           coalesce((SELECT sum(m.qty_delta) FROM stock_movement m WHERE m.product_id = p.id), 0)::numeric(14,3) AS on_hand,
           EXISTS (SELECT 1 FROM stock_movement m WHERE m.product_id = p.id) AS has_movements
    FROM product p JOIN category c ON c.id = p.category_id"""

/** LIKE-tekens in de zoekterm letterlijk nemen. */
private fun likeEscape(q: String) = "%" + q.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"

@Service
class ProductService(private val jdbc: JdbcTemplate, private val audit: AuditService, private val clock: Clock) {
    private val json = JsonMapper.builder().build()

    @TenantTx(readOnly = true)
    fun list(q: String?, categoryId: UUID?, status: String, page: Int): ProductPage {
        if (status !in PRODUCT_STATUSES) throw badField("Onbekende status", "status")
        if (page !in 0..10_000) throw badField("Ongeldige waarde", "page")
        val like = q?.trim()?.takeIf { it.isNotEmpty() }?.take(100)?.let(::likeEscape)
        val where = """WHERE p.practice_id = ? AND p.status = ? AND (?::uuid IS NULL OR p.category_id = ?)
            AND (?::text IS NULL OR p.name ILIKE ? ESCAPE '\' OR EXISTS (SELECT 1 FROM supplier_article a WHERE a.product_id = p.id AND a.normalized_description ILIKE ? ESCAPE '\'))"""
        val args = arrayOf<Any?>(TenantContext.current(), status, categoryId, categoryId, like, like, like)
        val total = jdbc.queryForObject("SELECT count(*) FROM product p $where", Long::class.java, *args)!!
        val items = jdbc.query("$SELECT $where ORDER BY lower(p.name), p.id LIMIT $PRODUCT_PAGE_SIZE OFFSET ?", { rs, _ -> rs.view() }, *args, page.toLong() * PRODUCT_PAGE_SIZE)
        return ProductPage(items, page, PRODUCT_PAGE_SIZE, total)
    }

    @TenantTx
    fun create(userId: UUID, node: JsonNode): ProductView {
        val b = Body(node, PRODUCT_FIELDS - "status")
        val name = b.text("name", 200, required = true)!!
        val category = b.uuid("categoryId", required = true)!!
        val unit = b.text("stockUnit", 30, required = true)!!
        val lead = b.int("leadTimeDays", 0..60)
        val safety = b.int("safetyDays", 0..90)
        val usage = usage(b)
        checkCategory(category)
        val id = UuidV7.next(clock.millis())
        val now = Timestamp.from(clock.instant())
        jdbc.update(
            "INSERT INTO product (id, practice_id, name, category_id, stock_unit, lead_time_days, safety_days, usage_override_per_day, tracking, created_at, updated_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
            id, TenantContext.current(), name, category, unit, lead, safety, usage, b.bool("tracking") ?: true, now, now,
        )
        audit.record(userId, AuditAction.PRODUCT_CREATE, "product", id, after = json.writeValueAsString(mapOf("name" to name, "category_id" to category.toString(), "stock_unit" to unit)))
        return get(id)
    }

    @TenantTx
    fun update(userId: UUID, id: UUID, node: JsonNode): ProductView {
        val b = Body(node, PRODUCT_FIELDS)
        val cur = jdbc.query("$SELECT WHERE p.id = ? AND p.practice_id = ? FOR UPDATE OF p", { rs, _ -> rs.view() }, id, TenantContext.current()).firstOrNull()
            ?: throw NotFoundException()
        if (cur.status == "merged") throw ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "bedrijfsregel", "Samengevoegd product kan niet meer gewijzigd worden")
        val name = if (b.has("name")) b.text("name", 200, required = true)!! else cur.name
        val category = if (b.has("categoryId")) b.uuid("categoryId", required = true)!!.also { if (it != cur.categoryId) checkCategory(it) } else cur.categoryId
        val unit = if (b.has("stockUnit")) b.text("stockUnit", 30, required = true)!! else cur.stockUnit
        val lead = if (b.has("leadTimeDays")) b.int("leadTimeDays", 0..60) else cur.leadTimeDays
        val safety = if (b.has("safetyDays")) b.int("safetyDays", 0..90) else cur.safetyDays
        val usageNew = if (b.has("usageOverridePerDay")) usage(b) else cur.usageOverridePerDay
        val tracking = if (b.has("tracking")) b.bool("tracking")!! else cur.tracking
        val status = if (b.has("status")) b.text("status", 20, required = true)!!.also { if (it !in setOf("active", "archived")) throw badField("Status moet active of archived zijn", "status") } else cur.status
        // AS29: eenheid vast zodra er bewegingen zijn (anders kloppen oude hoeveelheden niet meer)
        if (unit != cur.stockUnit && cur.hasMovements) {
            throw ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "bedrijfsregel", "Eenheid kan niet meer gewijzigd worden: er zijn al voorraadbewegingen", "stockUnit")
        }
        val usageChanged = !same(usageNew, cur.usageOverridePerDay)
        val otherChanged = name != cur.name || category != cur.categoryId || unit != cur.stockUnit || lead != cur.leadTimeDays || safety != cur.safetyDays ||
            tracking != cur.tracking || status != cur.status
        if (!usageChanged && !otherChanged) {
            AuditGuard.unchanged()
            return cur
        }
        jdbc.update(
            """UPDATE product SET name = ?, category_id = ?, stock_unit = ?, lead_time_days = ?, safety_days = ?, usage_override_per_day = ?, tracking = ?,
               status = ?, updated_at = ?, version = version + 1 WHERE id = ?""",
            name, category, unit, lead, safety, usageNew, tracking, status, Timestamp.from(clock.instant()), id,
        )
        if (otherChanged) {
            audit.record(
                userId, AuditAction.PRODUCT_UPDATE, "product", id,
                before = json.writeValueAsString(mapOf("name" to cur.name, "stock_unit" to cur.stockUnit, "status" to cur.status, "lead_time_days" to cur.leadTimeDays, "safety_days" to cur.safetyDays, "tracking" to cur.tracking)),
                after = json.writeValueAsString(mapOf("name" to name, "stock_unit" to unit, "status" to status, "lead_time_days" to lead, "safety_days" to safety, "tracking" to tracking)),
            )
        }
        if (usageChanged) {
            audit.record(
                userId, AuditAction.PRODUCT_USAGE_OVERRIDE, "product", id,
                before = json.writeValueAsString(mapOf("usage_override_per_day" to cur.usageOverridePerDay?.toPlainString())),
                after = json.writeValueAsString(mapOf("usage_override_per_day" to usageNew?.toPlainString())),
            )
        }
        return get(id)
    }

    /** S4 (T23): één product; RLS + expliciete praktijk -> 404 voor een ander (geen bestaan lekken). */
    @TenantTx(readOnly = true)
    fun one(id: UUID): ProductView =
        jdbc.query("$SELECT WHERE p.id = ? AND p.practice_id = ?", { rs, _ -> rs.view() }, id, TenantContext.current()).firstOrNull() ?: throw NotFoundException()

    private fun get(id: UUID): ProductView = jdbc.query("$SELECT WHERE p.id = ?", { rs, _ -> rs.view() }, id).first()

    private fun usage(b: Body): BigDecimal? = b.decimal("usageOverridePerDay")?.also {
        if (it.signum() < 0 || it > MAX_USAGE || it.stripTrailingZeros().scale() > 4) throw badField("Verbruik per dag moet 0 of meer zijn (max 4 decimalen)", "usageOverridePerDay")
    }

    private fun checkCategory(id: UUID) {
        // systeemcategorie of eigen; RLS verbergt die van andere praktijken
        if (jdbc.queryForObject("SELECT count(*) FROM category WHERE id = ?", Long::class.java, id)!! == 0L) {
            throw ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "bedrijfsregel", "Onbekende categorie", "categoryId")
        }
    }

    private fun same(a: BigDecimal?, b: BigDecimal?) = if (a == null || b == null) a == b else a.compareTo(b) == 0

    private fun ResultSet.view() = ProductView(
        getObject("id", UUID::class.java), getString("name"), getObject("category_id", UUID::class.java), getString("category_name"), getString("stock_unit"),
        getInt("lead_time_days").takeUnless { wasNull() }, getInt("safety_days").takeUnless { wasNull() }, getBigDecimal("usage_override_per_day"),
        getBoolean("tracking"), getString("status"), getLong("last_unit_price_cents").takeUnless { wasNull() }, getBigDecimal("on_hand"),
        getBoolean("has_movements"), getInt("version"),
    )
}

@RestController
@RequestMapping("/api/products")
class ProductController(private val products: ProductService) {
    @GetMapping
    fun list(
        @RequestParam(required = false) q: String?,
        @RequestParam(required = false) categoryId: UUID?,
        @RequestParam(defaultValue = "active") status: String,
        @RequestParam(defaultValue = "0") page: Int,
    ): ProductPage = products.list(q, categoryId, status, page)

    @PostMapping
    fun create(@RequestBody body: JsonNode): ResponseEntity<ProductView> =
        ResponseEntity.status(HttpStatus.CREATED).body(products.create(currentSessionUser().userId, body))

    @GetMapping("/{id}")
    fun one(@PathVariable id: UUID): ProductView = products.one(id)

    @PatchMapping("/{id}")
    fun update(@PathVariable id: UUID, @RequestBody body: JsonNode): ProductView = products.update(currentSessionUser().userId, id, body)
}
