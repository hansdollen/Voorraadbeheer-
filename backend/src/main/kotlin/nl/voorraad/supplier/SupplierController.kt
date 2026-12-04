// implements: [A18, E3, T18] — leveranciers met aliassen (namen zoals op de factuur, voor J2-herkenning)
package nl.voorraad.supplier

import com.fasterxml.jackson.annotation.JsonInclude
import nl.voorraad.audit.AuditAction
import nl.voorraad.audit.AuditGuard
import nl.voorraad.audit.AuditService
import nl.voorraad.auth.currentSessionUser
import nl.voorraad.common.NotFoundException
import nl.voorraad.common.UuidV7
import nl.voorraad.product.Body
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
import org.springframework.web.bind.annotation.RestController
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.sql.ResultSet
import java.sql.Timestamp
import java.time.Clock
import java.util.UUID

@JsonInclude(JsonInclude.Include.NON_NULL)
data class SupplierView(val id: UUID, val name: String, val vatNumber: String?, val aliases: List<String>, val leadTimeDays: Int?)

private val FIELDS = setOf("name", "vatNumber", "aliases", "leadTimeDays")

@Service
class SupplierService(private val jdbc: JdbcTemplate, private val audit: AuditService, private val clock: Clock) {
    private val json = JsonMapper.builder().build()

    @TenantTx(readOnly = true)
    fun list(): List<SupplierView> = jdbc.query("SELECT * FROM supplier WHERE practice_id = ? ORDER BY lower(name), id", { rs, _ -> rs.view() }, TenantContext.current())

    @TenantTx
    fun create(userId: UUID, node: JsonNode): SupplierView {
        val b = Body(node, FIELDS)
        val name = b.text("name", 200, required = true)!!
        val vat = b.text("vatNumber", 30)
        val aliases = b.strings("aliases", 20, 200) ?: emptyList()
        val lead = b.int("leadTimeDays", 0..60)
        val id = UuidV7.next(clock.millis())
        jdbc.update(
            "INSERT INTO supplier (id, practice_id, name, vat_number, aliases, lead_time_days, created_at) VALUES (?, ?, ?, ?, ?, ?, ?)",
            id, TenantContext.current(), name, vat, aliases.toTypedArray(), lead, Timestamp.from(clock.instant()),
        )
        audit.record(userId, AuditAction.SUPPLIER_CREATE, "supplier", id, after = json.writeValueAsString(mapOf("name" to name, "aliases" to aliases)))
        return get(id)!!
    }

    @TenantTx
    fun update(userId: UUID, id: UUID, node: JsonNode): SupplierView {
        val b = Body(node, FIELDS)
        val cur = jdbc.query("SELECT * FROM supplier WHERE id = ? AND practice_id = ? FOR UPDATE", { rs, _ -> rs.view() }, id, TenantContext.current()).firstOrNull()
            ?: throw NotFoundException()
        val next = SupplierView(
            id,
            if (b.has("name")) b.text("name", 200, required = true)!! else cur.name,
            if (b.has("vatNumber")) b.text("vatNumber", 30) else cur.vatNumber,
            if (b.has("aliases")) b.strings("aliases", 20, 200)!! else cur.aliases,
            if (b.has("leadTimeDays")) b.int("leadTimeDays", 0..60) else cur.leadTimeDays,
        )
        if (next == cur) {
            AuditGuard.unchanged()
            return cur
        }
        jdbc.update(
            "UPDATE supplier SET name = ?, vat_number = ?, aliases = ?, lead_time_days = ? WHERE id = ?",
            next.name, next.vatNumber, next.aliases.toTypedArray(), next.leadTimeDays, id,
        )
        audit.record(userId, AuditAction.SUPPLIER_UPDATE, "supplier", id, before = json.writeValueAsString(cur), after = json.writeValueAsString(next))
        return get(id)!!
    }

    private fun get(id: UUID) = jdbc.query("SELECT * FROM supplier WHERE id = ?", { rs, _ -> rs.view() }, id).firstOrNull()

    private fun ResultSet.view(): SupplierView {
        @Suppress("UNCHECKED_CAST")
        val aliases = (getArray("aliases").array as Array<String>).toList()
        return SupplierView(getObject("id", UUID::class.java), getString("name"), getString("vat_number"), aliases, getInt("lead_time_days").takeUnless { wasNull() })
    }
}

@RestController
@RequestMapping("/api/suppliers")
class SupplierController(private val suppliers: SupplierService) {
    @GetMapping
    fun list(): List<SupplierView> = suppliers.list()

    @PostMapping
    fun create(@RequestBody body: JsonNode): ResponseEntity<SupplierView> =
        ResponseEntity.status(HttpStatus.CREATED).body(suppliers.create(currentSessionUser().userId, body))

    @PatchMapping("/{id}")
    fun update(@PathVariable id: UUID, @RequestBody body: JsonNode): SupplierView = suppliers.update(currentSessionUser().userId, id, body)
}
