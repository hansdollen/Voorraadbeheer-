// implements: [A28, W11, E9, E10, AS31, AS37, PA4, AC143-AC146, T41] — beginvoorraad/tellingen importeren uit CSV: voorbeeld (dry-run) met token, daarna alles-of-niets
package nl.voorraad.stock

import com.fasterxml.jackson.annotation.JsonInclude
import nl.voorraad.audit.AuditAction
import nl.voorraad.audit.AuditGuard
import nl.voorraad.audit.AuditService
import nl.voorraad.auth.SecretCrypto
import nl.voorraad.auth.currentSessionUser
import nl.voorraad.common.ApiException
import nl.voorraad.common.PracticeTime
import nl.voorraad.tenant.TenantContext
import nl.voorraad.tenant.TenantTx
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.multipart.MultipartFile
import tools.jackson.databind.json.JsonMapper
import java.math.BigDecimal
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.security.MessageDigest
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.format.ResolverStyle
import java.util.Base64
import java.util.HexFormat
import java.util.UUID

@JsonInclude(JsonInclude.Include.NON_NULL)
data class ImportLine(
    val line: Int, val productId: UUID?, val productName: String?, val foundVia: String?, val qty: BigDecimal?, val countedOn: LocalDate?,
    val expectedNow: BigDecimal?, val lastCountOn: LocalDate?, val warning: String?, val error: String?,
)

@JsonInclude(JsonInclude.Include.NON_NULL)
data class ImportPreview(val lines: List<ImportLine>, val valid: Boolean, val importToken: String?)

data class ImportResult(val imported: Int)

const val IMPORT_MAX_BYTES = 1024 * 1024
const val IMPORT_MAX_LINES = 1000
private val TOKEN_TTL: Duration = Duration.ofMinutes(10)
private val IMPORT_MAX_QTY = BigDecimal("999999999.999")
private val NUMBER = Regex("^-?\\d+([.,]\\d+)?$")
private val DMY = DateTimeFormatter.ofPattern("d-M-uuuu").withResolverStyle(ResolverStyle.STRICT)
private val YMD = DateTimeFormatter.ofPattern("uuuu-M-d").withResolverStyle(ResolverStyle.STRICT)
private val SHOW = DateTimeFormatter.ofPattern("dd-MM-yyyy")

private fun badRequest(m: String) = ApiException(HttpStatus.BAD_REQUEST, "validatie", m, "file")
private fun expired() = ApiException(HttpStatus.CONFLICT, "voorbeeld_verlopen", "Het voorbeeld is verlopen of het bestand is gewijzigd; controleer opnieuw")

/** Ruwe CSV-regel na het lezen: identificatie (sku of naam), aantal en datum als tekst. */
internal data class RawLine(val n: Int, val id: String, val qty: String, val date: String)

/** AS37: ; of , als scheiding, aanhalingstekens volgens RFC 4180, BOM weg, UTF-8 met terugval naar Windows-1252 (Excel NL). */
internal object CountCsv {
    fun decode(bytes: ByteArray): String {
        val text = try {
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) {
            String(bytes, Charset.forName("windows-1252"))
        }
        return text.removePrefix("\uFEFF")
    }

    fun split(line: String, sep: Char): List<String> {
        val out = mutableListOf<String>()
        val cell = StringBuilder()
        var quoted = false
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            when {
                quoted && ch == '"' && i + 1 < line.length && line[i + 1] == '"' -> { cell.append('"'); i++ }
                ch == '"' && (quoted || cell.isBlank()) -> { if (!quoted) cell.setLength(0); quoted = !quoted }
                ch == sep && !quoted -> { out += cell.toString(); cell.setLength(0) }
                else -> cell.append(ch)
            }
            i++
        }
        out += cell.toString()
        return out
    }

    fun parse(bytes: ByteArray): List<RawLine> {
        if (bytes.size > IMPORT_MAX_BYTES) throw badRequest("Bestand te groot of meer dan 1.000 regels")
        val all = decode(bytes).split("\r\n", "\n", "\r").filter { it.isNotBlank() }
        if (all.isEmpty()) throw badRequest("Het bestand is leeg")
        val header = all.first()
        val sep = if (header.contains(';')) ';' else ','
        val cols = split(header, sep).map { it.trim().lowercase() }
        val idCol = cols.indexOfFirst { it == "product" || it == "sku" }
        val qtyCol = cols.indexOf("aantal")
        val dateCol = cols.indexOf("datum")
        if (idCol < 0 || qtyCol < 0) throw badRequest("Kopregel moet de kolommen product (of sku) en aantal bevatten, en eventueel datum")
        val data = all.drop(1)
        if (data.isEmpty()) throw badRequest("Het bestand bevat geen regels onder de kopregel")
        if (data.size > IMPORT_MAX_LINES) throw badRequest("Bestand te groot of meer dan 1.000 regels")
        return data.mapIndexed { i, l ->
            val c = split(l, sep)
            RawLine(i + 1, c.getOrElse(idCol) { "" }.trim(), c.getOrElse(qtyCol) { "" }.trim(), if (dateCol >= 0) c.getOrElse(dateCol) { "" }.trim() else "")
        }
    }
}

