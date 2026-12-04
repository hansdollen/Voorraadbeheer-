// implements: [A1, DR5, X1, TH15, AC23, AC24, T11] — upload: valideren, limieten per praktijk, duplicaat, opslaan, audit
package nl.voorraad.invoice

import nl.voorraad.audit.AuditAction
import nl.voorraad.audit.AuditService
import nl.voorraad.common.ConflictException
import nl.voorraad.common.RateLimitedException
import nl.voorraad.domain.Invoice
import nl.voorraad.domain.InvoiceRepository
import nl.voorraad.domain.PracticeRepository
import nl.voorraad.mail.Mail
import nl.voorraad.mail.MailPort
import nl.voorraad.storage.FileStore
import nl.voorraad.tenant.TenantContext
import nl.voorraad.tenant.TenantTx
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionSynchronization
import org.springframework.transaction.support.TransactionSynchronizationManager
import java.security.MessageDigest
import java.sql.Timestamp
import java.time.Clock
import java.time.Duration
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.HexFormat
import java.util.UUID

data class UploadResult(val id: UUID, val status: String)

const val UPLOADS_PER_HOUR = 60
const val MONTHLY_SOFT_CAP = 500

@Service
class UploadService(private val writer: UploadWriter) {
    /** Validatie buiten de transactie (CPU-werk, geen lock nodig). */
    fun upload(userId: UUID, bytes: ByteArray): UploadResult {
        val mime = FileValidation.check(bytes)
        val sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
        return writer.store(userId, bytes, mime, sha)
    }
}

/** Eigen bean voor de transactie (self-invocation-trap). */
@Service
class UploadWriter(
    private val jdbc: JdbcTemplate,
    private val invoices: InvoiceRepository,
    private val practices: PracticeRepository,
    private val files: FileStore,
    private val audit: AuditService,
    private val mail: MailPort,
    private val clock: Clock,
    @Value("\${voorraad.extraction.model:claude-opus-5-5}") private val model: String,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val dutchDate = DateTimeFormatter.ofPattern("d-M-yyyy")

    @TenantTx
    fun store(userId: UUID, bytes: ByteArray, mime: String, sha: String): UploadResult {
        val practiceId = TenantContext.current()
        // Uploads per praktijk na elkaar: tellingen en duplicaatcheck kloppen ook bij gelijktijdige uploads.
        jdbc.queryForObject("SELECT id FROM practice WHERE id = ? FOR UPDATE", UUID::class.java, practiceId)
        val zone = ZoneId.of(practices.findById(practiceId).orElseThrow().timezone)
        val now = clock.instant()

        val hourAgo = Timestamp.from(now.minus(Duration.ofHours(1)))
        val (inHour, oldest) = jdbc.queryForObject(
            "SELECT count(*), min(created_at) FROM invoice WHERE created_at > ?",
            { rs, _ -> rs.getLong(1) to rs.getTimestamp(2)?.toInstant() }, hourAgo,
        )
        if (inHour >= UPLOADS_PER_HOUR) {
            val retry = Duration.between(now, oldest!!.plus(Duration.ofHours(1))).seconds.coerceAtLeast(1)
            throw RateLimitedException(retry)
        }

        jdbc.query("SELECT id, created_at FROM invoice WHERE file_sha256 = ? AND status <> 'reversed'", { rs, _ ->
            rs.getObject(1, UUID::class.java) to rs.getTimestamp(2).toInstant()
        }, sha).firstOrNull()?.let { (id, at) ->
            throw ConflictException("Deze factuur is al geüpload op ${dutchDate.format(at.atZone(zone))}", "/api/invoices/$id")
        }

        val key = UUID.randomUUID().toString()
        files.put(key, bytes, mime)
        TransactionSynchronizationManager.registerSynchronization(object : TransactionSynchronization {
            override fun afterCompletion(status: Int) {
                if (status != TransactionSynchronization.STATUS_COMMITTED) runCatching { files.delete(key) }
            }
        })
        val invoice = invoices.save(
            Invoice(
                practiceId = practiceId, fileKey = key, fileSha256 = sha, mime = mime, status = "uploaded", uploadedBy = userId,
                extractionModel = model, nextAttemptAt = now, createdAt = now, updatedAt = now,
            ),
        )
        invoices.flush()
        audit.record(userId, AuditAction.INVOICE_UPLOAD, "invoice", invoice.id, after = """{"mime":"$mime","sha256":"$sha"}""")

        val monthStart = Timestamp.from(LocalDate.ofInstant(now, zone).withDayOfMonth(1).atStartOfDay(zone).toInstant())
        val inMonth = jdbc.queryForObject("SELECT count(*) FROM invoice WHERE created_at >= ?", Long::class.java, monthStart)!!
        if (inMonth == MONTHLY_SOFT_CAP.toLong()) notifyOwners()
        return UploadResult(invoice.id, invoice.status)
    }

    /** TH15 soft cap: upload gaat door, praktijkhouders krijgen na commit een melding. */
    private fun notifyOwners() {
        val owners = jdbc.queryForList("SELECT email FROM app_user WHERE role = 'R1' AND status = 'active'", String::class.java).filterNotNull()
        log.warn("upload soft cap bereikt: {} uploads deze maand", MONTHLY_SOFT_CAP)
        TransactionSynchronizationManager.registerSynchronization(object : TransactionSynchronization {
            override fun afterCommit() {
                owners.forEach {
                    mail.send(Mail(it, "Veel facturen geüpload deze maand", "Deze maand zijn er $MONTHLY_SOFT_CAP facturen geüpload. Uploaden blijft mogelijk; controleer of dit klopt (kosten van automatisch uitlezen)."))
                }
            }
        })
    }
}
