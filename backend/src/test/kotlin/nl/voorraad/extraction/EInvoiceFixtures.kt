// implements: [T43, T44, PA6, TH17] — testbestanden voor e-facturen: UBL 2.1-bouwer, pdf met ingesloten XML, XXE- en XML-bom-varianten
package nl.voorraad.extraction

import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDDocumentNameDictionary
import org.apache.pdfbox.pdmodel.PDEmbeddedFilesNameTreeNode
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.common.filespecification.PDComplexFileSpecification
import org.apache.pdfbox.pdmodel.common.filespecification.PDEmbeddedFile
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream

object EInvoiceFixtures {
    data class Line(val name: String, val sku: String?, val qty: String, val unit: String, val price: String, val total: String, val vat: String = "21")

    val FOUR = listOf(
        Line("Handschoenen nitril M", "9008123", "10", "BX", "6.95", "69.50"),
        Line("Filtek Supreme XTE A2", "6033A2", "2", "C62", "45.25", "90.50"),
        Line("Wattenrollen nr. 2", "WR-2", "3", "PK", "4.10", "12.30"),
        Line("Desinfectiedoekjes", null, "1", "C62", "18.70", "18.70", "9"),
    )

    private const val NS = """xmlns="urn:oasis:names:specification:ubl:schema:xsd:Invoice-2" xmlns:cac="urn:oasis:names:specification:ubl:schema:xsd:CommonAggregateComponents-2" xmlns:cbc="urn:oasis:names:specification:ubl:schema:xsd:CommonBasicComponents-2""""

    /** UBL 2.1 (EN 16931 / NLCIUS-achtig). [nested] = extra keten van onbekende elementen zodat de diepste tak exact die diepte heeft (wortel = 1). */
    fun ubl(
        lines: List<Line> = FOUR, totalExcl: String = "191.00", vat: String = "37.86", charge: String? = null, number: String = "F2026-0042",
        nested: Int = 0, doctype: String = "", idText: String = number, creditNote: Boolean = false,
    ): String {
        val chain = if (nested <= 1) "" else (2..nested).joinToString("") { "<x:n xmlns:x=\"urn:test\">" } + (2..nested).joinToString("") { "</x:n>" }
        val incl = (java.math.BigDecimal(totalExcl) + java.math.BigDecimal(vat)).toPlainString()
        val sb = StringBuilder()
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n").append(doctype)
        sb.append("<Invoice $NS>\n")
        sb.append(chain)
        sb.append("<cbc:CustomizationID>urn:cen.eu:en16931:2017</cbc:CustomizationID>\n")
        sb.append("<cbc:ID>$idText</cbc:ID>\n<cbc:IssueDate>2026-11-20</cbc:IssueDate>\n<cbc:InvoiceTypeCode>${if (creditNote) 381 else 380}</cbc:InvoiceTypeCode>\n")
        sb.append("<cbc:DocumentCurrencyCode>EUR</cbc:DocumentCurrencyCode>\n")
        sb.append("<cac:AccountingSupplierParty><cac:Party><cac:PartyName><cbc:Name>Dental Express B.V.</cbc:Name></cac:PartyName>")
        sb.append("<cac:PartyTaxScheme><cbc:CompanyID>NL000099998B57</cbc:CompanyID><cac:TaxScheme><cbc:ID>VAT</cbc:ID></cac:TaxScheme></cac:PartyTaxScheme></cac:Party></cac:AccountingSupplierParty>\n")
        sb.append("<cac:AccountingCustomerParty><cac:Party><cac:PartyName><cbc:Name>Tandartspraktijk Voorbeeld</cbc:Name></cac:PartyName></cac:Party></cac:AccountingCustomerParty>\n")
        if (charge != null) {
            sb.append("<cac:AllowanceCharge><cbc:ChargeIndicator>true</cbc:ChargeIndicator><cbc:AllowanceChargeReason>Verzendkosten</cbc:AllowanceChargeReason>")
            sb.append("<cbc:Amount currencyID=\"EUR\">$charge</cbc:Amount><cac:TaxCategory><cbc:ID>S</cbc:ID><cbc:Percent>21</cbc:Percent></cac:TaxCategory></cac:AllowanceCharge>\n")
        }
        sb.append("<cac:TaxTotal><cbc:TaxAmount currencyID=\"EUR\">$vat</cbc:TaxAmount></cac:TaxTotal>\n")
        sb.append("<cac:LegalMonetaryTotal><cbc:LineExtensionAmount currencyID=\"EUR\">$totalExcl</cbc:LineExtensionAmount><cbc:TaxExclusiveAmount currencyID=\"EUR\">$totalExcl</cbc:TaxExclusiveAmount>")
        sb.append("<cbc:TaxInclusiveAmount currencyID=\"EUR\">$incl</cbc:TaxInclusiveAmount><cbc:PayableAmount currencyID=\"EUR\">$incl</cbc:PayableAmount></cac:LegalMonetaryTotal>\n")
        lines.forEachIndexed { i, l ->
            sb.append("<cac:InvoiceLine><cbc:ID>${i + 1}</cbc:ID><cbc:InvoicedQuantity unitCode=\"${l.unit}\">${l.qty}</cbc:InvoicedQuantity>")
            sb.append("<cbc:LineExtensionAmount currencyID=\"EUR\">${l.total}</cbc:LineExtensionAmount><cac:Item><cbc:Name>${l.name}</cbc:Name>")
            if (l.sku != null) sb.append("<cac:SellersItemIdentification><cbc:ID>${l.sku}</cbc:ID></cac:SellersItemIdentification>")
            sb.append("<cac:ClassifiedTaxCategory><cbc:ID>S</cbc:ID><cbc:Percent>${l.vat}</cbc:Percent><cac:TaxScheme><cbc:ID>VAT</cbc:ID></cac:TaxScheme></cac:ClassifiedTaxCategory></cac:Item>")
            sb.append("<cac:Price><cbc:PriceAmount currencyID=\"EUR\">${l.price}</cbc:PriceAmount></cac:Price></cac:InvoiceLine>\n")
        }
        sb.append("</Invoice>\n")
        return sb.toString()
    }

