// implements: [A26, AC67, PA3, E13, T10] — audit lezen voor S7 Activiteit (alleen R1), RLS beperkt tot eigen praktijk
package nl.voorraad.audit

import nl.voorraad.common.ApiException
import nl.voorraad.domain.PracticeRepository
import nl.voorraad.tenant.TenantContext
import nl.voorraad.tenant.TenantTx
import org.springframework.format.annotation.DateTimeFormat
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

data class AuditItem(
    val id: UUID, val at: Instant, val userId: UUID?, val userName: String?, val action: String,
    val entity: String, val entityId: UUID, val before: JsonNode?, val after: JsonNode?,
)

data class AuditPage(val items: List<AuditItem>, val page: Int, val size: Int, val total: Long)

const val AUDIT_PAGE_SIZE = 50
private const val MAX_PAGE = 10_000

private fun bad(field: String, message: String = "Ongeldige waarde") = ApiException(HttpStatus.BAD_REQUEST, "validatie", message, field)

@Service
class AuditReader(private val jdbc: JdbcTemplate, private val practices: PracticeRepository, private val json: JsonMapper) {
    @TenantTx(readOnly = true)
    fun page(page: Int, action: String?, from: LocalDate?, to: LocalDate?): AuditPage {
        if (page !in 0..MAX_PAGE) throw bad("page")
        if (from != null && to != null && to.isBefore(from)) throw bad("to", "Einddatum ligt voor begindatum")
        if (action != null && action.length > 64) throw bad("action")
        val zone = ZoneId.of(practices.findById(TenantContext.current()).orElseThrow().timezone)
        val fromTs = from?.atStartOfDay(zone)?.toInstant()?.let(Timestamp::from)
        val toTs = to?.plusDays(1)?.atStartOfDay(zone)?.toInstant()?.let(Timestamp::from)
        val where = "WHERE (?::text IS NULL OR e.action = ?) AND (?::timestamptz IS NULL OR e.at >= ?) AND (?::timestamptz IS NULL OR e.at < ?)"
        val args = arrayOf<Any?>(action, action, fromTs, fromTs, toTs, toTs)
        val total = jdbc.queryForObject("SELECT count(*) FROM audit_event e $where", Long::class.java, *args)!!
        val items = jdbc.query(
            """SELECT e.id, e.at, e.user_id, u.name, e.action, e.entity, e.entity_id, e.before::text AS b, e.after::text AS a
               FROM audit_event e LEFT JOIN app_user u ON u.id = e.user_id $where
               ORDER BY e.at DESC, e.id DESC LIMIT $AUDIT_PAGE_SIZE OFFSET ?""",
            { rs, _ ->
                AuditItem(
                    rs.getObject("id", UUID::class.java), rs.getTimestamp("at").toInstant(), rs.getObject("user_id", UUID::class.java),
                    rs.getString("name"), rs.getString("action"), rs.getString("entity"), rs.getObject("entity_id", UUID::class.java),
                    rs.getString("b")?.let(json::readTree), rs.getString("a")?.let(json::readTree),
                )
            },
            *args, page.toLong() * AUDIT_PAGE_SIZE,
        )
        return AuditPage(items, page, AUDIT_PAGE_SIZE, total)
    }
}

@RestController
@RequestMapping("/api/audit")
class AuditController(private val reader: AuditReader) {
    @GetMapping
    fun list(
        @RequestParam(defaultValue = "0") page: Int,
        @RequestParam(required = false) action: String?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) from: LocalDate?,
        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) to: LocalDate?,
    ): AuditPage = reader.page(page, action?.takeIf { it.isNotBlank() }, from, to)
}
