// implements: [A19, E8, AS11, AC52, T18] — systeemlijst (practice_id null) + eigen categorieën
package nl.voorraad.category

import nl.voorraad.audit.AuditAction
import nl.voorraad.audit.AuditService
import nl.voorraad.auth.currentSessionUser
import nl.voorraad.common.ApiException
import nl.voorraad.common.UuidV7
import nl.voorraad.product.Body
import nl.voorraad.tenant.TenantContext
import nl.voorraad.tenant.TenantTx
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.time.Clock
import java.util.UUID

data class CategoryView(val id: UUID, val name: String, val system: Boolean)

@Service
class CategoryService(private val jdbc: JdbcTemplate, private val audit: AuditService, private val clock: Clock) {
    private val json = JsonMapper.builder().build()

    /** RLS: systeemcategorieën + die van de eigen praktijk. */
    @TenantTx(readOnly = true)
    fun list(): List<CategoryView> = jdbc.query("SELECT id, name, practice_id IS NULL AS system FROM category ORDER BY lower(name), id", { rs, _ ->
        CategoryView(rs.getObject(1, UUID::class.java), rs.getString(2), rs.getBoolean(3))
    })

    @TenantTx
    fun create(userId: UUID, node: JsonNode): CategoryView {
        val name = Body(node, setOf("name")).text("name", 100, required = true)!!
        if (jdbc.queryForObject("SELECT count(*) FROM category WHERE lower(name) = lower(?)", Long::class.java, name)!! > 0) {
            throw ApiException(HttpStatus.CONFLICT, "duplicaat", "Categorie '$name' bestaat al", "name")
        }
        val id = UuidV7.next(clock.millis())
        jdbc.update("INSERT INTO category (id, practice_id, name) VALUES (?, ?, ?)", id, TenantContext.current(), name)
        audit.record(userId, AuditAction.CATEGORY_CREATE, "category", id, after = json.writeValueAsString(mapOf("name" to name)))
        return CategoryView(id, name, false)
    }
}

@RestController
@RequestMapping("/api/categories")
class CategoryController(private val categories: CategoryService) {
    @GetMapping
    fun list(): List<CategoryView> = categories.list()

    @PostMapping
    fun create(@RequestBody body: JsonNode): ResponseEntity<CategoryView> =
        ResponseEntity.status(HttpStatus.CREATED).body(categories.create(currentSessionUser().userId, body))
}
