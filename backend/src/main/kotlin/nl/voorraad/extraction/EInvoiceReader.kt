// implements: [PA6, TH17, N11, ai_extraction.port, AS34, AC148, AC149, AC150, T43] — e-factuur-XML (UBL 2.1, ZUGFeRD/Factur-X CII) lezen zonder AI; veilige parser
package nl.voorraad.extraction

import org.apache.pdfbox.Loader
import org.apache.pdfbox.pdmodel.common.COSObjectable
import org.apache.pdfbox.pdmodel.common.PDNameTreeNode
import org.apache.pdfbox.pdmodel.common.filespecification.PDComplexFileSpecification
import org.w3c.dom.Element
import org.w3c.dom.Node
import org.xml.sax.ErrorHandler
import org.xml.sax.SAXParseException
import tools.jackson.databind.json.JsonMapper
import tools.jackson.databind.node.ObjectNode
import java.io.ByteArrayInputStream
import java.math.BigDecimal
import java.math.RoundingMode
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

const val EINVOICE_MODEL = "einvoice-xml"
const val EINVOICE_FORMAT_VERSION = "xml-v1"
const val EINVOICE_MAX_BYTES = 5 * 1024 * 1024
const val EINVOICE_MAX_DEPTH = 64

sealed interface EInvoiceRead {
    /** Geen e-factuur aanwezig (pdf zonder ingesloten factuur-XML of een ander bestandstype): AI-pad. */
    data object None : EInvoiceRead

    /** Gelezen in de vorm van schema-v1 (zelfde JSON als de AI levert); gaat daarna door ExtractionValidator. */
    data class Found(val json: String, val format: String) : EInvoiceRead

    /** Wel XML, maar ongeldig, te groot, te diep of onveilig. Reden is eigen Nederlandse tekst. */
    data class Rejected(val reason: String) : EInvoiceRead
}

private class XmlRejected(val reason: String) : Exception(reason)

private const val BAD_NUMBER = "E-factuur (XML) bevat een ongeldig getal"

object EInvoiceReader {
    private val json = JsonMapper.builder().build()
    private val preferred = listOf("factur-x.xml", "zugferd-invoice.xml", "xrechnung.xml", "zugferd_invoice.xml")
    private const val TOO_BIG = "E-factuur (XML) is groter dan 5 MB"
    private const val UNREADABLE = "E-factuur (XML) kon niet worden gelezen (ongeldige of onveilige XML)"
    private const val NOT_EINVOICE = "Geen e-factuur (UBL 2.1 of ZUGFeRD/Factur-X)"

    fun read(bytes: ByteArray, mime: String): EInvoiceRead = when (mime) {
        "application/xml" -> fromXml(bytes) ?: EInvoiceRead.Rejected(NOT_EINVOICE)
        "application/pdf" -> fromPdf(bytes)
        else -> EInvoiceRead.None
    }

    /** null = geldige XML maar geen bekende e-factuur. */
    private fun fromXml(bytes: ByteArray): EInvoiceRead? {
        if (bytes.size > EINVOICE_MAX_BYTES) return EInvoiceRead.Rejected(TOO_BIG)
        val root = try {
            parse(bytes)
        } catch (e: XmlRejected) {
            return EInvoiceRead.Rejected(e.reason)
        }
        val ubl = root.namespaceURI?.startsWith("urn:oasis:names:specification:ubl:schema:xsd:") == true && root.localName in setOf("Invoice", "CreditNote")
        return try {
            when {
                ubl -> EInvoiceRead.Found(json.writeValueAsString(Ubl.map(root)), "UBL")
                root.localName in setOf("CrossIndustryInvoice", "CrossIndustryDocument") -> EInvoiceRead.Found(json.writeValueAsString(Cii.map(root)), "CII")
                else -> null
            }
        } catch (e: XmlRejected) {
            EInvoiceRead.Rejected(e.reason)
        }
    }

