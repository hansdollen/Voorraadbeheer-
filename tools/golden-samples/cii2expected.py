# implements: [T19, N7] — voorbereiding golden set met publieke en fictieve voorbeeldfacturen (geen echte facturen van de praktijk)
"""Converteer ingebedde ZUGFeRD/Factur-X CII-XML naar verwachte JSON in de vorm van schema-v1."""
import sys, json, xml.etree.ElementTree as ET
from decimal import Decimal, ROUND_HALF_UP
from pypdf import PdfReader

def ln(e): return e.tag.rsplit('}', 1)[-1]
def kids(e, name): return [c for c in e if ln(c) == name]
def kid(e, name):
    k = kids(e, name); return k[0] if k else None
def find(e, *path):
    """eerste afstammeling via pad van local-names (elk niveau willekeurige diepte)"""
    cur = [e]
    for p in path:
        nxt = []
        for c in cur:
            nxt += [d for d in c.iter() if ln(d) == p and d is not c]
        if not nxt: return None
        cur = nxt
    return cur[0]
def txt(e, *path):
    x = find(e, *path) if path else e
    return x.text.strip() if x is not None and x.text else None
def first(*xs):
    return next((x for x in xs if x is not None), None)
def cents(s):
    return None if s is None else int((Decimal(s) * 100).quantize(Decimal(1), ROUND_HALF_UP))

def main(pdf, out):
    r = PdfReader(pdf)
    xml = next(v[0] for k, v in r.attachments.items() if k.lower().endswith('.xml'))
    root = ET.fromstring(xml)
    doc = first(find(root, 'ExchangedDocument'), find(root, 'HeaderExchangedDocument'))
    type_code = txt(doc, 'TypeCode')
    d = txt(doc, 'IssueDateTime', 'DateTimeString')
    date = f"{d[0:4]}-{d[4:6]}-{d[6:8]}" if d else None
    seller = find(root, 'SellerTradeParty')
    vat = None
    for reg in [x for x in seller.iter() if ln(x) == 'SpecifiedTaxRegistration']:
        i = kid(reg, 'ID')
        if i is not None and i.get('schemeID') == 'VA': vat = i.text.strip()
    settle = first(find(root, 'ApplicableHeaderTradeSettlement'), find(root, 'ApplicableSupplyChainTradeSettlement'))
    currency = txt(settle, 'InvoiceCurrencyCode')
    summ = first(find(settle, 'SpecifiedTradeSettlementHeaderMonetarySummation'), find(settle, 'SpecifiedTradeSettlementMonetarySummation'))
    def amt(name):
        vals = [x for x in summ if ln(x) == name]
        for v in vals:
            if v.get('currencyID') in (None, currency): return cents(v.text.strip())
        return cents(vals[0].text.strip()) if vals else None
    lines = []
    for li in [x for x in root.iter() if ln(x) == 'IncludedSupplyChainTradeLineItem']:
        prod = find(li, 'SpecifiedTradeProduct')
        net = find(li, 'NetPriceProductTradePrice')
        bq = find(li, 'BilledQuantity')
        basis = txt(net, 'BasisQuantity') if net is not None else None
        up = txt(net, 'ChargeAmount') if net is not None else None
        if up and basis and Decimal(basis) not in (0, 1):
            up = str(Decimal(up) / Decimal(basis))
        lines.append({
            "line_no": len(lines) + 1,
            "description": txt(prod, 'Name'),
            "supplier_sku": txt(prod, 'SellerAssignedID'),
            "quantity": float(Decimal(bq.text.strip())) if bq is not None else None,
            "unit": bq.get('unitCode') if bq is not None else None,
            "unit_price_cents": cents(up),
            "discount_cents": None,
            "line_total_cents": cents(txt(li, 'LineTotalAmount')),
            "_gross": None,
            "vat_rate": float(Decimal(txt(li, 'RateApplicablePercent') or txt(li, 'ApplicablePercent') or '0')),
            "line_type": "product",
        })
    for l in lines:
        l.pop("_gross")
        if None not in (l["quantity"], l["unit_price_cents"], l["line_total_cents"]):
            d = int((Decimal(str(l["quantity"])) * l["unit_price_cents"]).quantize(Decimal(1), ROUND_HALF_UP)) - l["line_total_cents"]  # DR4: half-up
            if d > 0: l["discount_cents"] = d
    # kopniveau-toeslagen/kortingen als eigen regels (conventie schema-v1: korting = negatief regeltotaal)
    for ac in [x for x in settle if ln(x) == 'SpecifiedTradeAllowanceCharge']:
        charge = txt(ac, 'ChargeIndicator', 'Indicator') == 'true'
        a = cents(txt(ac, 'ActualAmount'))
        reason = txt(ac, 'Reason') or ('Toeslag' if charge else 'Korting')
        lines.append({"line_no": len(lines) + 1, "description": reason, "supplier_sku": None, "quantity": None, "unit": None,
                      "unit_price_cents": None, "discount_cents": None, "line_total_cents": a if charge else -a,
                      "vat_rate": float(Decimal(txt(ac, 'RateApplicablePercent') or '0')),
                      "line_type": ("shipping" if 'versand' in reason.lower() or 'fracht' in reason.lower() or 'transport' in reason.lower() else "other") if charge else "discount"})
    for sc in [x for x in settle if ln(x) == 'SpecifiedLogisticsServiceCharge']:
        lines.append({"line_no": len(lines) + 1, "description": txt(sc, 'Description') or 'Versand', "supplier_sku": None, "quantity": None, "unit": None,
                      "unit_price_cents": None, "discount_cents": None, "line_total_cents": cents(txt(sc, 'AppliedAmount')), "vat_rate": None, "line_type": "shipping"})
    exp = {
        "supplier_name": txt(seller, 'Name'), "supplier_vat": vat, "invoice_number": txt(doc, 'ID'),
        "invoice_date": date, "is_credit_note": type_code == '381', "currency": currency,
        "total_excl_cents": first(amt('TaxBasisTotalAmount'), amt('LineTotalAmount')), "vat_cents": amt('TaxTotalAmount'), "total_incl_cents": amt('GrandTotalAmount'),
        "lines": lines,
    }
    tot = [l["line_total_cents"] for l in lines]
    diff = None if None in tot or exp["total_excl_cents"] is None else sum(tot) - exp["total_excl_cents"]
    meta = {"source_type_code": type_code, "pages": len(r.pages), "expected_sum_diff_cents": diff}
    json.dump({"_meta": meta, **exp}, open(out, 'w'), ensure_ascii=False, indent=1)
    print(f"{out.split('/')[-1]}: type={type_code} pages={len(r.pages)} lines={len(lines)} excl={exp['total_excl_cents']} sumdiff={diff} seller={exp['supplier_name']!r}")

main(sys.argv[1], sys.argv[2])
