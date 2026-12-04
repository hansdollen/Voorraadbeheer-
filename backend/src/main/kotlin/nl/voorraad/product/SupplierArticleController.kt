// implements: [A25, E7, DR8, AC51, T18] — geleerd artikel bijsturen; geldt alleen voor nieuwe ontvangsten (snapshots blijven)
package nl.voorraad.product

import nl.voorraad.audit.AuditAction
import nl.voorraad.audit.AuditGuard
import nl.voorraad.audit.AuditService
import nl.voorraad.auth.currentSessionUser
import nl.voorraad.common.ApiException
import nl.voorraad.common.NotFoundException
import nl.voorraad.tenant.TenantContext
import nl.voorraad.tenant.TenantTx
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.math.BigDecimal
import java.util.UUID

data class SupplierArticleView(
    val id: UUID, val supplierId: UUID, val supplierSku: String?, val normalizedDescription: String, val orderUnit: String,
    val unitsPerPack: BigDecimal, val productId: UUID, val confirmedCount: Int,
)

private const val UPP_MESSAGE = "Aantal per verpakking moet tussen 0 en 10.000 liggen"

@Service
class SupplierArticleService(private val jdbc: JdbcTemplate, private val audit: AuditService) {
    private val json = JsonMapper.builder().build()

    @TenantTx
    fun update(userId: UUID, id: UUID, node: JsonNode): SupplierArticleView {
        val b = Body(node, setOf("unitsPerPack", "productId"))
        val practiceId = TenantContext.current()
        val cur = find(id, lock = true) ?: throw NotFoundException()
        val upp = if (b.has("unitsPerPack")) {
            b.decimal("unitsPerPack", UPP_MESSAGE).also { if (PackConversion.problem(it) != null) throw badField(UPP_MESSAGE, "unitsPerPack") }!!
        } else cur.unitsPerPack
        val product = if (b.has("productId")) b.uuid("productId", required = true)!! else cur.productId
        if (product != cur.productId) {
            // FK negeert RLS: praktijk expliciet controleren (DV23)
            val ok = jdbc.queryForObject("SELECT count(*) FROM product WHERE id = ? AND practice_id = ? AND status = 'active'", Long::class.java, product, practiceId)!! > 0
            if (!ok) throw ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "bedrijfsregel", "Onbekend product", "productId")
        }
        if (upp.compareTo(cur.unitsPerPack) == 0 && product == cur.productId) {
            AuditGuard.unchanged()
            return cur
        }
        jdbc.update("UPDATE supplier_article SET units_per_pack = ?, product_id = ?, version = version + 1 WHERE id = ?", upp, product, id)
        audit.record(
            userId, AuditAction.SUPPLIER_ARTICLE_UPDATE, "supplier_article", id,
            before = json.writeValueAsString(mapOf("units_per_pack" to cur.unitsPerPack.toPlainString(), "product_id" to cur.productId.toString())),
            after = json.writeValueAsString(mapOf("units_per_pack" to upp.toPlainString(), "product_id" to product.toString())),
        )
        return find(id, lock = false)!!
    }

    private fun find(id: UUID, lock: Boolean): SupplierArticleView? = jdbc.query(
        "SELECT * FROM supplier_article WHERE id = ? AND practice_id = ?" + if (lock) " FOR UPDATE" else "",
        { rs, _ ->
            SupplierArticleView(
                rs.getObject("id", UUID::class.java), rs.getObject("supplier_id", UUID::class.java), rs.getString("supplier_sku"),
                rs.getString("normalized_description"), rs.getString("order_unit"), rs.getBigDecimal("units_per_pack"),
                rs.getObject("product_id", UUID::class.java), rs.getInt("confirmed_count"),
            )
        },
        id, TenantContext.current(),
    ).firstOrNull()
}

@RestController
class SupplierArticleController(private val articles: SupplierArticleService) {
    @PatchMapping("/api/supplier-articles/{id}")
    fun update(@PathVariable id: UUID, @RequestBody body: JsonNode): SupplierArticleView = articles.update(currentSessionUser().userId, id, body)
}
