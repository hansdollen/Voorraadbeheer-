// implements: [S3, A4, A5, DR4, DR6, DR8, AC40, AC42, T22] — conceptstaat van een factuur: badges, boekbaar, wijzigingen, somcontrole, omrekening
import { badge, blockers, conversionText, fromDetail, sumState, toUpdate, DraftLine } from './review-model';
import type { InvoiceDetail } from './review-model';

const line = (over: Partial<InvoiceDetail['lines'][number]> = {}): InvoiceDetail['lines'][number] => ({
  id: 'l' + (over.lineNo ?? 1), lineNo: 1, rawDescription: 'Nitril handschoen M', supplierSku: 'A1', quantity: '5', unitRaw: 'doos',
  unitPriceCents: 1000, discountCents: 0, lineTotalCents: 5000, vatRate: '21', lineType: 'product', productId: 'p1', productName: 'Nitril M',
  productStockUnit: 'stuk', matchStatus: 'auto_sku', aiConfidence: null, unitsPerPack: '100', editedByUser: false, preselected: true, ...over,
});
const detail = (lines = [line()], over: Partial<InvoiceDetail> = {}): InvoiceDetail => ({
  id: 'i1', status: 'needs_review', version: 3, supplierId: 's1', supplierName: 'Henry Schein', invoiceNumber: 'F-1', invoiceDate: '2026-11-03',
  totalExclCents: 5000, vatCents: 1050, totalInclCents: 6050, isCreditNote: false, sumCheck: 'ok', currency: 'EUR', duplicateHints: [],
  file: { url: 'https://files.voorraad.test/x', expiresAt: '2026-11-03T10:05:00Z', mime: 'application/pdf' }, createdAt: '2026-11-03T10:00:00Z',
  lines, ...over,
});

describe('badge (DR6)', () => {
  it('auto, AI met percentage, nieuw, bevestigd, genegeerd, geen', () => {
    const d = fromDetail(detail([
      line({ lineNo: 1, matchStatus: 'auto_sku' }),
      line({ lineNo: 2, matchStatus: 'ai_suggested', aiConfidence: '0.82' }),
      line({ lineNo: 3, matchStatus: 'new_product' }),
      line({ lineNo: 4, matchStatus: 'confirmed' }),
      line({ lineNo: 5, matchStatus: 'ignored', productId: null }),
      line({ lineNo: 6, matchStatus: null, productId: null }),
    ]));
    expect(d.lines.map(badge)).toEqual(['auto', 'AI 82%', 'nieuw', 'bevestigd', 'genegeerd', null]);
  });
});

describe('blockers (AC40, AC42)', () => {
  it('klaar: auto met aantal per verpakking -> geen blokkades', () => {
    expect(blockers(fromDetail(detail()))).toEqual([]);
  });

  it('AC56: productregel zonder product; AI < 0,60 niet voorgeselecteerd; zonder per verpakking; aantal 0', () => {
    const d = fromDetail(detail([
      line({ lineNo: 1, productId: null, matchStatus: null }),
      line({ lineNo: 2, matchStatus: 'ai_suggested', aiConfidence: '0.55', preselected: false }),
      line({ lineNo: 3, unitsPerPack: null }),
      line({ lineNo: 4, quantity: '0' }),
      line({ lineNo: 5, lineType: 'shipping', productId: null, matchStatus: null, unitsPerPack: null }),
      line({ lineNo: 6, matchStatus: 'ai_suggested', aiConfidence: '0.60', preselected: true }),
    ]));
    expect(blockers(d)).toEqual([
      'Regel 1 heeft nog geen product',
      'Regel 2 heeft nog geen product',
      'Regel 3: vul aantal per verpakking in',
      'Regel 4: vul het aantal in',
    ]);
  });

  it('genegeerde regel en nieuw product met naam/categorie/eenheid zijn klaar', () => {
    const d = fromDetail(detail([line({ lineNo: 1, productId: null, matchStatus: null }), line({ lineNo: 2, productId: null, matchStatus: null })]));
    d.lines[0]!.ignored = true;
    d.lines[1]!.newProduct = { name: 'Gaas', categoryId: 'c1', stockUnit: 'stuk' };
    expect(blockers(d)).toEqual([]);
    d.lines[1]!.newProduct = { name: 'Gaas', categoryId: null, stockUnit: 'stuk' };
    expect(blockers(d)).toEqual(['Regel 2: kies een categorie voor het nieuwe product']);
  });
});

