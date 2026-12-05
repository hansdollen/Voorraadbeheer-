// implements: [A10, A24, DR9, AS28, W9, AC90-AC94, T30] — producten samenvoegen: preview met token, daarna één transactie
package nl.voorraad.product

import com.fasterxml.jackson.annotation.JsonInclude
import nl.voorraad.audit.AuditAction
import nl.voorraad.audit.AuditService
import nl.voorraad.auth.SecretCrypto
import nl.voorraad.auth.currentSessionUser
import nl.voorraad.common.ApiException
import nl.voorraad.common.NotFoundException
import nl.voorraad.common.PracticeTime
import nl.voorraad.common.UuidV7
import nl.voorraad.stock.EstimateService
import nl.voorraad.tenant.TenantContext
import nl.voorraad.tenant.TenantTx
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RestController
import tools.jackson.databind.json.JsonMapper
import java.math.BigDecimal
import java.sql.Date
import java.sql.Timestamp
import java.time.Clock
import java.time.Duration
import java.time.ZoneId
import java.util.Base64
import java.util.UUID

data class MergeRequest(val intoProductId: UUID? = null, val factor: BigDecimal? = null, val previewToken: String? = null)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class MergePreview(
    val intoProductId: UUID, val factor: BigDecimal, val expectedBefore: BigDecimal, val expectedSource: BigDecimal, val expectedAfter: BigDecimal,
    val articlesMoving: Int, val alertsClosing: Int, val newUsagePerDay: BigDecimal?, val warning: String?, val previewToken: String, val expiresAt: String,
)

data class MergeResult(val productId: UUID, val expectedBefore: BigDecimal, val startpoint: BigDecimal, val articlesMoved: Int, val alertsResolved: Int, val status: String)

private val TOKEN_TTL = Duration.ofMinutes(10)
private const val SELF_MSG = "Kan niet samenvoegen met zichzelf of met een samengevoegd product"
private const val STALE_MSG = "Preview verlopen of gegevens gewijzigd — bekijk de preview opnieuw"
private val OPEN_ALERTS = "('open', 'acknowledged', 'snoozed')"

