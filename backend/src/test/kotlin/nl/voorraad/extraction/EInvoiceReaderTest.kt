// implements: [T43, PA6, TH17, AC148, AC149, AC150, ai_extraction.port]
package nl.voorraad.extraction

import com.sun.net.httpserver.HttpServer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.io.File
import java.math.BigDecimal
import java.net.InetSocketAddress
import java.nio.file.Files
import java.time.LocalDate
import java.util.concurrent.atomic.AtomicInteger

class EInvoiceReaderTest {
    private val xml = "application/xml"
    private val pdf = "application/pdf"
    private fun validated(r: EInvoiceRead) = ExtractionValidator(emptySet()).validate(assertInstanceOf(EInvoiceRead.Found::class.java, r).json)

    @Test
    @DisplayName("AC148: los UBL 2.1 met 4 regels -> kop, totalen en regels exact; pdf met ingesloten Factur-X (pub08) -> regels exact als de XML")
    fun exact() {
        val x = validated(EInvoiceReader.read(EInvoiceFixtures.ubl().toByteArray(), xml))
        assertEquals("Dental Express B.V.", x.supplierName); assertEquals("NL000099998B57", x.supplierVat)
        assertEquals("F2026-0042", x.invoiceNumber); assertEquals(LocalDate.of(2026, 11, 20), x.invoiceDate); assertFalse(x.isCreditNote)
        assertEquals(19100L, x.totalExclCents); assertEquals(3786L, x.vatCents); assertEquals(22886L, x.totalInclCents); assertEquals("EUR", x.currency)
        assertEquals(4, x.lines.size)
        val l = x.lines
        assertEquals(listOf("Handschoenen nitril M", "Filtek Supreme XTE A2", "Wattenrollen nr. 2", "Desinfectiedoekjes"), l.map { it.description })
        assertEquals(listOf("9008123", "6033A2", "WR-2", null), l.map { it.supplierSku })
        assertEquals(listOf("10", "2", "3", "1"), l.map { it.quantity!!.toPlainString() })
        assertEquals(listOf("BX", "C62", "PK", "C62"), l.map { it.unit })
        assertEquals(listOf(695L, 4525L, 410L, 1870L), l.map { it.unitPriceCents })
        assertEquals(listOf(6950L, 9050L, 1230L, 1870L), l.map { it.lineTotalCents })
        assertEquals(listOf(BigDecimal(21), BigDecimal(21), BigDecimal(21), BigDecimal(9)), l.map { it.vatRate })
        assertTrue(l.all { it.lineType == "product" && it.discountCents == 0L && it.productId == null })
        assertEquals("UBL", (EInvoiceReader.read(EInvoiceFixtures.ubl().toByteArray(), xml) as EInvoiceRead.Found).format)

        val credit = validated(EInvoiceReader.read(EInvoiceFixtures.ubl(creditNote = true).toByteArray(), xml))
        assertTrue(credit.isCreditNote)
        val withCharge = validated(EInvoiceReader.read(EInvoiceFixtures.ubl(totalExcl = "198.50", charge = "7.50").toByteArray(), xml))
        assertEquals(5, withCharge.lines.size); assertEquals("shipping", withCharge.lines[4].lineType); assertEquals(750L, withCharge.lines[4].lineTotalCents)

        val sample = GoldenSamples.all().single { it.id == "pub08" }
        val found = EInvoiceReader.read(sample.file.readBytes(), pdf)
        assertEquals("CII", (found as EInvoiceRead.Found).format)
        val p = validated(found)
        assertEquals(sample.expected["invoice_number"].asString(), p.invoiceNumber)
        assertEquals(sample.totalExcl(), p.totalExclCents)
        assertEquals(sample.lineTotals(), p.lines.map { it.lineTotalCents })
        assertEquals(sample.expected["lines"].items().map { it["description"].asString() }, p.lines.map { it.description })

        // pdf zonder ingesloten XML, en een gewoon (geen e-factuur) XML-bijlage -> geen e-factuur, AI-pad
        assertEquals(EInvoiceRead.None, EInvoiceReader.read(EInvoiceFixtures.pdfWith(), pdf))
        assertEquals(EInvoiceRead.None, EInvoiceReader.read(EInvoiceFixtures.pdfWith("notities.xml" to "<notities/>".toByteArray()), pdf))
        // pdf met UBL als factur-x.xml wordt ook gelezen
        assertInstanceOf(EInvoiceRead.Found::class.java, EInvoiceReader.read(EInvoiceFixtures.pdfWith("factur-x.xml" to EInvoiceFixtures.ubl().toByteArray()), pdf))
    }

