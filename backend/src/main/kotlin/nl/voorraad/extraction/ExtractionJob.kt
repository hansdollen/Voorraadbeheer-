// implements: [J2, X2, X7, N3, AC30, AC31, AC32, TH6, T14, PA6, TH17, AC148, AC149, T43] — wachtrij: uploaded -> extracting -> needs_review | extraction_failed
package nl.voorraad.extraction

import nl.voorraad.common.UuidV7
import nl.voorraad.invoice.SumCheck
import nl.voorraad.product.Article
import nl.voorraad.product.LineMatcher
import nl.voorraad.storage.FileStore
import nl.voorraad.tenant.TenantContext
import nl.voorraad.tenant.TenantTx
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.math.BigDecimal
import java.sql.Date
import java.sql.Timestamp
import java.text.Normalizer
import java.time.Clock
import java.time.Duration
import java.util.UUID

/** Poging 1 direct na upload; daarna na 1, 5 en 15 minuten (spec J2: 3 herhalingen met backoff). */
val RETRY_BACKOFF: List<Duration> = listOf(Duration.ofMinutes(1), Duration.ofMinutes(5), Duration.ofMinutes(15))
val MAX_ATTEMPTS = RETRY_BACKOFF.size + 1

/** Een geclaimde factuur blijft zo lang van deze run; crasht de app, dan pakt een volgende run hem daarna op. */
val CLAIM_LEASE: Duration = Duration.ofMinutes(10)
const val MAX_CANDIDATES = 300
const val DUE_BATCH = 20
private const val XML_MIME = "application/xml"

class Claim(val invoiceId: UUID, val attempt: Int, val fileKey: String, val mime: String, val candidates: List<CandidateProduct>)

@Component
class ExtractionJob(
    private val jdbc: JdbcTemplate,
    private val steps: ExtractionSteps,
    private val extractor: InvoiceExtractor,
    private val files: FileStore,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Eén ronde: alle facturen die aan de beurt zijn, elk onder de eigen praktijk. Geeft het aantal verwerkte facturen. */
    fun tick(): Int {
        val due = jdbc.query("SELECT id, practice_id FROM j2_due_invoices(?, ?)", { rs, _ ->
            rs.getObject(1, UUID::class.java) to rs.getObject(2, UUID::class.java)
        }, Timestamp.from(clock.instant()), DUE_BATCH)
        var done = 0
        for ((invoiceId, practiceId) in due) {
            try {
                if (TenantContext.runAs(practiceId) { process(invoiceId) }) done++
            } catch (e: Exception) {
                // blijft 'extracting' met lease; volgende ronde na CLAIM_LEASE opnieuw (telt als poging)
                log.error("extractie factuur {} onverwacht mislukt ({})", invoiceId, e.javaClass.simpleName)
            }
        }
        return done
    }

    private fun process(invoiceId: UUID): Boolean {
        val claim = steps.claim(invoiceId) ?: return false // al door een andere run gepakt of niet meer aan de beurt
        // PA6: e-factuur-XML gaat vóór de AI; los .xml zonder geldige e-factuur faalt, een pdf valt terug op de AI (TH17)
        // X7: opslag niet bereikbaar of bestand (nog) weg = tijdelijk, opnieuw proberen; alleen de inhoud kan een e-factuur definitief afkeuren
        val bytes = try {
            files.get(claim.fileKey)
        } catch (e: Exception) {
            log.warn("factuur {} poging {}: bestand niet beschikbaar ({})", invoiceId, claim.attempt, e.javaClass.simpleName)
            log.info("factuur {} poging {}: {}", invoiceId, claim.attempt, steps.fail(claim, "Bestand of AI-dienst tijdelijk niet beschikbaar", true))
            return true
        }
        val einvoice = try {
            EInvoiceReader.read(bytes, claim.mime)
        } catch (e: Exception) {
            if (claim.mime == XML_MIME) EInvoiceRead.Rejected("E-factuur (XML) kon niet worden gelezen") else EInvoiceRead.None
        }
        when {
            einvoice is EInvoiceRead.Found -> {
                val validated = ExtractionValidator(claim.candidates.map { it.id }.toSet()).validate(einvoice.json)
                log.info("factuur {} poging {}: e-factuur ({}) {}", invoiceId, claim.attempt, einvoice.format, steps.succeed(claim, validated, EINVOICE_MODEL, EINVOICE_FORMAT_VERSION))
                return true
            }
            claim.mime == XML_MIME -> {
                val reason = (einvoice as? EInvoiceRead.Rejected)?.reason ?: "Geen e-factuur (UBL 2.1 of ZUGFeRD/Factur-X)"
                log.info("factuur {} poging {}: {}", invoiceId, claim.attempt, steps.fail(claim, reason, false))
                return true
            }
            einvoice is EInvoiceRead.Rejected -> log.warn("factuur {}: ingesloten e-factuur-XML genegeerd ({}); AI leest de pdf", invoiceId, einvoice.reason)
        }
        val result = try {
            extractor.extract(ExtractionRequest(bytes, claim.mime, claim.candidates))
        } catch (e: Exception) {
            log.warn("factuur {} poging {}: bestand of extractor niet beschikbaar ({})", invoiceId, claim.attempt, e.javaClass.simpleName)
            ExtractionResult.Failed("Bestand of AI-dienst tijdelijk niet beschikbaar", true)
        }
        val outcome = when (result) {
            is ExtractionResult.Failed -> steps.fail(claim, result.reason, result.retryable)
            is ExtractionResult.Ok -> {
                val validated = try {
                    ExtractionValidator(claim.candidates.map { it.id }.toSet()).validate(result.rawJson)
                } catch (_: InvalidExtractionException) {
                    null
                }
                if (validated == null) steps.fail(claim, "Antwoord van het model was ongeldig", true)
                else steps.succeed(claim, validated, result.model, result.promptVersion)
            }
        }
        log.info("factuur {} poging {}: {}", invoiceId, claim.attempt, outcome)
        return true
    }
}

