// implements: [T43, PA6, TH17, N11, DR4, AC149, AC150, DV56] — getallen in e-factuur-XML: alleen gewone decimalen (geen exponent-bom), korting half-up
package nl.voorraad.extraction

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import tools.jackson.databind.json.JsonMapper
import java.time.Duration

class EInvoiceNumbersTest {
    private val xml = "application/xml"
    private val pdf = "application/pdf"
    private val bad = "E-factuur (XML) bevat een ongeldig getal"

    private fun line(qty: String = "2", price: String = "45.25", total: String = "90.50") = EInvoiceFixtures.Line("Filtek", "6033A2", qty, "C62", price, total)

    @Test
    @DisplayName("TH17 (exponent-bom, DV56): aantal 1E+400000000, prijs 1e999999999 of totaal 9E+99999 of toeslag 1E+400000000 -> binnen 2 s 'Rejected' met eigen melding; ook ingesloten in pdf")
    fun exponentBomb() {
        val cases = listOf(
            EInvoiceFixtures.ubl(lines = listOf(line(qty = "1E+400000000"))),
            EInvoiceFixtures.ubl(lines = listOf(line(price = "1e999999999"))),
            EInvoiceFixtures.ubl(lines = listOf(line(total = "9E+99999"))),
            EInvoiceFixtures.ubl(charge = "1E+400000000"),
        )
        assertTimeoutPreemptively(Duration.ofSeconds(2)) {
            for (c in cases) {
                assertEquals(bad, (EInvoiceReader.read(c.toByteArray(), xml) as EInvoiceRead.Rejected).reason)
            }
            assertInstanceOf(EInvoiceRead.Rejected::class.java, EInvoiceReader.read(EInvoiceFixtures.pdfWith("factur-x.xml" to cases[0].toByteArray()), pdf))
        }
    }

    @Test
    @DisplayName("TH17 (grens, DV56): gewone decimalen blijven geldig: -12.50, +3, 0.000001, 123456789012.99; 15 cijfers voor de komma of 7 erna -> ongeldig getal")
    fun plainDecimals() {
        assertInstanceOf(EInvoiceRead.Found::class.java, EInvoiceReader.read(EInvoiceFixtures.ubl(lines = listOf(line(qty = "+3", price = "30.166666", total = "90.50")), totalExcl = "90.50", vat = "19.01").toByteArray(), xml))
        assertInstanceOf(EInvoiceRead.Found::class.java, EInvoiceReader.read(EInvoiceFixtures.ubl(lines = listOf(line(qty = "0.000001", price = "123456789012.99", total = "-12.50")), totalExcl = "-12.50", vat = "0").toByteArray(), xml))
        assertEquals(bad, (EInvoiceReader.read(EInvoiceFixtures.ubl(lines = listOf(line(price = "123456789012345.00"))).toByteArray(), xml) as EInvoiceRead.Rejected).reason)
        assertEquals(bad, (EInvoiceReader.read(EInvoiceFixtures.ubl(lines = listOf(line(qty = "1.0000001"))).toByteArray(), xml) as EInvoiceRead.Rejected).reason)
        assertEquals(bad, (EInvoiceReader.read(EInvoiceFixtures.ubl(lines = listOf(line(qty = "0x10"))).toByteArray(), xml) as EInvoiceRead.Rejected).reason)
    }

    @Test
    @DisplayName("DR4 (half-up, DV56): aantal 0.5 x 0.05 = 2.5 cent -> 3; regeltotaal 0.02 -> korting 1 cent")
    fun discountHalfUp() {
        val r = EInvoiceReader.read(EInvoiceFixtures.ubl(lines = listOf(line(qty = "0.5", price = "0.05", total = "0.02")), totalExcl = "0.02", vat = "0").toByteArray(), xml)
        val l = JsonMapper.builder().build().readTree(assertInstanceOf(EInvoiceRead.Found::class.java, r).json)["lines"][0]
        assertEquals(1L, l["discount_cents"].longValue())
    }
}