    private fun fromPdf(bytes: ByteArray): EInvoiceRead {
        val xml = try {
            Loader.loadPDF(bytes).use { doc ->
                val tree = doc.documentCatalog.names?.embeddedFiles ?: return EInvoiceRead.None
                val specs = linkedMapOf<String, PDComplexFileSpecification>()
                collect(tree, specs)
                val chosen = specs.entries.filter { it.key.lowercase().endsWith(".xml") }
                    .minByOrNull { preferred.indexOf(it.key.lowercase()).let { i -> if (i < 0) preferred.size else i } } ?: return EInvoiceRead.None
                val ef = chosen.value.embeddedFileUnicode ?: chosen.value.embeddedFile ?: return EInvoiceRead.None
                ef.createInputStream().use { it.readNBytes(EINVOICE_MAX_BYTES + 1) }
            }
        } catch (_: Exception) {
            return EInvoiceRead.None // pdf zelf onleesbaar: dat beoordeelt de AI-route / validatie
        }
        // fromXml weigert > 5 MB; readNBytes leest hoogstens 1 byte meer, nooit het hele (mogelijk enorme) ingesloten bestand
        return fromXml(xml) ?: EInvoiceRead.None
    }

    private fun <T : COSObjectable> collect(node: PDNameTreeNode<T>, out: MutableMap<String, T>) {
        node.names?.let { out.putAll(it) }
        node.kids?.forEach { collect(it, out) }
    }

    /** TH17: geen DOCTYPE, geen externe entities of DTD's, geen XInclude; diepte max 64. */
    private fun parse(bytes: ByteArray): Element {
        val f = DocumentBuilderFactory.newInstance()
        f.isNamespaceAware = true
        f.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
        f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        f.setFeature("http://xml.org/sax/features/external-general-entities", false)
        f.setFeature("http://xml.org/sax/features/external-parameter-entities", false)
        f.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
        f.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "")
        f.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "")
        // vangnet tegen stack-uitputting; de eigen grens van 64 wordt hieronder met een duidelijke melding gecontroleerd
        f.setAttribute("jdk.xml.maxElementDepth", "256")
        f.isXIncludeAware = false
        f.isExpandEntityReferences = false
        val builder = f.newDocumentBuilder()
        builder.setErrorHandler(object : ErrorHandler {
            override fun warning(e: SAXParseException) = Unit
            override fun error(e: SAXParseException) = throw e
            override fun fatalError(e: SAXParseException) = throw e
        })
        val root = try {
            builder.parse(ByteArrayInputStream(bytes)).documentElement
        } catch (_: Exception) {
            throw XmlRejected(UNREADABLE)
        }
        if (depth(root) > EINVOICE_MAX_DEPTH) throw XmlRejected("E-factuur (XML) is te diep genest (maximaal $EINVOICE_MAX_DEPTH niveaus)")
        return root
    }

    private fun depth(root: Element): Int {
        var max = 0
        val stack = ArrayDeque<Pair<Node, Int>>().apply { add(root to 1) }
        while (stack.isNotEmpty()) {
            val (n, d) = stack.removeLast()
            if (d > max) max = d
            var c = n.firstChild
            while (c != null) {
                if (c.nodeType == Node.ELEMENT_NODE) stack.add(c to d + 1)
                c = c.nextSibling
            }
        }
        return max
    }
}

/** DOM-hulpjes op local-name (namespaces verschillen per profiel/versie). */
private object X {
    fun kids(e: Element?, name: String): List<Element> {
        if (e == null) return emptyList()
        val out = mutableListOf<Element>()
        var c = e.firstChild
        while (c != null) {
            if (c is Element && c.localName == name) out += c
            c = c.nextSibling
        }
        return out
    }

    fun kid(e: Element?, name: String): Element? = kids(e, name).firstOrNull()