/** Transactionele stappen in een eigen bean (self-invocation-valkuil). */
@Component
class ExtractionSteps(private val jdbc: JdbcTemplate, private val clock: Clock) {

    @TenantTx
    fun claim(invoiceId: UUID): Claim? {
        val now = clock.instant()
        val practiceId = TenantContext.current()
        val row = jdbc.query(
            """
            UPDATE invoice SET status = 'extracting', extraction_attempts = extraction_attempts + 1,
                   next_attempt_at = ?, updated_at = ?, version = version + 1
            WHERE id = (SELECT id FROM invoice WHERE id = ? AND practice_id = ? AND status IN ('uploaded', 'extracting')
                        AND next_attempt_at <= ? FOR UPDATE SKIP LOCKED)
            RETURNING extraction_attempts, file_key, mime
            """.trimIndent(),
            { rs, _ -> Triple(rs.getInt(1), rs.getString(2), rs.getString(3)) },
            Timestamp.from(now.plus(CLAIM_LEASE)), Timestamp.from(now), invoiceId, practiceId, Timestamp.from(now),
        ).firstOrNull() ?: return null
        // TH6: alleen producten van deze praktijk (RLS + expliciet filter), max 300 meest recente
        val candidates = jdbc.query(
            """
            SELECT p.id, p.name,
                   coalesce((SELECT array_agg(DISTINCT a.normalized_description) FROM supplier_article a
                             WHERE a.product_id = p.id AND a.practice_id = p.practice_id), '{}') AS aliases
            FROM product p WHERE p.practice_id = ? AND p.status = 'active'
            ORDER BY p.created_at DESC, p.id LIMIT ?
            """.trimIndent(),
            { rs, _ ->
                @Suppress("UNCHECKED_CAST")
                val aliases = (rs.getArray(3).array as Array<String>).take(5)
                CandidateProduct(rs.getObject(1, UUID::class.java), rs.getString(2), aliases)
            },
            practiceId, MAX_CANDIDATES,
        )
        return Claim(invoiceId, row.first, row.second, row.third, candidates)
    }

    @TenantTx
    fun fail(claim: Claim, reason: String, retryable: Boolean): String {
        if (!stillOurs(claim)) return "verouderd, genegeerd"
        val now = clock.instant()
        val again = retryable && claim.attempt < MAX_ATTEMPTS
        if (again) {
            jdbc.update(
                "UPDATE invoice SET extraction_error = ?, next_attempt_at = ?, updated_at = ?, version = version + 1 WHERE id = ?",
                reason, Timestamp.from(now.plus(RETRY_BACKOFF[claim.attempt - 1])), Timestamp.from(now), claim.invoiceId,
            )
            return "mislukt, opnieuw over ${RETRY_BACKOFF[claim.attempt - 1].toMinutes()} min"
        }
        jdbc.update(
            "UPDATE invoice SET status = 'extraction_failed', extraction_error = ?, next_attempt_at = NULL, updated_at = ?, version = version + 1 WHERE id = ?",
            reason, Timestamp.from(now), claim.invoiceId,
        )
        alert(claim.invoiceId, "extraction_failed")
        return "extraction_failed"
    }

