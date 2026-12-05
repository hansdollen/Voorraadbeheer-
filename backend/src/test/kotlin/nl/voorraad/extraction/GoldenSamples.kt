// implements: [T19, N7, TH3] — voorbeeldset (publiek + fictief) voor de extractie; NIET de golden set van AC33 (die vraagt echte facturen)
package nl.voorraad.extraction

import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.io.File

/** Eén voorbeeldfactuur uit src/test/resources/golden/samples: het bestand + de handmatig/automatisch vastgestelde verwachting. */
class GoldenSample(val id: String, val file: File, val expected: JsonNode) {
    val mime: String get() = if (file.extension == "pdf") "application/pdf" else "image/jpeg"
    val meta: JsonNode? get() = expected["_meta"]
    fun lineTotals(): List<Long?> = expected["lines"].items().map { if (it["line_total_cents"].isNull) null else it["line_total_cents"].longValue() }
    fun totalExcl(): Long? = expected["total_excl_cents"].takeUnless { it.isNull }?.longValue()
}

fun JsonNode.items(): List<JsonNode> = iterator().asSequence().toList()

object GoldenSamples {
    private val json = JsonMapper.builder().build()

    fun root(): File = File(requireNotNull(javaClass.getResource("/golden/samples")) { "golden/samples ontbreekt" }.toURI())

    fun all(): List<GoldenSample> = root().walkTopDown()
        .filter { it.isFile && it.name.endsWith(".expected.json") }
        .sortedBy { it.name }
        .map { exp ->
            val id = exp.name.removeSuffix(".expected.json")
            val file = listOf("pdf", "jpg", "png").map { File(exp.parentFile, "$id.$it") }.firstOrNull { it.exists() }
                ?: error("$id: geen factuurbestand naast ${exp.name}")
            GoldenSample(id, file, json.readTree(exp))
        }
        .toList()
}