    /** Eerste afstammeling (documentvolgorde) via een pad van local-names; elk niveau op willekeurige diepte. */
    fun find(e: Element?, vararg path: String): Element? {
        var cur: List<Element> = listOfNotNull(e)
        for (p in path) {
            cur = cur.flatMap { descendants(it, p) }
            if (cur.isEmpty()) return null
        }
        return cur.first()
    }

    fun descendants(e: Element, name: String): List<Element> {
        val nl = e.getElementsByTagNameNS("*", name)
        return (0 until nl.length).map { nl.item(it) as Element }
    }

    fun txt(e: Element?, vararg path: String): String? {
        val x = if (path.isEmpty()) e else find(e, *path)
        return x?.textContent?.trim()?.ifEmpty { null }
    }

    /** Alleen gewone decimalen (max 14 cijfers voor en 6 na de komma): een exponent als 1E+400000000 zou een gigantisch getal opbouwen (TH17, N11). */
    private val PLAIN = Regex("^[+-]?\\d{1,14}(\\.\\d{1,6})?$")
    fun dec(s: String?): BigDecimal? = s?.let { if (PLAIN.matches(it)) BigDecimal(it) else throw XmlRejected(BAD_NUMBER) }
    fun cents(s: String?): Long? = dec(s)?.movePointRight(2)?.setScale(0, RoundingMode.HALF_UP)?.toLong()
    fun qty(d: BigDecimal?): BigDecimal? = d?.stripTrailingZeros()?.let { if (it.scale() < 0) it.setScale(0) else it }

    fun line(
        o: ObjectNode, no: Int, description: String?, sku: String?, quantity: BigDecimal?, unit: String?, unitPrice: Long?, discount: Long?,
        total: Long?, vat: BigDecimal?, type: String,
    ) {
        val l = o.withArray("lines").addObject()
        l.put("line_no", no)
        l.put("description", description)
        l.put("supplier_sku", sku)
        if (quantity == null) l.putNull("quantity") else l.put("quantity", qty(quantity))
        l.put("unit", unit)
        if (unitPrice == null) l.putNull("unit_price_cents") else l.put("unit_price_cents", unitPrice)
        if (discount == null) l.putNull("discount_cents") else l.put("discount_cents", discount)
        if (total == null) l.putNull("line_total_cents") else l.put("line_total_cents", total)
        if (vat == null) l.putNull("vat_rate") else l.put("vat_rate", qty(vat))
        l.put("line_type", type)
    }

    /** Korting per regel = aantal x stukprijs - regeltotaal, alleen als positief (zoals tools/golden-samples/cii2expected.py). */
    fun discounts(o: ObjectNode) {
        for (l in o.withArray("lines")) {
            val q = l["quantity"]; val p = l["unit_price_cents"]; val t = l["line_total_cents"]
            if (q.isNull || p.isNull || t.isNull) continue
            val d = q.decimalValue().multiply(BigDecimal.valueOf(p.longValue())).setScale(0, RoundingMode.HALF_UP).toLong() - t.longValue()
            if (d > 0) (l as ObjectNode).put("discount_cents", d)
        }
    }

    fun chargeType(charge: Boolean, reason: String): String {
        val r = reason.lowercase()
        return if (!charge) "discount" else if (listOf("versand", "fracht", "transport", "verzend", "shipping", "freight").any { it in r }) "shipping" else "other"
    }

    fun root(json: JsonMapper): ObjectNode = json.createObjectNode()
}

/** ZUGFeRD 1/2 en Factur-X (UN/CEFACT CII). Zelfde regels als tools/golden-samples/cii2expected.py. */
private object Cii {
    private val json = JsonMapper.builder().build()

