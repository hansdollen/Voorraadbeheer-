// implements: [T19, N7, TH3, DR4] — integriteit van de voorbeeldfacturen: verwachte JSON past op schema-v1 en klopt met de somcontrole
package nl.voorraad.extraction

import nl.voorraad.invoice.SumCheck
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper

class GoldenSampleFixtureTest {
    private val samples = GoldenSamples.all()
    private val schema = JsonMapper.builder().build().readTree(javaClass.getResourceAsStream("/extraction/schema-v1.json"))

    @Test
    @DisplayName("Voorbeeldset: 10-20 facturen, met minstens een creditnota, een scan/foto, een meerpagina-factuur en een prompt-injectie")
    fun coverage() {
        assertTrue(samples.size in 10..20, "aantal voorbeelden: ${samples.size}")
        assertTrue(samples.any { it.expected["is_credit_note"].booleanValue() }, "geen creditnota")
        assertTrue(samples.any { it.mime == "image/jpeg" }, "geen scan/foto")
        assertTrue(samples.any { (it.meta?.get("pages")?.intValue() ?: 1) > 1 || it.expected["lines"].size() > 30 }, "geen meerpagina-factuur")
        assertTrue(samples.any { it.meta?.get("expect_warning")?.booleanValue() == true }, "geen prompt-injectiefactuur")
    }

    @Test
    @DisplayName("Verwachte JSON gebruikt alleen velden uit schema-v1 (plus _meta) en geldige regeltypes")
    fun schemaFields() {
        val top = schema["properties"].propertyNames().toSet()
        val lineProps = schema["properties"]["lines"]["items"]["properties"]
        val lineFields = lineProps.propertyNames().toSet()
        val lineTypes = lineProps["line_type"]["enum"].items().map { it.asString() }.toSet()
        for (s in samples) {
            val extra = s.expected.propertyNames().toSet() - top - "_meta"
            assertTrue(extra.isEmpty(), "${s.id}: onbekende velden $extra")
            for (l in s.expected["lines"].items()) {
                assertTrue((l.propertyNames().toSet<String>() - lineFields).isEmpty(), "${s.id}: onbekend regelveld in $l")
                assertTrue(l["line_type"].asString() in lineTypes, "${s.id}: regeltype ${l["line_type"]}")
            }
        }
    }

    @Test
    @DisplayName("DR4: somcontrole op de verwachte waarden is 'ok' waar alle regeltotalen bekend zijn")
    fun sumCheck() {
        for (s in samples.filter { it.meta?.get("expected_sum_diff_cents")?.isNull == false }) {
            assertEquals("ok", SumCheck.check(s.lineTotals(), s.totalExcl()), s.id)
        }
    }
}
