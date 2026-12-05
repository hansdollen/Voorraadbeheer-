// implements: [T44, PA6, J2, DR4, X4, W14, N11, AC152, AC156]
package nl.voorraad.extraction

import nl.voorraad.storage.FileStore
import nl.voorraad.support.MutableClock
import nl.voorraad.support.Pg
import nl.voorraad.support.Sessions
import nl.voorraad.support.SpringIT
import nl.voorraad.support.TestClockConfig
import nl.voorraad.support.Users
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.HttpMethod.POST
import org.springframework.security.crypto.password.PasswordEncoder
import org.springframework.test.web.servlet.MockMvc
import tools.jackson.databind.JsonNode
import tools.jackson.databind.json.JsonMapper
import java.math.BigDecimal
import java.sql.Timestamp
import java.util.UUID

@AutoConfigureMockMvc
@Import(TestClockConfig::class)
class EInvoiceJ2Test : SpringIT() {
    @Autowired lateinit var mvc: MockMvc
    @Autowired lateinit var encoder: PasswordEncoder
    @Autowired lateinit var clock: MutableClock
    @Autowired lateinit var job: ExtractionJob
    @Autowired lateinit var stub: StubExtractor
    @Autowired lateinit var files: FileStore

    private val glove = "0193a000-0000-7000-8000-000000000001"
    private val json = JsonMapper.builder().build()

    @BeforeEach
    fun isolate() {
        sql("UPDATE invoice SET next_attempt_at = NULL WHERE status IN ('uploaded', 'extracting')")
        stub.calls.clear()
    }

    private fun sql(q: String, vararg args: Any?) = Pg.owner().use { c ->
        c.prepareStatement(q).use { st -> args.forEachIndexed { i, a -> st.setObject(i + 1, a) }; st.executeUpdate() }
    }

    private fun rows(q: String, vararg args: Any?): List<Map<String, Any?>> = Pg.owner().use { c ->
        c.prepareStatement(q).use { st ->
            args.forEachIndexed { i, a -> st.setObject(i + 1, a) }
            st.executeQuery().use { rs ->
                val out = mutableListOf<Map<String, Any?>>()
                while (rs.next()) out += (1..rs.metaData.columnCount).associate { rs.metaData.getColumnLabel(it) to rs.getObject(it) }
                out
            }
        }
    }

    private fun invoice(practice: UUID, user: UUID, xml: String): UUID {
        val id = UUID.randomUUID()
        val key = UUID.randomUUID().toString()
        files.put(key, xml.toByteArray(), "application/xml")
        sql(
            "INSERT INTO invoice(id, practice_id, file_key, file_sha256, mime, status, uploaded_by, extraction_model, next_attempt_at) " +
                "VALUES (?, ?, ?, ?, 'application/xml', 'uploaded', ?, 'claude-opus-5-5', ?)",
            id, practice, key, (UUID.randomUUID().toString() + UUID.randomUUID().toString()).replace("-", ""), user, Timestamp.from(clock.instant()),
        )
        return id
    }