    fun map(root: Element): ObjectNode {
        val doc = X.find(root, "ExchangedDocument") ?: X.find(root, "HeaderExchangedDocument")
        val typeCode = X.txt(doc, "TypeCode")
        val d = X.txt(doc, "IssueDateTime", "DateTimeString")
        val date = if (d != null && d.length >= 8 && d.take(8).all { it.isDigit() }) "${d.substring(0, 4)}-${d.substring(4, 6)}-${d.substring(6, 8)}" else null
        val seller = X.find(root, "SellerTradeParty")
        val vat = seller?.let { s -> X.descendants(s, "SpecifiedTaxRegistration").mapNotNull { X.kid(it, "ID") }.firstOrNull { it.getAttribute("schemeID") == "VA" }?.textContent?.trim() }
        val settle = X.find(root, "ApplicableHeaderTradeSettlement") ?: X.find(root, "ApplicableSupplyChainTradeSettlement")
        val currency = X.txt(settle, "InvoiceCurrencyCode")
        val summ = X.find(settle, "SpecifiedTradeSettlementHeaderMonetarySummation") ?: X.find(settle, "SpecifiedTradeSettlementMonetarySummation")
        fun amt(name: String): Long? {
            val vals = X.kids(summ, name)
            val v = vals.firstOrNull { it.getAttribute("currencyID").ifEmpty { null } in setOf(null, currency) } ?: vals.firstOrNull()
            return X.cents(v?.textContent?.trim())
        }
        val o = X.root(json)
        o.put("supplier_name", X.txt(seller, "Name"))
        o.put("supplier_vat", vat)
        o.put("invoice_number", X.txt(doc, "ID"))
        o.put("invoice_date", date)
        o.put("is_credit_note", typeCode == "381")
        o.put("currency", currency)
        (amt("TaxBasisTotalAmount") ?: amt("LineTotalAmount")).let { if (it == null) o.putNull("total_excl_cents") else o.put("total_excl_cents", it) }
        amt("TaxTotalAmount").let { if (it == null) o.putNull("vat_cents") else o.put("vat_cents", it) }
        amt("GrandTotalAmount").let { if (it == null) o.putNull("total_incl_cents") else o.put("total_incl_cents", it) }
        o.putArray("lines")
        var no = 0
        for (li in X.descendants(root, "IncludedSupplyChainTradeLineItem")) {
            val prod = X.find(li, "SpecifiedTradeProduct")
            val net = X.find(li, "NetPriceProductTradePrice")
            val bq = X.find(li, "BilledQuantity")
            val basis = X.dec(X.txt(net, "BasisQuantity"))
            var up = X.dec(X.txt(net, "ChargeAmount"))
            if (up != null && basis != null && basis.signum() != 0 && basis.compareTo(BigDecimal.ONE) != 0) up = up.divide(basis, 10, RoundingMode.HALF_UP)
            X.line(
                o, ++no, X.txt(prod, "Name"), X.txt(prod, "SellerAssignedID"), X.dec(bq?.textContent?.trim()), bq?.getAttribute("unitCode")?.ifEmpty { null },
                up?.movePointRight(2)?.setScale(0, RoundingMode.HALF_UP)?.toLong(), null, X.cents(X.txt(li, "LineTotalAmount")),
                X.dec(X.txt(li, "RateApplicablePercent") ?: X.txt(li, "ApplicablePercent")), "product",
            )
        }
        X.discounts(o)
        for (ac in X.kids(settle, "SpecifiedTradeAllowanceCharge")) {
            val charge = X.txt(ac, "ChargeIndicator", "Indicator") == "true"
            val a = X.cents(X.txt(ac, "ActualAmount"))
            val reason = X.txt(ac, "Reason") ?: if (charge) "Toeslag" else "Korting"
            X.line(o, ++no, reason, null, null, null, null, null, a?.let { if (charge) it else -it }, X.dec(X.txt(ac, "RateApplicablePercent") ?: "0"), X.chargeType(charge, reason))
        }
        for (sc in X.kids(settle, "SpecifiedLogisticsServiceCharge")) {
            X.line(o, ++no, X.txt(sc, "Description") ?: "Versand", null, null, null, null, null, X.cents(X.txt(sc, "AppliedAmount")), null, "shipping")
        }
        return o
    }
}

/** UBL 2.1 Invoice/CreditNote (EN 16931, NLCIUS/Peppol BIS). */
private object Ubl {
    private val json = JsonMapper.builder().build()