@Service
class StockImportService(
    private val jdbc: JdbcTemplate, private val stock: StockService, private val estimate: EstimateService, private val audit: AuditService,
    private val crypto: SecretCrypto, private val clock: Clock,
) {
    private val json = JsonMapper.builder().build()

    private class Product(val id: UUID, val name: String)

    /** A28 met dry_run: per regel product, aantal, datum, verwacht nu, laatste telling en fout of waarschuwing; token alleen als alles geldig is. */
    @TenantTx
    fun preview(userId: UUID, bytes: ByteArray): ImportPreview {
        val lines = validate(TenantContext.current(), CountCsv.parse(bytes))
        val valid = lines.all { it.error == null }
        AuditGuard.unchanged()
        return ImportPreview(lines, valid, if (valid) token(TenantContext.current(), userId, bytes) else null)
    }

    /** A28 zonder dry_run: token verplicht en passend bij gebruiker, praktijk en bestand; opnieuw controleren onder slot; alles of niets. */
    @TenantTx
    fun import(userId: UUID, bytes: ByteArray, token: String?): ImportResult {
        if (token.isNullOrBlank()) throw ApiException(HttpStatus.BAD_REQUEST, "validatie", "Controleer het bestand eerst (voorbeeld)", "import_token")
        val practiceId = TenantContext.current()
        checkToken(token, practiceId, userId, bytes)
        // eenmalig token: gelijktijdige pogingen met hetzelfde token wachten op elkaar; een al gebruikt token = 409 (zoals verlopen)
        val tokenId = sha256(token.toByteArray()).take(32)
        jdbc.query("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", { _, _ -> 1 }, "import-token:$tokenId")
        val used = jdbc.queryForObject(
            "SELECT count(*) FROM audit_event WHERE practice_id = ? AND action = ? AND after ->> 'token' = ?", Int::class.java,
            practiceId, AuditAction.STOCK_COUNT_IMPORT.code, tokenId,
        )!!
        if (used > 0) throw expired()
        val raw = CountCsv.parse(bytes)
        // vaste volgorde van sloten voorkomt deadlocks met gelijktijdige tellingen
        validate(practiceId, raw).mapNotNull { it.productId }.distinct().sorted().forEach {
            jdbc.query("SELECT 1 FROM product WHERE id = ? AND practice_id = ? FOR UPDATE", { _, _ -> 1 }, it, practiceId)
        }
        val lines = validate(practiceId, raw)
        lines.firstOrNull { it.error != null }?.let {
            val msg = if (it.error!!.startsWith("Regel ")) it.error else "Regel ${it.line}: ${it.error}"
            throw ApiException(HttpStatus.UNPROCESSABLE_CONTENT, "bedrijfsregel", msg)
        }
        lines.forEach { stock.insertCount(practiceId, userId, it.productId!!, it.qty!!, it.countedOn!!, "import") }
        audit.record(
            userId, AuditAction.STOCK_COUNT_IMPORT, "stock_count", practiceId,
            after = json.writeValueAsString(mapOf("lines" to lines.size, "sha256" to sha256(bytes).take(16), "token" to tokenId, "products" to lines.map { it.productId.toString() })),
        )
        estimate.recompute(lines.map { it.productId!! })
        return ImportResult(lines.size)
    }

    private fun validate(practiceId: UUID, raw: List<RawLine>): List<ImportLine> {
        val zone = ZoneId.of(jdbc.queryForObject("SELECT timezone FROM practice WHERE id = ?", String::class.java, practiceId)!!)
        val today = PracticeTime.today(clock, zone)
        val products = jdbc.query("SELECT id, name FROM product WHERE practice_id = ? AND status = 'active'", { rs, _ -> Product(rs.getObject(1, UUID::class.java), rs.getString(2)) }, practiceId)
        val byId = products.associateBy { it.id }
        val byName = products.groupBy { it.name.trim().lowercase() }
        val bySku = jdbc.query(
            "SELECT lower(btrim(sa.supplier_sku)), sa.product_id FROM supplier_article sa JOIN product p ON p.id = sa.product_id AND p.practice_id = sa.practice_id " +
                "WHERE sa.practice_id = ? AND p.status = 'active' AND sa.supplier_sku IS NOT NULL",
            { rs, _ -> rs.getString(1) to rs.getObject(2, UUID::class.java) }, practiceId,
        ).groupBy({ it.first }, { it.second }).mapValues { it.value.toSet() }
        val lastCount = jdbc.query(
            "SELECT product_id, max(counted_on) FROM stock_count WHERE practice_id = ? AND voided_at IS NULL GROUP BY product_id",
            { rs, _ -> rs.getObject(1, UUID::class.java) to rs.getDate(2).toLocalDate() }, practiceId,
        ).toMap()
        val expected = jdbc.query(
            "SELECT product_id, expected_qty FROM consumption_estimate WHERE practice_id = ?", { rs, _ -> rs.getObject(1, UUID::class.java) to rs.getBigDecimal(2) }, practiceId,
        ).toMap()
        val firstLine = mutableMapOf<UUID, Int>()
        return raw.map { r ->
            var error: String? = null
            fun fail(m: String) { if (error == null) error = m }
            val key = r.id.lowercase()
            val skuHits = bySku[key].orEmpty()
            val (product, via) = when {
                key.isEmpty() -> null to null
                skuHits.size > 1 -> { fail("sku dubbelzinnig, gebruik productnaam"); null to null }
                skuHits.size == 1 -> byId[skuHits.first()] to "sku"
                byName[key].orEmpty().size > 1 -> { fail("naam dubbelzinnig, gebruik sku"); null to null }
                else -> byName[key]?.single() to "naam"
            }
            if (product == null) fail(if (key.isEmpty()) "Vul product of sku in" else "product niet gevonden")
            product?.let { p -> firstLine[p.id]?.let { fail("Regel ${r.n}: product staat al op regel $it") } ?: firstLine.put(p.id, r.n) }
            val qty = when {
                r.qty.isEmpty() -> { fail("Vul het aantal in"); null }
                !NUMBER.matches(r.qty) -> { fail("Aantal is geen getal"); null }
                else -> BigDecimal(r.qty.replace(',', '.'))
            }
            if (qty != null) {
                if (qty.signum() < 0) fail("Aantal moet 0 of meer zijn")
                else if (qty.stripTrailingZeros().scale() > 3) fail("Maximaal 3 decimalen")
                else if (qty > IMPORT_MAX_QTY) fail("Aantal is te groot")
            }
            val on = if (r.date.isEmpty()) today else parseDate(r.date)
            val last = product?.let { lastCount[it.id] }
            var warning: String? = null
            when {
                on == null -> fail("Ongeldige datum (dd-mm-jjjj)")
                on.isAfter(today) -> fail("Datum ligt in de toekomst")
                last != null && on.isBefore(last) -> fail("Datum ligt vóór de laatste telling (${last.format(SHOW)})")
                last != null && on == last -> warning = "heeft al telling van ${last.format(SHOW)}"
            }
            ImportLine(r.n, product?.id, product?.name, product?.let { via }, qty, on, product?.let { expected[it.id] }, last, warning, error)
        }
    }

    private fun parseDate(s: String): LocalDate? {
        val t = s.replace('/', '-')
        return listOf(YMD, DMY).firstNotNullOfOrNull { f -> try { LocalDate.parse(t, f) } catch (_: DateTimeParseException) { null } }
    }

    private fun sha256(bytes: ByteArray) = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))

    private fun token(practiceId: UUID, userId: UUID, bytes: ByteArray): String {
        val payload = "import1|$practiceId|$userId|${sha256(bytes)}|${clock.instant().toEpochMilli()}"
        return Base64.getUrlEncoder().withoutPadding().encodeToString(crypto.encrypt(payload.toByteArray()))
    }

    private fun checkToken(token: String, practiceId: UUID, userId: UUID, bytes: ByteArray) {
        val parts = try {
            String(crypto.decrypt(Base64.getUrlDecoder().decode(token))).split('|')
        } catch (_: Exception) {
            throw expired()
        }
        if (parts.size != 5 || parts[0] != "import1") throw expired()
        val issued = parts[4].toLongOrNull()?.let { Instant.ofEpochMilli(it) } ?: throw expired()
        val ok = parts[1] == practiceId.toString() && parts[2] == userId.toString() && parts[3] == sha256(bytes) && clock.instant().isBefore(issued.plus(TOKEN_TTL))
        if (!ok) throw expired()
    }
}

@RestController
class StockImportController(private val imports: StockImportService) {
    @PostMapping("/api/stock-counts/import", consumes = [MediaType.MULTIPART_FORM_DATA_VALUE])
    fun import(
        @RequestParam("file") file: MultipartFile,
        @RequestParam("dry_run", defaultValue = "false") dryRun: Boolean,
        @RequestParam("import_token", required = false) importToken: String?,
    ): ResponseEntity<Any> {
        if (file.size > IMPORT_MAX_BYTES) throw badRequest("Bestand te groot of meer dan 1.000 regels")
        val user = currentSessionUser().userId
        return if (dryRun) ResponseEntity.ok(imports.preview(user, file.bytes))
        else ResponseEntity.status(HttpStatus.CREATED).body(imports.import(user, file.bytes, importToken))
    }
}