    @TenantTx
    fun succeed(claim: Claim, x: ValidatedExtraction, model: String, promptVersion: String): String {
        if (!stillOurs(claim)) return "verouderd, genegeerd"
        val now = clock.instant()
        val practiceId = TenantContext.current()
        val supplierId = matchSupplier(practiceId, x.supplierName, x.supplierVat)
        val article = { supplier: UUID, sku: String ->
            jdbc.query(
                "SELECT a.product_id, a.units_per_pack FROM supplier_article a JOIN product p ON p.id = a.product_id AND p.status = 'active' " +
                    "WHERE a.practice_id = ? AND a.supplier_id = ? AND a.supplier_sku = ?",
                { rs, _ -> Article(rs.getObject(1, UUID::class.java), rs.getBigDecimal(2)) }, practiceId, supplier, sku,
            ).firstOrNull()
        }
        // regels komen er precies één keer in: alleen de geldige claim (stillOurs) rondt af, daarna is de status needs_review
        for (l in x.lines) {
            // E5: negatief aantal bij creditnota; onleesbaar aantal -> 0, de controleur vult het in (T15)
            val qty = (l.quantity ?: BigDecimal.ZERO).let { if (x.isCreditNote && it.signum() > 0) it.negate() else it }
            val m = LineMatcher.match(l.supplierSku, supplierId, l.productId, l.confidence, article)
            jdbc.update(
                """
                INSERT INTO invoice_line (id, practice_id, invoice_id, line_no, raw_description, supplier_sku, quantity, unit_raw,
                    unit_price_cents, discount_cents, line_total_cents, vat_rate, line_type, product_id, match_status, ai_confidence, units_per_pack)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """.trimIndent(),
                UuidV7.next(now.toEpochMilli()), practiceId, claim.invoiceId, l.lineNo, l.description, l.supplierSku, qty, l.unit,
                l.unitPriceCents, l.discountCents, l.lineTotalCents, l.vatRate, l.lineType,
                m.productId, m.status, m.confidence, m.unitsPerPack,
            )
        }
        val sum = SumCheck.check(x.lines.map { it.lineTotalCents }, x.totalExclCents)
        jdbc.update(
            """
            UPDATE invoice SET status = 'needs_review', supplier_id = ?, invoice_number = ?, invoice_date = ?, is_credit_note = ?,
                   total_excl_cents = ?, vat_cents = ?, total_incl_cents = ?, sum_check = ?, extraction_model = ?, prompt_version = ?,
                   extraction_error = NULL, next_attempt_at = NULL, updated_at = ?, version = version + 1
            WHERE id = ?
            """.trimIndent(),
            supplierId, x.invoiceNumber, x.invoiceDate?.let(Date::valueOf), x.isCreditNote,
            x.totalExclCents, x.vatCents, x.totalInclCents, sum, model.take(100), promptVersion, Timestamp.from(now), claim.invoiceId,
        )
        if (sum == "mismatch") alert(claim.invoiceId, "sum_mismatch")
        return "needs_review (${x.lines.size} regels, som $sum, ${x.warnings.size} waarschuwingen)"
    }

    /** Alleen afronden als niemand anders de factuur intussen heeft opgepakt of veranderd. */
    private fun stillOurs(claim: Claim): Boolean = jdbc.query(
        "SELECT status, extraction_attempts FROM invoice WHERE id = ? FOR UPDATE",
        { rs, _ -> rs.getString(1) == "extracting" && rs.getInt(2) == claim.attempt }, claim.invoiceId,
    ).firstOrNull() == true

    private fun alert(invoiceId: UUID, kind: String) {
        val now = clock.instant()
        jdbc.update(
            "INSERT INTO alert (id, practice_id, invoice_id, kind, status, created_at) VALUES (?, ?, ?, ?, 'open', ?) ON CONFLICT DO NOTHING",
            UuidV7.next(now.toEpochMilli()), TenantContext.current(), invoiceId, kind, Timestamp.from(now),
        )
    }

    /** Btw-nummer eerst, dan naam of alias (genormaliseerd, exact). Meer dan één kandidaat -> geen match (liever leeg dan fout). */
    private fun matchSupplier(practiceId: UUID, name: String?, vat: String?): UUID? {
        if (name == null && vat == null) return null
        data class S(val id: UUID, val names: List<String>, val vat: String?)
        val suppliers = jdbc.query("SELECT id, name, aliases, vat_number FROM supplier WHERE practice_id = ?", { rs, _ ->
            @Suppress("UNCHECKED_CAST")
            val aliases = rs.getArray(3).array as Array<String>
            S(rs.getObject(1, UUID::class.java), (listOf(rs.getString(2)) + aliases).map(::normName), rs.getString(4)?.let(::normVat))
        }, practiceId)
        vat?.let(::normVat)?.takeIf { it.isNotEmpty() }?.let { v -> suppliers.filter { it.vat == v }.singleOrNull()?.let { return it.id } }
        val n = name?.let(::normName)?.takeIf { it.isNotEmpty() } ?: return null
        return suppliers.filter { n in it.names }.singleOrNull()?.id
    }
}

internal fun normName(s: String): String =
    Normalizer.normalize(s, Normalizer.Form.NFKD).replace(Regex("\\p{M}"), "").lowercase()
        .replace(Regex("[^a-z0-9]+"), " ").trim()

internal fun normVat(s: String): String = s.uppercase().replace(Regex("[^A-Z0-9]"), "")

@Component
@EnableScheduling
@ConditionalOnProperty("voorraad.jobs.enabled", havingValue = "true", matchIfMissing = true)
class ExtractionScheduler(private val job: ExtractionJob) {
    @Scheduled(fixedDelayString = "\${voorraad.jobs.extraction-interval:PT15S}", initialDelayString = "PT30S")
    fun run() {
        job.tick()
    }
}
