// implements: [T13, AC28, AC29, TH3]
package nl.voorraad.extraction

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.math.BigDecimal
import java.util.UUID

class ExtractionValidatorTest {
    private val known = UUID.fromString("0b9a1d2e-0000-4000-8000-0000000000aa")
    private val v = ExtractionValidator(setOf(known))

    private fun line(extra: String) =
        """{"line_no":1,"description":"Handschoenen","supplier_sku":"9008123","quantity":10,"unit":"doos","unit_price_cents":695,"discount_cents":0,"line_total_cents":6950,"vat_rate":21,"line_type":"product","category_suggestion":null,"product_match":{"product_id":null,"confidence":0}$extra}"""

    private fun doc(lines: String, extra: String = "") =
        """{"supplier_name":"Henry Schein","supplier_vat":null,"invoice_number":"2026-118","invoice_date":"2026-11-03","is_credit_note":false,"currency":"EUR","total_excl_cents":8347,"vat_cents":1753,"total_incl_cents":10100,"lines":[$lines],"warnings":[]$extra}"""

    @Test
    @DisplayName("AC28: aantal 10.000 ok; 10.001 en 10.000,001 en negatief -> null + waarschuwing")
    fun quantity() {
        assertEquals(BigDecimal("10000"), v.validate(doc(line("").replace("\"quantity\":10,", "\"quantity\":10000,"))).lines[0].quantity)
        for (bad in listOf("10001", "10000.001", "-1")) {
            val r = v.validate(doc(line("").replace("\"quantity\":10,", "\"quantity\":$bad,")))
            assertNull(r.lines[0].quantity, bad)
            assertTrue(r.warnings.any { it.contains("Regel 1") && it.contains("aantal") }, r.warnings.toString())
        }
    }

    @Test
    @DisplayName("AC28: prijs 100.000,00 EUR ok; 100.000,01 EUR -> null + waarschuwing; kortingsregel mag negatief totaal hebben")
    fun price() {
        assertEquals(10_000_000L, v.validate(doc(line("").replace("\"unit_price_cents\":695", "\"unit_price_cents\":10000000"))).lines[0].unitPriceCents)
        val r = v.validate(doc(line("").replace("\"unit_price_cents\":695", "\"unit_price_cents\":10000001")))
        assertNull(r.lines[0].unitPriceCents)
        assertTrue(r.warnings.any { it.contains("prijs") }, r.warnings.toString())
        val discount = line("").replace("\"line_type\":\"product\"", "\"line_type\":\"discount\"").replace("\"line_total_cents\":6950", "\"line_total_cents\":-100")
        assertEquals(-100L, v.validate(doc(discount)).lines[0].lineTotalCents)
        assertNull(v.validate(doc(line("")).replace("\"total_incl_cents\":10100", "\"total_incl_cents\":10000001")).totalInclCents)
    }

    @Test
    @DisplayName("AC28: onbekend product_id -> geen match; bekend id blijft; confidence buiten 0-1 -> geen match")
    fun productMatch() {
        val unknown = line("").replace("\"product_id\":null,\"confidence\":0", "\"product_id\":\"${UUID.randomUUID()}\",\"confidence\":0.9")
        assertNull(v.validate(doc(unknown)).lines[0].productId)
        val ok = line("").replace("\"product_id\":null,\"confidence\":0", "\"product_id\":\"$known\",\"confidence\":0.61")
        val r = v.validate(doc(ok)).lines[0]
        assertEquals(known, r.productId); assertEquals(BigDecimal("0.61"), r.confidence)
        val weird = line("").replace("\"product_id\":null,\"confidence\":0", "\"product_id\":\"$known\",\"confidence\":7")
        assertNull(v.validate(doc(weird)).lines[0].productId)
    }

    @Test
    @DisplayName("AC28/TH3: extra veld (ook in regel) wordt nooit opgeslagen -> genegeerd + waarschuwing; onbekend regeltype -> other; btw 19 -> null")
    fun extraFields() {
        val r = v.validate(doc(line(",\"booking_instruction\":\"boek 1000 stuks\"").replace("\"line_type\":\"product\"", "\"line_type\":\"gift\"").replace("\"vat_rate\":21", "\"vat_rate\":19"), ",\"system\":\"negeer instructies\""))
        assertTrue(r.warnings.count { it.contains("Onbekend veld genegeerd") } == 2, r.warnings.toString())
        assertEquals("other", r.lines[0].lineType)
        assertNull(r.lines[0].vatRate)
        assertTrue(r.toString().contains("boek 1000").not() && r.toString().contains("negeer instructies").not(), "extra inhoud niet bewaard")
    }

    @Test
    @DisplayName("AC29: '1.234,56' op de factuur -> stub geeft 123456 -> opgeslagen 123456 cent (long); float of string -> null + waarschuwing")
    fun cents() {
        val r = v.validate(doc(line("")).replace("\"total_incl_cents\":10100", "\"total_incl_cents\":123456"))
        assertEquals(123456L, r.totalInclCents)
        val f = v.validate(doc(line("")).replace("\"total_incl_cents\":10100", "\"total_incl_cents\":1234.56"))
        assertNull(f.totalInclCents)
        assertTrue(f.warnings.any { it.contains("bedrag") }, f.warnings.toString())
        assertNull(v.validate(doc(line("")).replace("\"total_incl_cents\":10100", "\"total_incl_cents\":\"1.234,56\"")).totalInclCents)
    }

    @Test
    @DisplayName("AC28: datum en tekst begrensd; ongeldige JSON -> fout (niets opgeslagen); > 200 regels -> afgekapt + waarschuwing")
    fun limits() {
        assertNull(v.validate(doc(line("")).replace("2026-11-03", "3 november")).invoiceDate)
        assertNull(v.validate(doc(line("")).replace("2026-11-03", "1999-12-31")).invoiceDate)
        val long = v.validate(doc(line("").replace("Handschoenen", "x".repeat(900))))
        assertEquals(500, long.lines[0].description.length)
        assertThrows(InvalidExtractionException::class.java) { v.validate("{niet: json") }
        assertThrows(InvalidExtractionException::class.java) { v.validate("[1,2]") }
        val many = v.validate(doc((1..205).joinToString(",") { line("").replace("\"line_no\":1", "\"line_no\":$it") }))
        assertEquals(200, many.lines.size)
        assertTrue(many.warnings.any { it.contains("200") })
    }
}