    @Test
    @DisplayName("AC149: XXE (file:// en http://) en billion-laughs -> geweigerd zonder bestands- of netwerkaanroep; los .xml en ingesloten in pdf beide 'Rejected'")
    fun xxe() {
        val canaryFile = Files.createTempFile("canary", ".txt").toFile().apply { writeText("GEHEIM-CANARY") }
        val hits = AtomicInteger()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/") { ex -> hits.incrementAndGet(); ex.sendResponseHeaders(200, 0); ex.responseBody.use { it.write("NET-CANARY".toByteArray()) } }
            start()
        }
        try {
            val attack = EInvoiceFixtures.xxe(canaryFile.toURI().toString(), "http://127.0.0.1:${server.address.port}/x").toByteArray()
            val r1 = EInvoiceReader.read(attack, xml)
            assertInstanceOf(EInvoiceRead.Rejected::class.java, r1)
            assertFalse(r1.toString().contains("CANARY"))
            val r2 = EInvoiceReader.read(EInvoiceFixtures.pdfWith("factur-x.xml" to attack), pdf)
            assertInstanceOf(EInvoiceRead.Rejected::class.java, r2)
            val start = System.nanoTime()
            assertInstanceOf(EInvoiceRead.Rejected::class.java, EInvoiceReader.read(EInvoiceFixtures.billionLaughs().toByteArray(), xml))
            assertTrue((System.nanoTime() - start) / 1_000_000 < 2000, "XML-bom moet direct geweigerd worden")
            // ook zonder DOCTYPE-aanval: een externe DTD wordt nooit geladen
            val dtd = EInvoiceFixtures.ubl(doctype = "<!DOCTYPE Invoice SYSTEM \"http://127.0.0.1:${server.address.port}/ubl.dtd\">\n").toByteArray()
            assertInstanceOf(EInvoiceRead.Rejected::class.java, EInvoiceReader.read(dtd, xml))
            assertEquals(0, hits.get(), "parser deed een netwerkaanroep")
        } finally {
            server.stop(0)
            canaryFile.delete()
        }
        // kapotte XML en een onbekend XML-formaat: Rejected met Nederlandse reden
        val broken = EInvoiceReader.read("<Invoice><cbc:ID>1</Invoice>".toByteArray(), xml) as EInvoiceRead.Rejected
        assertTrue(broken.reason.isNotBlank())
        val other = EInvoiceReader.read("<?xml version=\"1.0\"?><bestelling/>".toByteArray(), xml) as EInvoiceRead.Rejected
        assertEquals("Geen e-factuur (UBL 2.1 of ZUGFeRD/Factur-X)", other.reason)
    }

    @Test
    @DisplayName("AC150: XML van precies 5 MB ok, 5 MB + 1 byte geweigerd; diepte 64 ok, 65 geweigerd (ook ingesloten in pdf)")
    fun limits() {
        assertEquals(5 * 1024 * 1024, EINVOICE_MAX_BYTES)
        assertInstanceOf(EInvoiceRead.Found::class.java, EInvoiceReader.read(EInvoiceFixtures.ublOfSize(EINVOICE_MAX_BYTES), xml))
        val big = EInvoiceReader.read(EInvoiceFixtures.ublOfSize(EINVOICE_MAX_BYTES + 1), xml) as EInvoiceRead.Rejected
        assertEquals("E-factuur (XML) is groter dan 5 MB", big.reason)
        assertInstanceOf(EInvoiceRead.Rejected::class.java, EInvoiceReader.read(EInvoiceFixtures.pdfWith("factur-x.xml" to EInvoiceFixtures.ublOfSize(EINVOICE_MAX_BYTES + 1)), pdf))
        assertInstanceOf(EInvoiceRead.Found::class.java, EInvoiceReader.read(EInvoiceFixtures.ubl(nested = 64).toByteArray(), xml))
        val deep = EInvoiceReader.read(EInvoiceFixtures.ubl(nested = 65).toByteArray(), xml) as EInvoiceRead.Rejected
        assertEquals("E-factuur (XML) is te diep genest (maximaal 64 niveaus)", deep.reason)
        assertNull(EInvoiceReader.read(EInvoiceFixtures.ubl().toByteArray(), "image/jpeg").let { if (it == EInvoiceRead.None) null else it })
    }
}