    @Test
    @DisplayName("AC152: XML-totaal 101,00 en regelsom 102,00 -> DR4 mismatch + melding, boeken alleen met confirmMismatch (X4); juiste totalen -> ok, geen melding")
    fun sumCheck() {
        val u = Users.create(encoder, role = "R2")
        val session = Sessions.of(u, "R2", clock)
        val supplier = UUID.randomUUID()
        sql("INSERT INTO supplier(id, practice_id, name, vat_number) VALUES (?, ?, 'Dental Express', 'NL000099998B57')", supplier, u.practiceId)
        val product = UUID.randomUUID()
        sql("INSERT INTO product(id, practice_id, name, category_id, stock_unit) VALUES (?, ?, 'Handschoenen nitril M', ?::uuid, 'doos')", product, u.practiceId, glove)
        sql(
            "INSERT INTO supplier_article(id, practice_id, supplier_id, supplier_sku, normalized_description, order_unit, units_per_pack, product_id) VALUES (?, ?, ?, '9008123', 'handschoenen nitril m', 'doos', 1, ?)",
            UUID.randomUUID(), u.practiceId, supplier, product,
        )
        val one = listOf(EInvoiceFixtures.Line("Handschoenen nitril M", "9008123", "10", "BX", "10.20", "102.00"))
        val bad = invoice(u.practiceId, u.id, EInvoiceFixtures.ubl(lines = one, totalExcl = "101.00", vat = "21.21", number = "AC152-${UUID.randomUUID()}"))
        val good = invoice(u.practiceId, u.id, EInvoiceFixtures.ubl(lines = one, totalExcl = "102.00", vat = "21.42", number = "AC152g-${UUID.randomUUID()}"))
        job.tick()
        assertEquals(0, stub.calls.size)
        val b = rows("SELECT status, sum_check, supplier_id, extraction_model FROM invoice WHERE id = ?", bad).single()
        assertEquals("needs_review", b["status"]); assertEquals("mismatch", b["sum_check"]); assertEquals(supplier, b["supplier_id"]); assertEquals(EINVOICE_MODEL, b["extraction_model"])
        assertEquals(1, rows("SELECT 1 FROM alert WHERE invoice_id = ? AND kind = 'sum_mismatch' AND status = 'open'", bad).size)
        val line = rows("SELECT product_id, match_status FROM invoice_line WHERE invoice_id = ?", bad).single()
        assertEquals(product, line["product_id"]); assertEquals("auto_sku", line["match_status"])

        val first = Sessions.send(mvc, POST, "/api/invoices/$bad/book", session, "{}").andReturn().response
        assertEquals(422, first.status); assertTrue(first.contentAsString.contains("Totaal wijkt 100 cent af"), first.contentAsString)
        val second = Sessions.send(mvc, POST, "/api/invoices/$bad/book", session, """{"confirmMismatch":true}""").andReturn().response
        assertEquals(200, second.status, second.contentAsString)
        assertEquals(1, rows("SELECT 1 FROM audit_event WHERE entity_id = ? AND action = 'invoice.book_with_mismatch'", bad).size)

        val g = rows("SELECT status, sum_check FROM invoice WHERE id = ?", good).single()
        assertEquals("needs_review", g["status"]); assertEquals("ok", g["sum_check"])
        assertEquals(0, rows("SELECT 1 FROM alert WHERE invoice_id = ?", good).size)
    }

    private fun same(expected: JsonNode?, actual: JsonNode?, what: String) {
        val e = expected?.takeUnless { it.isNull }; val a = actual?.takeUnless { it.isNull }
        if (e != null && a != null && e.isNumber && a.isNumber) assertEquals(0, e.decimalValue().compareTo(a.decimalValue()), "$what: verwacht $e, kreeg $a")
        else assertEquals(e?.toString(), a?.toString(), what)
    }

    @Test
    @DisplayName("AC156: 10 ZUGFeRD/Factur-X-voorbeelden (pub01-pub10) -> 100% regels exact zoals de XML (kop, totalen, elke regel); elk < 5 s; pub11 (XML wijkt af van de pdf) en pub12 (foto) niet meegeteld")
    fun golden() {
        val samples = GoldenSamples.all().filter { it.id in (1..10).map { n -> "pub%02d".format(n) } }
        assertEquals(10, samples.size)
        var lines = 0; var exact = 0
        val times = mutableListOf<Long>()
        for (s in samples) {
            val start = System.nanoTime()
            val r = EInvoiceReader.read(s.file.readBytes(), "application/pdf")
            val found = r as? EInvoiceRead.Found ?: error("${s.id}: geen e-factuur gevonden ($r)")
            ExtractionValidator(emptySet()).validate(found.json)
            times += (System.nanoTime() - start) / 1_000_000
            val got = json.readTree(found.json)
            for (f in listOf("supplier_name", "supplier_vat", "invoice_number", "invoice_date", "is_credit_note", "currency", "total_excl_cents", "vat_cents", "total_incl_cents")) {
                same(s.expected[f], got[f], "${s.id} $f")
            }
            val exp = s.expected["lines"].items(); val act = got["lines"].items()
            assertEquals(exp.size, act.size, "${s.id}: aantal regels")
            exp.zip(act).forEachIndexed { i, (e, a) ->
                lines++
                for (f in listOf("line_no", "description", "supplier_sku", "quantity", "unit", "unit_price_cents", "discount_cents", "line_total_cents", "vat_rate", "line_type")) same(e[f], a[f], "${s.id} regel ${i + 1} $f")
                exact++
            }
        }
        assertEquals(lines, exact)
        assertTrue(lines >= 40, "verwacht minstens 40 regels in de set, kreeg $lines")
        val p95 = times.sorted()[(times.size * 95 / 100).coerceAtMost(times.size - 1)]
        assertTrue(p95 < 5000, "p95 $p95 ms (alle: $times)")
        assertEquals(EInvoiceRead.None, EInvoiceReader.read(GoldenSamples.all().single { it.id == "pub12" }.file.readBytes(), "image/jpeg"))
    }

