// implements: [A30, W13, AS33, N10, S7, T38, AC133, AC134, AC135, AC155] — volledige export (alleen P1): ZIP met één CSV per tabel (machineformaat), originele facturen en manifest, gestreamd; max 1 per 10 min
package nl.voorraad.export

import nl.voorraad.audit.AuditAction
import nl.voorraad.audit.AuditService
import nl.voorraad.auth.currentSessionUser
import nl.voorraad.common.PracticeTime
import nl.voorraad.common.RateLimitedException
import nl.voorraad.storage.FileStore
import nl.voorraad.tenant.TenantContext
import nl.voorraad.tenant.TenantTx
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.responses.ApiResponse
import jakarta.servlet.http.HttpServletResponse
import org.springframework.http.HttpHeaders
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowCallbackHandler
import org.springframework.stereotype.Service
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RestController
import tools.jackson.databind.json.JsonMapper
import java.io.BufferedWriter
import java.io.FilterOutputStream
import java.io.OutputStream
import java.io.OutputStreamWriter
import java.math.BigDecimal
import java.sql.ResultSet
import java.sql.Timestamp
import java.time.Clock
import java.time.Duration
import java.time.ZoneId
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Machineformaat: komma, decimale punt, ISO-datums (tijdstippen in UTC), UTF-8 zonder BOM, RFC 4180-aanhalen. */
object MachineCsv {
    fun cell(v: Any?): String {
        val s = when (v) {
            null -> return ""
            is BigDecimal -> v.toPlainString()
            is Timestamp -> v.toInstant().toString()
            is java.sql.Array -> (v.array as Array<*>).joinToString("|")
            else -> v.toString()
        }
        return if (s.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + s.replace("\"", "\"\"") + "\"" else s
    }
}

/** Welke tabellen in de export staan en met welke rijen; geheimen (wachtwoordhash, TOTP-secret) en auth_token/shedlock nooit (AC134). */
private data class Table(val name: String, val where: String)

private val TABLES = listOf(
    Table("practice", "id = ?"),
    Table("app_user", "practice_id = ?"),
    Table("category", "(practice_id IS NULL OR practice_id = ?)"),
    Table("supplier", "practice_id = ?"),
    Table("product", "practice_id = ?"),
    Table("supplier_article", "practice_id = ?"),
    Table("invoice", "practice_id = ?"),
    Table("invoice_line", "practice_id = ?"),
    Table("stock_count", "practice_id = ?"),
    Table("stock_movement", "practice_id = ?"),
    Table("consumption_estimate", "practice_id = ?"),
    Table("alert", "practice_id = ?"),
    Table("audit_event", "practice_id = ?"),
)
private val SECRET_COLUMNS = setOf("password_hash", "totp_secret_enc")
private val EXTENSION = mapOf("application/pdf" to "pdf", "image/jpeg" to "jpg", "image/png" to "png", "image/heic" to "heic", "application/xml" to "xml")
val FULL_EXPORT_INTERVAL: Duration = Duration.ofMinutes(10)

@Service
class FullExportService(
    private val jdbc: JdbcTemplate,
    private val files: FileStore,
    private val audit: AuditService,
    private val clock: Clock,
    private val json: JsonMapper,
) {
    /** Streamend (rijen per 500 uit de database, één factuurbestand tegelijk in geheugen). */
    private val streaming: JdbcTemplate by lazy { JdbcTemplate(jdbc.dataSource!!).apply { fetchSize = 500 } }

    /**
     * Controleert de limiet, schrijft audit export.full en streamt de ZIP naar [open]() (pas aangeroepen als de export doorgaat).
     * Alles in één transactie: mislukt het schrijven, dan wordt ook de audit teruggedraaid.
     */
    @TenantTx
    fun write(userId: UUID, open: () -> OutputStream) {
        val practice = TenantContext.current()
        jdbc.queryForObject("SELECT 1 FROM pg_advisory_xact_lock(hashtextextended(?, 0))", Int::class.java, "export.full:$practice")
        val now = clock.instant()
        val last = jdbc.queryForObject("SELECT max(at) FROM audit_event WHERE practice_id = ? AND action = 'export.full'", Timestamp::class.java, practice)?.toInstant()
        if (last != null && now.isBefore(last.plus(FULL_EXPORT_INTERVAL))) {
            val wait = Duration.between(now, last.plus(FULL_EXPORT_INTERVAL)).toSeconds().coerceAtLeast(1)
            throw RateLimitedException(wait, "Er is net een volledige export gemaakt; probeer het over 10 minuten opnieuw")
        }
        audit.record(userId, AuditAction.EXPORT_FULL, "export", practice, after = "{\"type\":\"full\"}")
        val zip = ZipOutputStream(open())
        val keepOpen = object : FilterOutputStream(zip) {
            override fun write(b: ByteArray, off: Int, len: Int) = zip.write(b, off, len)
            override fun close() = flush()
        }
        val counts = linkedMapOf<String, Int>()
        for (t in TABLES) {
            zip.putNextEntry(ZipEntry("${t.name}.csv"))
            val w = BufferedWriter(OutputStreamWriter(keepOpen, Charsets.UTF_8))
            var rows = 0
            var columns: List<Int>? = null
            streaming.query("SELECT * FROM ${t.name} WHERE ${t.where} ORDER BY 1", RowCallbackHandler { rs: ResultSet ->
                val cols = columns ?: (1..rs.metaData.columnCount).filter { rs.metaData.getColumnName(it) !in SECRET_COLUMNS }.also { c ->
                    columns = c
                    w.write(c.joinToString(",") { rs.metaData.getColumnName(it) }); w.write("\r\n")
                }
                w.write(cols.joinToString(",") { MachineCsv.cell(rs.getObject(it)) }); w.write("\r\n")
                rows++
            }, practice)
            if (columns == null) header(t.name)?.let { w.write(it); w.write("\r\n") }
            w.flush()
            zip.closeEntry()
            counts[t.name] = rows
        }
        var fileCount = 0
        val missing = mutableListOf<String>()
        streaming.query("SELECT id, file_key, mime FROM invoice WHERE practice_id = ? ORDER BY id", RowCallbackHandler { rs: ResultSet ->
            val id = rs.getObject(1, UUID::class.java)
            val bytes = try { files.get(rs.getString(2)) } catch (e: NoSuchElementException) { missing += id.toString(); return@RowCallbackHandler }
            val entry = ZipEntry("facturen/$id.${EXTENSION[rs.getString(3)] ?: "bin"}").apply {
                method = ZipEntry.STORED; size = bytes.size.toLong(); compressedSize = bytes.size.toLong(); crc = CRC32().also { it.update(bytes) }.value
            }
            zip.putNextEntry(entry); zip.write(bytes); zip.closeEntry()
            fileCount++
        }, practice)
        zip.putNextEntry(ZipEntry("manifest.json"))
        zip.write(
            json.writeValueAsBytes(
                linkedMapOf("practiceId" to practice.toString(), "exportedAt" to now.toString(), "format" to "csv: komma, decimale punt, ISO 8601 (UTC), UTF-8", "tables" to counts, "files" to fileCount, "missingFiles" to missing),
            ),
        )
        zip.closeEntry()
        zip.finish()
        zip.flush()
    }

    /** Kopregel voor een lege tabel (zonder rijen geeft de query geen metadata via de callback). */
    private fun header(table: String): String? = jdbc.query(
        "SELECT column_name FROM information_schema.columns WHERE table_schema = 'public' AND table_name = ? ORDER BY ordinal_position",
        { rs, _ -> rs.getString(1) }, table,
    ).filter { it !in SECRET_COLUMNS }.takeIf { it.isNotEmpty() }?.joinToString(",")

    @TenantTx(readOnly = true)
    fun fileName(): String {
        val zone = ZoneId.of(jdbc.queryForObject("SELECT timezone FROM practice WHERE id = ?", String::class.java, TenantContext.current())!!)
        return "voorraad-export-${PracticeTime.today(clock, zone)}.zip"
    }
}

@RestController
class FullExportController(private val service: FullExportService) {
    @GetMapping("/api/exports/full.zip")
    @Operation(summary = "Volledige export als ZIP (A30, alleen praktijkhouder)", responses = [ApiResponse(responseCode = "200", content = [Content(mediaType = "application/zip")])])
    fun full(response: HttpServletResponse) {
        val user = currentSessionUser()
        val name = service.fileName()
        service.write(user.userId) {
            response.contentType = "application/zip"
            response.setHeader(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"$name\"")
            response.outputStream
        }
    }
}
