// implements: [S2, S3, A1, A3, PA6, W14, AC151, AC153, T44] — e-factuur (los .xml): uploaden mag (max 5 MB), S3 toont kop en regels als tabel i.p.v. pdf
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ReviewPage } from './review.page';
import { InvoicesPage } from './invoices.page';
import { AuthService } from '../auth/auth.service';
import { MAX_XML_BYTES, prepareFile } from '../shared/upload-prep';

const flushAll = () => new Promise((r) => setTimeout(r, 0));
const file = (name: string, type: string, size: number) => {
  const f = new File([new Uint8Array(Math.min(size, 16))], name, { type });
  Object.defineProperty(f, 'size', { value: size });
  return f;
};
const never = async () => { throw new Error('mag niet aangeroepen worden'); };
const line = (n: number, over: Record<string, unknown> = {}) => ({
  id: `l${n}`, lineNo: n, rawDescription: `Artikel ${n}`, supplierSku: `SKU-${n}`, quantity: '2', unitRaw: 'C62', unitPriceCents: 4525,
  discountCents: 0, lineTotalCents: 9050, vatRate: '21', lineType: 'product', productId: 'p1', productName: 'Filtek', productStockUnit: 'stuk',
  matchStatus: 'confirmed', aiConfidence: null, unitsPerPack: '1', editedByUser: false, preselected: true, ...over,
});
const detail = () => ({
  id: 'i1', status: 'needs_review', version: 1, supplierId: 's1', supplierName: 'Dental Express B.V.', invoiceNumber: 'F2026-0042', invoiceDate: '2026-11-20',
  totalExclCents: 18100, vatCents: 3801, totalInclCents: 21901, isCreditNote: false, sumCheck: 'ok', currency: 'EUR', duplicateHints: [],
  file: { url: 'https://files.voorraad.test/x.xml?sig=1', expiresAt: '2026-11-20T10:05:00Z', mime: 'application/xml' }, createdAt: '2026-11-20T10:00:00Z',
  lines: [line(1), line(2, { rawDescription: 'Wattenrollen <b>nr. 2</b>', supplierSku: null, quantity: '3.5', unitPriceCents: 410, lineTotalCents: 1435 })],
});

describe('e-factuur (XML)', () => {
  it('AC151: .xml (ook zonder type) gaat door; 5 MB ok, 5 MB + 1 byte -> melding; andere typen noemen XML in de melding', async () => {
    for (const [name, type] of [['f.xml', 'application/xml'], ['f.XML', 'text/xml'], ['f.xml', '']] as const) {
      const f = file(name, type, 1000);
      expect(await prepareFile(f, never)).toEqual({ ok: true, file: f });
    }
    expect(MAX_XML_BYTES).toBe(5 * 1024 * 1024);
    expect(await prepareFile(file('f.xml', 'application/xml', MAX_XML_BYTES), never)).toMatchObject({ ok: true });
    expect(await prepareFile(file('f.xml', 'application/xml', MAX_XML_BYTES + 1), never)).toEqual({ ok: false, error: 'f.xml is groter dan 5 MB (e-factuur)' });
    expect(await prepareFile(file('f.txt', 'text/plain', 10), never)).toEqual({ ok: false, error: 'f.txt: alleen PDF, JPEG, PNG, iPhone-foto (HEIC) of e-factuur (XML)' });
  });

  it('AC151: bestandskiezer op S2 accepteert .xml', async () => {
    TestBed.configureTestingModule({ providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()] });
    TestBed.inject(AuthService).session.set({ userId: 'u', practiceId: 'p', role: 'R2', mfaPending: false });
    const f = TestBed.createComponent(InvoicesPage);
    f.detectChanges();
    const accept = (f.nativeElement as HTMLElement).querySelector('#bestand')!.getAttribute('accept')!;
    expect(accept.split(',')).toEqual(expect.arrayContaining(['application/pdf', '.xml', 'application/xml', 'text/xml']));
    // openstaande lijst-aanroepen niet beantwoorden: de test gaat alleen over het accept-attribuut
  });

  it('AC153: los .xml -> geen pdf-viewer of foto, maar kop en regels als tabel; HTML letterlijk; boeken blijft beschikbaar', async () => {
    sessionStorage.clear();
    TestBed.configureTestingModule({ providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()] });
    const http = TestBed.inject(HttpTestingController);
    TestBed.inject(AuthService).session.set({ userId: 'u', practiceId: 'p', role: 'R2', mfaPending: false });
    const f = TestBed.createComponent(ReviewPage);
    f.componentRef.setInput('id', 'i1');
    await f.whenStable();
    http.expectOne('/api/invoices/i1').flush(detail());
    await flushAll(); await f.whenStable();
    const el = f.nativeElement as HTMLElement;
    const viewer = el.querySelector('.viewer') as HTMLElement;
    expect(viewer.querySelector('iframe')).toBeNull();
    expect(viewer.querySelector('img')).toBeNull();
    expect(viewer.querySelector('h2')!.textContent).toContain('E-factuur (XML)');
    const head = viewer.querySelector('dl.einvoice-head')!.textContent!.replace(/\s+/g, ' ');
    expect(head).toContain('Dental Express B.V.');
    expect(head).toContain('F2026-0042');
    expect(head).toContain('20-11-2026');
    expect(head).toContain('€ 181,00');
    expect(head).toContain('€ 219,01');
    const rows = viewer.querySelectorAll('table.einvoice-lines tbody tr');
    expect(rows.length).toBe(2);
    expect(rows[0]!.textContent!.replace(/\s+/g, ' ')).toContain('SKU-1');
    expect(rows[1]!.textContent!.replace(/\s+/g, ' ')).toContain('3,5');
    expect(rows[1]!.textContent!.replace(/\s+/g, ' ')).toContain('€ 14,35');
    expect(rows[1]!.querySelector('b')).toBeNull();
    expect(rows[1]!.textContent).toContain('Wattenrollen <b>nr. 2</b>');
    expect(viewer.querySelector('caption')!.textContent).toContain('Regels uit de e-factuur');
    expect([...el.querySelectorAll('button')].some((b) => b.textContent!.trim().startsWith('Boeken'))).toBe(true);
  });
});