    @Test
    @DisplayName("AC156: CII-randgevallen: prijs per basishoeveelheid 100, stukprijs afgerond half-up op centen, regel zonder btw-tarief blijft leeg (niet 0%)")
    fun ciiEdges() {
        val cii = """<?xml version="1.0" encoding="UTF-8"?>
<rsm:CrossIndustryInvoice xmlns:rsm="urn:un:unece:uncefact:data:standard:CrossIndustryInvoice:100" xmlns:ram="urn:un:unece:uncefact:data:standard:ReusableAggregateBusinessInformationEntity:100" xmlns:udt="urn:un:unece:uncefact:data:standard:UnqualifiedDataType:100">
<rsm:ExchangedDocument><ram:ID>CII-1</ram:ID><ram:TypeCode>380</ram:TypeCode><ram:IssueDateTime><udt:DateTimeString format="102">20261120</udt:DateTimeString></ram:IssueDateTime></rsm:ExchangedDocument>
<rsm:SupplyChainTradeTransaction>
<ram:IncludedSupplyChainTradeLineItem><ram:SpecifiedTradeProduct><ram:Name>Speekselzuigers</ram:Name></ram:SpecifiedTradeProduct>
<ram:SpecifiedLineTradeAgreement><ram:NetPriceProductTradePrice><ram:ChargeAmount>12.00</ram:ChargeAmount><ram:BasisQuantity unitCode="C62">100</ram:BasisQuantity></ram:NetPriceProductTradePrice></ram:SpecifiedLineTradeAgreement>
<ram:SpecifiedLineTradeDelivery><ram:BilledQuantity unitCode="C62">500</ram:BilledQuantity></ram:SpecifiedLineTradeDelivery>
<ram:SpecifiedLineTradeSettlement><ram:ApplicableTradeTax><ram:RateApplicablePercent>21</ram:RateApplicablePercent></ram:ApplicableTradeTax><ram:SpecifiedTradeSettlementLineMonetarySummation><ram:LineTotalAmount>60.00</ram:LineTotalAmount></ram:SpecifiedTradeSettlementLineMonetarySummation></ram:SpecifiedLineTradeSettlement></ram:IncludedSupplyChainTradeLineItem>
<ram:IncludedSupplyChainTradeLineItem><ram:SpecifiedTradeProduct><ram:Name>Bekertjes</ram:Name></ram:SpecifiedTradeProduct>
<ram:SpecifiedLineTradeAgreement><ram:NetPriceProductTradePrice><ram:ChargeAmount>1.255</ram:ChargeAmount></ram:NetPriceProductTradePrice></ram:SpecifiedLineTradeAgreement>
<ram:SpecifiedLineTradeDelivery><ram:BilledQuantity unitCode="C62">2</ram:BilledQuantity></ram:SpecifiedLineTradeDelivery>
<ram:SpecifiedLineTradeSettlement><ram:SpecifiedTradeSettlementLineMonetarySummation><ram:LineTotalAmount>2.51</ram:LineTotalAmount></ram:SpecifiedTradeSettlementLineMonetarySummation></ram:SpecifiedLineTradeSettlement></ram:IncludedSupplyChainTradeLineItem>
<ram:ApplicableHeaderTradeSettlement><ram:InvoiceCurrencyCode>EUR</ram:InvoiceCurrencyCode>
<ram:SpecifiedTradeSettlementHeaderMonetarySummation><ram:LineTotalAmount>62.51</ram:LineTotalAmount><ram:TaxBasisTotalAmount>62.51</ram:TaxBasisTotalAmount><ram:TaxTotalAmount currencyID="EUR">12.60</ram:TaxTotalAmount><ram:GrandTotalAmount>75.11</ram:GrandTotalAmount></ram:SpecifiedTradeSettlementHeaderMonetarySummation>
</ram:ApplicableHeaderTradeSettlement></rsm:SupplyChainTradeTransaction></rsm:CrossIndustryInvoice>"""
        val found = EInvoiceReader.read(cii.toByteArray(), "application/xml") as EInvoiceRead.Found
        assertEquals("CII", found.format)
        val lines = json.readTree(found.json)["lines"].items()
        assertEquals(12L, lines[0]["unit_price_cents"].longValue(), "12,00 per 100 stuks = 0,12 per stuk")
        assertEquals(126L, lines[1]["unit_price_cents"].longValue(), "1,255 -> 1,26 (half-up)")
        assertEquals(0, BigDecimal(21).compareTo(lines[0]["vat_rate"].decimalValue()))
        assertTrue(lines[1]["vat_rate"].isNull, "geen tarief in de XML -> leeg, niet 0%")
        assertEquals(6251L, json.readTree(found.json)["total_excl_cents"].longValue())
    }
}