@Service
class MergeService(
    private val jdbc: JdbcTemplate, private val audit: AuditService, private val estimate: EstimateService, private val crypto: SecretCrypto, private val clock: Clock,
) {
    private val json = JsonMapper.builder().build()

    private class Row(val id: UUID, val status: String, val unit: String, val version: Int)

    private fun lock(practiceId: UUID, a: UUID, b: UUID): Pair<Row, Row> {
        val rows = jdbc.query(
            "SELECT id, status, stock_unit, version FROM product WHERE id IN (?, ?) AND practice_id = ? ORDER BY id FOR UPDATE",
            { rs, _ -> Row(rs.getObject(1, UUID::class.java), rs.getString(2), rs.getString(3), rs.getInt(4)) }, a, b, practiceId,
        ).associateBy { it.id }
        return (rows[a] ?: throw NotFoundException()) to (rows[b] ?: throw NotFoundException())
    }

    private fun check(into: UUID?, source: UUID, factor: BigDecimal?, a: Row?, b: Row?) {
        MergeMath.checkFactor(factor ?: throw ApiException(HttpStatus.BAD_REQUEST, "validatie", "Factor is verplicht", "factor"))?.let { throw ApiException(HttpStatus.BAD_REQUEST, "validatie", it, "factor") }
        if (into == null) throw ApiException(HttpStatus.BAD_REQUEST, "validatie", "Doelproduct is verplicht", "intoProductId")
        if (into == source || a!!.status == "merged" || b!!.status == "merged") throw ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "bedrijfsregel", SELF_MSG)
        if (a.status != "active") throw ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "bedrijfsregel", "Activeer het doelproduct eerst")
    }

    /** Verandert er iets aan de betrokken gegevens, dan verandert dit vingerafdruk-tekstje en is de preview ongeldig. */
    private fun fingerprint(practiceId: UUID, a: UUID, b: UUID): String = jdbc.queryForObject(
        """SELECT md5(concat_ws('|',
             (SELECT version::text || status FROM product WHERE id = ?), (SELECT version::text || status FROM product WHERE id = ?),
             (SELECT count(*)::text || coalesce(max(created_at)::text, '') FROM stock_movement WHERE product_id IN (?, ?)),
             (SELECT count(*)::text || '/' || count(voided_at)::text FROM stock_count WHERE product_id IN (?, ?)),
             (SELECT count(*)::text || coalesce(sum(version), 0)::text FROM supplier_article WHERE product_id = ?),
             (SELECT count(*)::text FROM invoice_line WHERE product_id = ?),
             (SELECT count(*)::text FROM alert WHERE product_id = ? AND status IN $OPEN_ALERTS),
             (SELECT count(*)::text FROM product WHERE merged_into = ?)))""",
        String::class.java, a, b, a, b, a, b, b, b, b, b,
    )!!

    private fun zone(practiceId: UUID) = ZoneId.of(jdbc.queryForObject("SELECT timezone FROM practice WHERE id = ?", String::class.java, practiceId)!!)

    @TenantTx(readOnly = true)
    fun preview(sourceId: UUID, req: MergeRequest): MergePreview {
        val practiceId = TenantContext.current()
        val factor = req.factor
        // ontbrekend of vreemd product is 404, ook voor een ongeldige factor? nee: eerst de factor (400), dan bestaan (404), dan regels (422)
        MergeMath.checkFactor(factor ?: throw ApiException(HttpStatus.BAD_REQUEST, "validatie", "Factor is verplicht", "factor"))?.let { throw ApiException(HttpStatus.BAD_REQUEST, "validatie", it, "factor") }
        val into = req.intoProductId ?: throw ApiException(HttpStatus.BAD_REQUEST, "validatie", "Doelproduct is verplicht", "intoProductId")
        val (a, b) = if (into == sourceId) (lockless(practiceId, into) to lockless(practiceId, into)) else (lockless(practiceId, into) to lockless(practiceId, sourceId))
        check(into, sourceId, factor, a, b)
        val today = PracticeTime.today(clock, zone(practiceId))
        val expA = estimate.expectedOn(into, today); val expB = estimate.expectedOn(sourceId, today)
        val moving = jdbc.queryForObject("SELECT count(*) FROM supplier_article WHERE product_id = ? AND practice_id = ?", Int::class.java, sourceId, practiceId)!!
        val closing = jdbc.queryForObject("SELECT count(*) FROM alert WHERE product_id = ? AND practice_id = ? AND status IN $OPEN_ALERTS", Int::class.java, sourceId, practiceId)!!
        val warning = if (factor.compareTo(BigDecimal.ONE) == 0 && !a.unit.trim().equals(b.unit.trim(), ignoreCase = true))
            "De eenheid van het te verdwijnen product ('${b.unit}') verschilt van die van het doelproduct ('${a.unit}'), maar de factor is 1 — controleer dat" else null
        val expires = clock.instant().plus(TOKEN_TTL)
        val payload = json.writeValueAsString(
            mapOf("p" to practiceId.toString(), "a" to into.toString(), "b" to sourceId.toString(), "f" to factor.stripTrailingZeros().toPlainString(), "fp" to fingerprint(practiceId, into, sourceId), "exp" to expires.toEpochMilli()),
        )
        val token = Base64.getUrlEncoder().withoutPadding().encodeToString(crypto.encrypt(payload.toByteArray()))
        return MergePreview(into, factor, expA, expB, MergeMath.startpoint(expA, expB, factor), moving, closing, estimate.usageAfterMerge(into, sourceId, factor), warning, token, expires.toString())
    }

    private fun lockless(practiceId: UUID, id: UUID): Row =
        jdbc.query("SELECT id, status, stock_unit, version FROM product WHERE id = ? AND practice_id = ?", { rs, _ -> Row(rs.getObject(1, UUID::class.java), rs.getString(2), rs.getString(3), rs.getInt(4)) }, id, practiceId).firstOrNull()
            ?: throw NotFoundException()

    private fun validToken(token: String, practiceId: UUID, a: UUID, b: UUID, factor: BigDecimal) {
        val node = try {
            json.readTree(crypto.decrypt(Base64.getUrlDecoder().decode(token)))
        } catch (e: Exception) {
            throw ApiException(HttpStatus.CONFLICT, "verouderd", STALE_MSG)
        }
        val ok = node.path("p").asString() == practiceId.toString() && node.path("a").asString() == a.toString() && node.path("b").asString() == b.toString() &&
            BigDecimal(node.path("f").asString("x0")).compareTo(factor) == 0 && node.path("exp").asLong() >= clock.millis() && node.path("fp").asString() == fingerprint(practiceId, a, b)
        if (!ok) throw ApiException(HttpStatus.CONFLICT, "verouderd", STALE_MSG)
    }

    @TenantTx
    fun merge(userId: UUID, sourceId: UUID, req: MergeRequest): MergeResult {
        val practiceId = TenantContext.current()
        val factor = req.factor
        MergeMath.checkFactor(factor ?: throw ApiException(HttpStatus.BAD_REQUEST, "validatie", "Factor is verplicht", "factor"))?.let { throw ApiException(HttpStatus.BAD_REQUEST, "validatie", it, "factor") }
        val into = req.intoProductId ?: throw ApiException(HttpStatus.BAD_REQUEST, "validatie", "Doelproduct is verplicht", "intoProductId")
        val token = req.previewToken ?: throw ApiException(HttpStatus.BAD_REQUEST, "validatie", "Preview-token is verplicht", "previewToken")
        if (into == sourceId) throw ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "bedrijfsregel", SELF_MSG)
        val (a, b) = lock(practiceId, into, sourceId)
        check(into, sourceId, factor, a, b)
        validToken(token, practiceId, into, sourceId, factor)

        val now = clock.instant()
        val today = PracticeTime.today(clock, zone(practiceId))
        val expA = estimate.expectedOn(into, today); val expB = estimate.expectedOn(sourceId, today)
        val start = MergeMath.startpoint(expA, expB, factor)

        // alles-of-niets: eerst controleren, dan schrijven
        val articles = jdbc.query("SELECT id, units_per_pack FROM supplier_article WHERE product_id = ? AND practice_id = ? ORDER BY id", { rs, _ -> rs.getObject(1, UUID::class.java) to rs.getBigDecimal(2) }, sourceId, practiceId)
        if (articles.any { !MergeMath.articleUnitsValid(MergeMath.articleUnits(it.second, factor)) }) {
            throw ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "bedrijfsregel", "Aantal per verpakking van een artikel wordt na omrekenen ongeldig (meer dan 10.000 of 0) — pas het artikel eerst aan")
        }
        val children = jdbc.query("SELECT id, merge_factor FROM product WHERE merged_into = ? AND practice_id = ?", { rs, _ -> rs.getObject(1, UUID::class.java) to rs.getBigDecimal(2) }, sourceId, practiceId)
        if (children.any { MergeMath.chainFactor(it.second, factor).let { f -> f.signum() <= 0 || f >= BigDecimal("1000000") } }) {
            throw ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "bedrijfsregel", "De factor van een eerder samengevoegd product wordt ongeldig — kies een kleinere factor")
        }
        articles.forEach { (id, upp) ->
            jdbc.update("UPDATE supplier_article SET product_id = ?, units_per_pack = ?, version = version + 1 WHERE id = ?", into, MergeMath.articleUnits(upp, factor), id)
        }
        children.forEach { (id, f) -> jdbc.update("UPDATE product SET merged_into = ?, merge_factor = ?, updated_at = ?, version = version + 1 WHERE id = ?", into, MergeMath.chainFactor(f, factor), Timestamp.from(now), id) }
        jdbc.update(
            "UPDATE product SET status = 'merged', merged_into = ?, merge_factor = ?, merged_at = ?, updated_at = ?, version = version + 1 WHERE id = ?",
            into, factor, Date.valueOf(today), Timestamp.from(now), sourceId,
        )
        jdbc.update(
            "INSERT INTO stock_count (id, practice_id, product_id, kind, counted_qty, counted_on, user_id, expected_qty_at_count, created_at) VALUES (?, ?, ?, 'merge', ?, ?, ?, ?, ?)",
            UuidV7.next(now.toEpochMilli()), practiceId, into, start, Date.valueOf(today), userId, expA, Timestamp.from(now),
        )
        val resolved = jdbc.update("UPDATE alert SET status = 'resolved', resolved_at = ? WHERE product_id = ? AND practice_id = ? AND status IN $OPEN_ALERTS", Timestamp.from(now), sourceId, practiceId)
        // regels in een nog niet geboekte review volgen het product; omrekenen naar eenheden van A (leeg of ongeldig -> weer invullen)
        jdbc.update(
            """UPDATE invoice_line l SET product_id = ?, units_per_pack = CASE WHEN l.units_per_pack IS NULL THEN NULL
                   WHEN round(l.units_per_pack * ?, 6) BETWEEN 0.000001 AND 10000 THEN round(l.units_per_pack * ?, 6) ELSE NULL END
               FROM invoice i WHERE i.id = l.invoice_id AND i.status = 'needs_review' AND l.product_id = ? AND l.practice_id = ?""",
            into, factor, factor, sourceId, practiceId,
        )
        audit.record(
            userId, AuditAction.PRODUCT_MERGE, "product", sourceId,
            before = json.writeValueAsString(mapOf("expectedA" to expA.toPlainString(), "expectedB" to expB.toPlainString())),
            after = json.writeValueAsString(
                mapOf("intoProductId" to into.toString(), "factor" to factor.toPlainString(), "startpoint" to start.toPlainString(), "articlesMoved" to articles.map { it.first.toString() }, "alertsResolved" to resolved),
            ),
        )
        estimate.recompute(listOf(into, sourceId))
        return MergeResult(into, expA, start, articles.size, resolved, "merged")
    }
}

@RestController
class MergeController(private val service: MergeService) {
    @PostMapping("/api/products/{id}/merge-preview")
    fun preview(@PathVariable id: UUID, @RequestBody req: MergeRequest): MergePreview = service.preview(id, req)

    @PostMapping("/api/products/{id}/merge")
    fun merge(@PathVariable id: UUID, @RequestBody req: MergeRequest): MergeResult = service.merge(currentSessionUser().userId, id, req)
}
