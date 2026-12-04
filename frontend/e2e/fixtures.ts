// implements: [AC58, T24] — geldige eenpagina-PDF met echte xref (de server valideert met PDFBox); salt maakt elke upload uniek (sha-blokkade)
export function makePdf(salt: string): Buffer {
  const objs = [
    '<< /Type /Catalog /Pages 2 0 R >>',
    '<< /Type /Pages /Kids [3 0 R] /Count 1 >>',
    '<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Contents 4 0 R /Resources << /Font << /F1 5 0 R >> >> >>',
    (() => { const s = `BT /F1 14 Tf 72 760 Td (Factuur ${salt}) Tj ET`; return `<< /Length ${s.length} >>\nstream\n${s}\nendstream`; })(),
    '<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>',
  ];
  let out = '%PDF-1.4\n';
  const offsets: number[] = [];
  objs.forEach((o, i) => { offsets.push(out.length); out += `${i + 1} 0 obj\n${o}\nendobj\n`; });
  const xref = out.length;
  out += `xref\n0 ${objs.length + 1}\n0000000000 65535 f \n`;
  for (const off of offsets) out += `${String(off).padStart(10, '0')} 00000 n \n`;
  out += `trailer\n<< /Size ${objs.length + 1} /Root 1 0 R >>\nstartxref\n${xref}\n%%EOF\n`;
  return Buffer.from(out, 'latin1');
}

export interface DocLine { description: string; sku: string | null; qty: number; unit: string | null; priceCents: number; type?: string; match?: { productId: string; confidence: number } }
/** Antwoord van de (nep-)AI in schema-v1; totalen volgen uit de regels zodat de som klopt tenzij de test iets anders vraagt. */
export function invoiceDoc(o: { number: string; lines: DocLine[]; totalExclCents?: number }) {
  const sum = o.lines.reduce((s, l) => s + Math.round(l.qty * l.priceCents), 0);
  const excl = o.totalExclCents ?? sum;
  return {
    supplier_name: 'Henry Schein Dental', supplier_vat: 'NL001234567B01', invoice_number: o.number, invoice_date: '2026-11-10', is_credit_note: false, currency: 'EUR',
    total_excl_cents: excl, vat_cents: Math.round(excl * 0.21), total_incl_cents: excl + Math.round(excl * 0.21),
    lines: o.lines.map((l, i) => ({
      line_no: i + 1, description: l.description, supplier_sku: l.sku, quantity: l.qty, unit: l.unit, unit_price_cents: l.priceCents, discount_cents: 0,
      line_total_cents: Math.round(l.qty * l.priceCents), vat_rate: 21, line_type: l.type ?? 'product', category_suggestion: null,
      product_match: { product_id: l.match?.productId ?? null, confidence: l.match?.confidence ?? 0 },
    })),
    warnings: [],
  };
}
