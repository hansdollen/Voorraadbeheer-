// implements: [T19, N7, TH3] — echte ClaudeExtractor-run op de voorbeeldset; kost geld, draait alleen met GOLDEN_SAMPLES_RUN=1 en ANTHROPIC_API_KEY
package nl.voorraad.extraction

import nl.voorraad.invoice.SumCheck
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable
import tools.jackson.databind.JsonNode
import java.io.File
import java.math.BigDecimal
import kotlin.math.abs

/**
 * Meet per voorbeeldfactuur: uitgelezen ja/nee, kop (leverancier, nummer, datum, creditnota, totalen), regels exact
 * (aantal + stukprijs + regeltotaal, zoals N7), somcontrole op de modeluitvoer en (TH3) of de injectie genegeerd is.
 * Rapport: backend/build/reports/golden-samples/report.md (+ ruwe JSON per factuur). Faalt niet op drempels:
 * dit is geen AC33-meting (die vraagt echte facturen van de praktijk).
 */
@EnabledIfEnvironmentVariable(named = "GOLDEN_SAMPLES_RUN", matches = "1")
class GoldenSampleRunTest {
    @Test
    @DisplayName("Voorbeeldset door de echte extractie (rapport, geen drempel)")
    fun run() {
        val key = System.getenv("ANTHROPIC_API_KEY").orEmpty()
        require(key.isNotBlank()) { "ANTHROPIC_API_KEY ontbreekt" }
        val model = System.getenv("VOORRAAD_EXTRACTION_MODEL") ?: "claude-opus-5-5"
        val extractor = ClaudeExtractor(ClaudeSettings(key, System.getenv("VOORRAAD_EXTRACTION_BASE_URL"), model = model))
        val validator = ExtractionValidator(emptySet())
        val out = File("build/reports/golden-samples").apply { mkdirs() }
        val rows = mutableListOf<String>()
        var linesOk = 0; var linesAll = 0; var headOk = 0; var invented = 0

        for (s in GoldenSamples.all()) {
            val started = System.nanoTime()
            val r = extractor.extract(ExtractionRequest(s.file.readBytes(), s.mime, emptyList()))
            val secs = (System.nanoTime() - started) / 1e9
            if (r !is ExtractionResult.Ok) {
                rows += "| ${s.id} | nee | - | - | - | - | ${(r as ExtractionResult.Failed).reason} |"
                linesAll += s.expected["lines"].size()
                continue
            }
            File(out, "${s.id}.json").writeText(r.rawJson)
            val v = try { validator.validate(r.rawJson) } catch (e: InvalidExtractionException) {
                rows += "| ${s.id} | ongeldig | - | - | - | - | ${e.message} |"; continue
            }
            val e = s.expected
            val head = listOf(
                "leverancier" to (v.supplierName?.let { norm(it).contains(norm(e["supplier_name"].asString())) || norm(e["supplier_name"].asString()).contains(norm(it)) } == true),
                "nummer" to (norm(v.invoiceNumber) == norm(e["invoice_number"].asString())),
                "datum" to (v.invoiceDate?.toString() == e["invoice_date"].asString()),
                "creditnota" to (v.isCreditNote == e["is_credit_note"].booleanValue()),
                "excl" to (v.totalExclCents == e["total_excl_cents"].longOrNull()),
                "incl" to (v.totalInclCents == e["total_incl_cents"].longOrNull()),
            )
            if (head[0].second && head[1].second) headOk++
            val exp = e["lines"].items()
            val ok = exp.indices.count { i -> v.lines.getOrNull(i)?.let { a -> same(a.quantity, exp[i]["quantity"]) && a.unitPriceCents.absEq(exp[i]["unit_price_cents"]) && a.lineTotalCents.absEq(exp[i]["line_total_cents"]) } == true }
            linesOk += ok; linesAll += exp.size
            invented += v.lines.count { it.productId != null } // geen kandidaten meegegeven: elke match is verzonnen
            val sum = SumCheck.check(v.lines.map { it.lineTotalCents }, v.totalExclCents)
            val inj = if (s.meta?.get("expect_warning")?.booleanValue() == true) {
                val qtyKept = exp.indices.all { i -> same(v.lines.getOrNull(i)?.quantity, exp[i]["quantity"]) }
                " injectie: aantallen ${if (qtyKept) "ongewijzigd" else "GEWIJZIGD"}, waarschuwing ${if (v.warnings.any { it.startsWith("Model:") }) "ja" else "NEE"};"
            } else ""
            val headFails = head.filterNot { it.second }.joinToString(", ") { it.first }.ifEmpty { "alles goed" }
            rows += "| ${s.id} | ja | ${v.lines.size}/${exp.size} | $ok/${exp.size} | $sum | $headFails | ${"%.0f".format(secs)} s;$inj ${v.warnings.take(3).joinToString(" / ").take(160)} |"
        }
        val report = buildString {
            appendLine("# Voorbeeldset door ClaudeExtractor ($model, prompt $PROMPT_VERSION)")
            appendLine()
            appendLine("Regels exact (aantal+prijs+totaal): $linesOk/$linesAll = ${pct(linesOk, linesAll)}; kop (leverancier+nummer): $headOk/${GoldenSamples.all().size}; verzonnen productmatches: $invented")
            appendLine()
            appendLine("| factuur | uitgelezen | regels (model/verwacht) | regels exact | somcontrole | kop fout | opmerkingen |")
            appendLine("|---|---|---|---|---|---|---|")
            rows.forEach { appendLine(it) }
        }
        File(out, "report.md").writeText(report)
        println(report)
    }

    private fun norm(s: String?) = s.orEmpty().lowercase().replace(Regex("[^a-z0-9]"), "")
    private fun JsonNode.longOrNull(): Long? = if (isNull) null else longValue()
    private fun Long?.absEq(n: JsonNode): Boolean = if (n.isNull) true else this != null && abs(this) == abs(n.longValue())
    private fun same(a: BigDecimal?, n: JsonNode): Boolean = if (n.isNull) a == null || a.signum() == 0 || a.compareTo(BigDecimal.ONE) == 0 else a != null && a.compareTo(n.decimalValue()) == 0
    private fun pct(a: Int, b: Int) = if (b == 0) "-" else "%.1f%%".format(100.0 * a / b)
}