    /** Vult een geldige UBL met een commentaar aan tot precies [size] bytes. */
    fun ublOfSize(size: Int): ByteArray {
        val base = ubl()
        val close = "</Invoice>\n"
        val head = base.removeSuffix(close)
        val fill = size - head.toByteArray().size - close.length - "<!---->".length
        require(fill >= 0)
        return (head + "<!--" + "x".repeat(fill) + "-->" + close).toByteArray().also { check(it.size == size) }
    }

    fun xxe(fileUrl: String, httpUrl: String): String = ubl(
        doctype = "<!DOCTYPE Invoice [<!ENTITY xxe SYSTEM \"$fileUrl\"><!ENTITY net SYSTEM \"$httpUrl\">]>\n",
        idText = "&xxe;&net;",
    )

    fun billionLaughs(): String {
        val ents = StringBuilder("<!ENTITY lol0 \"lol\">")
        for (i in 1..9) ents.append("<!ENTITY lol$i \"" + "&lol${i - 1};".repeat(10) + "\">")
        return ubl(doctype = "<!DOCTYPE Invoice [$ents]>\n", idText = "&lol9;")
    }

    /** Pdf van 1 pagina met ingesloten bestand(en) in de EmbeddedFiles-naamboom (zoals Factur-X/ZUGFeRD). */
    fun pdfWith(vararg files: Pair<String, ByteArray>): ByteArray = PDDocument().use { doc ->
        doc.addPage(PDPage())
        val specs = files.associate { (name, bytes) ->
            val ef = PDEmbeddedFile(doc, ByteArrayInputStream(bytes))
            ef.subtype = if (name.endsWith(".xml")) "text/xml" else "application/octet-stream"
            ef.size = bytes.size
            name to PDComplexFileSpecification().apply { file = name; fileUnicode = name; embeddedFile = ef }
        }
        val tree = PDEmbeddedFilesNameTreeNode().apply { names = specs }
        doc.documentCatalog.names = PDDocumentNameDictionary(doc.documentCatalog).apply { embeddedFiles = tree }
        ByteArrayOutputStream().also { doc.save(it) }.toByteArray()
    }
}