describe('toUpdate (A4): alleen gewijzigde regels, met versie', () => {
  it('ongewijzigd -> geen regels', () => {
    const det = detail();
    expect(toUpdate(fromDetail(det), det)).toEqual({ version: 3, lines: [] });
  });

  it('"5.000" van de server en "5" in het concept zijn gelijk -> geen wijziging', () => {
    const det = detail([line({ quantity: '5.000', unitsPerPack: '100.000' })]);
    const d = fromDetail(det);
    d.lines[0]!.quantity = '5';
    d.lines[0]!.unitsPerPack = '100';
    expect(toUpdate(d, det).lines).toEqual([]);
  });

  it('AI-voorstel onder de drempel bevestigen (zelfde product) -> productId mee', () => {
    const det = detail([line({ matchStatus: 'ai_suggested', aiConfidence: '0.4', preselected: false })]);
    const d = fromDetail(det);
    d.lines[0]!.matchStatus = 'confirmed';
    expect(toUpdate(d, det).lines).toEqual([{ lineNo: 1, productId: 'p1' }]);
  });

  it('aantal, per verpakking, product kiezen, negeren, nieuw product, toegevoegde regel', () => {
    const det = detail([
      line({ lineNo: 1 }),
      line({ lineNo: 2, matchStatus: 'ai_suggested', aiConfidence: '0.4', preselected: false }),
      line({ lineNo: 3, productId: null, matchStatus: null }),
      line({ lineNo: 4, productId: null, matchStatus: null }),
    ]);
    const d = fromDetail(det);
    d.lines[0]!.quantity = '6';
    d.lines[0]!.unitsPerPack = '50';
    d.lines[1]!.product = { id: 'p9', name: 'Ander', stockUnit: 'stuk' };
    d.lines[1]!.matchStatus = 'confirmed';
    d.lines[2]!.ignored = true;
    d.lines[3]!.newProduct = { name: 'Gaas', categoryId: 'c1', stockUnit: 'stuk' };
    d.lines.push({ ...d.lines[0]!, lineNo: 5, added: true, description: 'Korting', lineType: 'discount', lineTotalCents: -500, product: null, quantity: '1', unitsPerPack: null });
    expect(toUpdate(d, det)).toEqual({
      version: 3,
      lines: [
        { lineNo: 1, quantity: '6', unitsPerPack: '50' },
        { lineNo: 2, productId: 'p9' },
        { lineNo: 3, ignore: true },
        { lineNo: 4, newProduct: { name: 'Gaas', categoryId: 'c1', stockUnit: 'stuk' } },
        { add: true, description: 'Korting', quantity: '1', unitPriceCents: 1000, lineTotalCents: -500, lineType: 'discount' },
      ],
    });
  });
});

describe('sumState (DR4)', () => {
  it('ok binnen tolerantie (1 ct per regel, max 5), mismatch met verschil, unknown zonder totaal of met leeg regeltotaal', () => {
    const d = fromDetail(detail([line({ lineTotalCents: 5001 })]));
    expect(sumState(d)).toEqual({ state: 'ok', diffCents: 1 });
    d.lines[0]!.lineTotalCents = 5002;
    expect(sumState(d)).toEqual({ state: 'mismatch', diffCents: 2 });
    d.lines[0]!.lineTotalCents = null;
    expect(sumState(d).state).toBe('unknown');
    const e = fromDetail(detail([line()], { totalExclCents: null }));
    expect(sumState(e).state).toBe('unknown');
  });

  it('tolerantie maximaal 5 ct, ook bij 8 regels', () => {
    const lines = Array.from({ length: 8 }, (_, i) => line({ lineNo: i + 1, lineTotalCents: 625 }));
    const d = fromDetail(detail(lines, { totalExclCents: 4994 }));
    expect(sumState(d)).toEqual({ state: 'mismatch', diffCents: 6 });
    d.totalExclCents = 4995;
    expect(sumState(d)).toEqual({ state: 'ok', diffCents: 5 });
  });
});

describe('conversionText (DR8, live omrekening)', () => {
  it('AC56: "5 doos × 100 = 500 stuk"; decimalen nl; zonder gegevens null', () => {
    const d = fromDetail(detail([line()]));
    expect(conversionText(d.lines[0]!)).toBe('5 doos × 100 = 500 stuk');
    d.lines[0]!.quantity = '2.5';
    d.lines[0]!.unitsPerPack = '12';
    expect(conversionText(d.lines[0]!)).toBe('2,5 doos × 12 = 30 stuk');
    d.lines[0]!.quantity = '0.1';
    d.lines[0]!.unitsPerPack = '3';
    expect(conversionText(d.lines[0]!)).toBe('0,1 doos × 3 = 0,3 stuk');
    d.lines[0]!.unitsPerPack = null;
    expect(conversionText(d.lines[0]!)).toBeNull();
  });

  it('nieuw product: eenheid uit het nieuwe product; zonder unitRaw "verpakking"', () => {
    const d = fromDetail(detail([line({ productId: null, matchStatus: null, unitRaw: null })]));
    d.lines[0]!.newProduct = { name: 'Gaas', categoryId: 'c1', stockUnit: 'stuk' };
    d.lines[0]!.unitsPerPack = '10';
    expect(conversionText(d.lines[0]! as DraftLine)).toBe('5 verpakking × 10 = 50 stuk');
  });
});