    fun map(root: Element): ObjectNode {
        val credit = root.localName == "CreditNote"
        val typeCode = X.txt(X.kid(root, "InvoiceTypeCode")) ?: X.txt(X.kid(root, "CreditNoteTypeCode"))
        val currency = X.txt(X.kid(root, "DocumentCurrencyCode"))
        val party = X.find(X.kid(root, "AccountingSupplierParty"), "Party")
        val name = X.txt(X.kid(party, "PartyName"), "Name") ?: X.txt(X.kid(party, "PartyLegalEntity"), "RegistrationName")
        val vat = X.txt(X.kid(party, "PartyTaxScheme"), "CompanyID")
        val total = X.kid(root, "LegalMonetaryTotal")
        fun money(e: Element?): Long? = X.cents(e?.textContent?.trim())
        val taxAmounts = X.kids(root, "TaxTotal").mapNotNull { X.kid(it, "TaxAmount") }
        val tax = taxAmounts.firstOrNull { it.getAttribute("currencyID").ifEmpty { null } in setOf(null, currency) } ?: taxAmounts.firstOrNull()
        val o = X.root(json)
        o.put("supplier_name", name)
        o.put("supplier_vat", vat)
        o.put("invoice_number", X.txt(X.kid(root, "ID")))
        o.put("invoice_date", X.txt(X.kid(root, "IssueDate")))
        o.put("is_credit_note", credit || typeCode == "381")
        o.put("currency", currency)
        money(X.kid(total, "TaxExclusiveAmount")).let { if (it == null) o.putNull("total_excl_cents") else o.put("total_excl_cents", it) }
        money(tax).let { if (it == null) o.putNull("vat_cents") else o.put("vat_cents", it) }
        money(X.kid(total, "TaxInclusiveAmount") ?: X.kid(total, "PayableAmount")).let { if (it == null) o.putNull("total_incl_cents") else o.put("total_incl_cents", it) }
        o.putArray("lines")
        var no = 0
        for (li in X.kids(root, "InvoiceLine") + X.kids(root, "CreditNoteLine")) {
            val q = X.kid(li, "InvoicedQuantity") ?: X.kid(li, "CreditedQuantity")
            val item = X.kid(li, "Item")
            val price = X.kid(li, "Price")
            val basis = X.dec(X.txt(X.kid(price, "BaseQuantity")))
            var up = X.dec(X.txt(X.kid(price, "PriceAmount")))
            if (up != null && basis != null && basis.signum() != 0 && basis.compareTo(BigDecimal.ONE) != 0) up = up.divide(basis, 10, RoundingMode.HALF_UP)
            X.line(
                o, ++no, X.txt(X.kid(item, "Name")) ?: X.txt(X.kid(item, "Description")), X.txt(X.kid(item, "SellersItemIdentification"), "ID"),
                X.dec(q?.textContent?.trim()), q?.getAttribute("unitCode")?.ifEmpty { null }, up?.movePointRight(2)?.setScale(0, RoundingMode.HALF_UP)?.toLong(),
                null, X.cents(X.txt(X.kid(li, "LineExtensionAmount"))), X.dec(X.txt(X.kid(item, "ClassifiedTaxCategory"), "Percent")), "product",
            )
        }
        X.discounts(o)
        for (ac in X.kids(root, "AllowanceCharge")) {
            val charge = X.txt(X.kid(ac, "ChargeIndicator")) == "true"
            val a = X.cents(X.txt(X.kid(ac, "Amount")))
            val reason = X.txt(X.kid(ac, "AllowanceChargeReason")) ?: if (charge) "Toeslag" else "Korting"
            X.line(o, ++no, reason, null, null, null, null, null, a?.let { if (charge) it else -it }, X.dec(X.txt(X.kid(ac, "TaxCategory"), "Percent")), X.chargeType(charge, reason))
        }
        return o
    }
}
