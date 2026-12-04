// implements: [S3, A3, A4, A5, A6, A7, AC40, AC42, ux.error_ux, ux.a11y, T22] — factuur controleren: viewer, regels, somcontrole, boeken/afwijzen/terugdraaien
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ReviewPage } from './review.page';
import { AuthService } from '../auth/auth.service';
import { saveDraft } from './draft-store';

const flushAll = () => new Promise((r) => setTimeout(r, 0));
const line = (over: Record<string, unknown> = {}) => ({
  id: 'l1', lineNo: 1, rawDescription: 'Nitril handschoen M', supplierSku: 'A1', quantity: '5', unitRaw: 'doos', unitPriceCents: 1000,
  discountCents: 0, lineTotalCents: 5000, vatRate: '21', lineType: 'product', productId: 'p1', productName: 'Nitril M', productStockUnit: 'stuk',
  matchStatus: 'auto_sku', aiConfidence: null, unitsPerPack: '100', editedByUser: false, preselected: true, ...over,
});
const detail = (over: Record<string, unknown> = {}) => ({
  id: 'i1', status: 'needs_review', version: 3, supplierId: 's1', supplierName: 'Henry Schein', invoiceNumber: 'F-1001', invoiceDate: '2026-11-03',
  totalExclCents: 5000, vatCents: 1050, totalInclCents: 6050, isCreditNote: false, sumCheck: 'ok', currency: 'EUR', duplicateHints: [],
  file: { url: 'https://files.voorraad.test/x.pdf?sig=1', expiresAt: '2026-11-03T10:05:00Z', mime: 'application/pdf' }, createdAt: '2026-11-03T10:00:00Z',
  lines: [line()], ...over,
});
const btn = (el: HTMLElement, text: string) => [...el.querySelectorAll('button')].find((b) => b.textContent?.trim().startsWith(text)) as HTMLButtonElement | undefined;

describe('S3 factuur controleren', () => {
  let http: HttpTestingController;
  beforeEach(() => {
    sessionStorage.clear();
    TestBed.configureTestingModule({ providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()] });
    http = TestBed.inject(HttpTestingController);
    TestBed.inject(AuthService).session.set({ userId: 'u', practiceId: 'p', role: 'R2', mfaPending: false });
  });

  async function open(d: Record<string, unknown> = detail()) {
    const f = TestBed.createComponent(ReviewPage);
    f.componentRef.setInput('id', 'i1');
    await f.whenStable();
    http.expectOne('/api/invoices/i1').flush(d);
    await flushAll();
    await f.whenStable();
    return { f, el: f.nativeElement as HTMLElement };
  }
  async function settle(f: { whenStable(): Promise<unknown> }) {
    await flushAll();
    await f.whenStable();
  }
  function input(el: HTMLElement, sel: string, value: string) {
    const i = el.querySelector(sel) as HTMLInputElement;
    i.value = value;
    i.dispatchEvent(new Event('input'));
    i.dispatchEvent(new Event('change'));
  }

  it('kop, regels, badge, somcontrole ok, PDF-viewer met titel', async () => {
    const { el } = await open();
    expect(el.querySelector('h1')?.textContent).toContain('F-1001');
    expect(el.textContent).toContain('Henry Schein');
    expect(el.textContent).toContain('3-11-2026');
    expect(el.textContent?.replace(/\s/g, ' ')).toContain('€ 60,50');
    expect(el.querySelector('.badge-match')?.textContent).toContain('auto');
    expect(el.querySelector('.sumbar')?.textContent).toContain('Totaal klopt');
    const frame = el.querySelector('iframe') as HTMLIFrameElement;
    expect(frame.getAttribute('src')).toBe('https://files.voorraad.test/x.pdf?sig=1');
    expect(frame.getAttribute('title')).toContain('Factuur');
    expect(frame.getAttribute('referrerpolicy')).toBe('no-referrer');
  });

  it('foto: afbeelding met alt en zoomknoppen', async () => {
    const { f, el } = await open(detail({ file: { url: 'https://files.voorraad.test/y.jpg', expiresAt: 'x', mime: 'image/jpeg' } }));
    const img = el.querySelector('.viewer img') as HTMLImageElement;
    expect(img.getAttribute('alt')).toContain('Factuur');
    btn(el, 'Inzoomen')!.click();
    await settle(f);
    expect(el.querySelector('.viewer')?.getAttribute('data-zoom')).toBe('1.25');
  });

  it('AC55: bestands-URL die geen https is (bv. javascript:) wordt niet geladen', async () => {
    const pdf = await open(detail({ file: { url: 'javascript:alert(1)', expiresAt: 'x', mime: 'application/pdf' } }));
    expect(pdf.el.querySelector('iframe')?.getAttribute('src') ?? null).toBeNull();
    pdf.f.destroy();
    const img = await open(detail({ file: { url: 'javascript:alert(1)', expiresAt: 'x', mime: 'image/png' } }));
    expect(img.el.querySelector('.viewer img')).toBeNull();
  });

  it('AC55: omschrijving met HTML wordt letterlijk getoond, geen element of script (Angular-escaping)', async () => {
    const evil = '<img src=x onerror=alert(1)>';
    const { el } = await open(detail({ lines: [line({ rawDescription: evil })], supplierName: '<b>x</b>' }));
    const cell = el.querySelector('table.lines tbody tr td:nth-child(2)') as HTMLElement;
    expect(cell.textContent).toContain(evil);
    expect(el.querySelector('table.lines img')).toBeNull();
    expect(el.querySelector('.head-data b')).toBeNull();
  });

  it('somcontrole mismatch en onbekend; duplicaat-waarschuwing met link', async () => {
    const { el } = await open(detail({ totalExclCents: 4990, sumCheck: 'mismatch', duplicateHints: [{ id: 'old', invoiceNumber: 'F-1001', invoiceDate: '2026-11-01', status: 'booked' }] }));
    expect(el.querySelector('.sumbar')?.textContent?.replace(/\s/g, ' ')).toContain('Totaal wijkt € 0,10 af');
    expect(el.querySelector('.sumbar')?.getAttribute('data-state')).toBe('mismatch');
    const dup = el.querySelector('.duplicate') as HTMLElement;
    expect(dup.textContent).toContain('F-1001');
    expect(dup.querySelector('a')?.getAttribute('href')).toBe('/facturen/old');
  });

  it('boeken uit tot elke productregel gekoppeld of genegeerd is; blokkades zichtbaar', async () => {
    const { f, el } = await open(detail({ lines: [line({ productId: null, productName: null, matchStatus: null })] }));
    expect(btn(el, 'Boeken')!.disabled).toBe(true);
    expect(el.textContent).toContain('Regel 1 heeft nog geen product');
    (el.querySelector('input[type=checkbox].ignore') as HTMLInputElement).click();
    await settle(f);
    expect(btn(el, 'Boeken')!.disabled).toBe(false);
  });

  it('AC56: aantal en per verpakking wijzigen: live omrekening, concept lokaal bewaard; boeken = eerst opslaan (versie), dan boeken', async () => {
    const { f, el } = await open();
    input(el, '#qty-1', '6');
    input(el, '#upp-1', '50');
    await settle(f);
    expect(el.textContent).toContain('6 doos × 50 = 300 stuk');
    expect(sessionStorage.getItem('voorraad.concept.i1')).toContain('"version":3');
    btn(el, 'Boeken')!.click();
    await settle(f);
    const put = http.expectOne({ method: 'PUT', url: '/api/invoices/i1/lines' });
    expect(put.request.body).toEqual({ version: 3, lines: [{ lineNo: 1, quantity: '6', unitsPerPack: '50' }] });
    put.flush(detail({ version: 4, lines: [line({ quantity: '6', unitsPerPack: '50', lineTotalCents: 5000 })] }));
    await settle(f);
    const book = http.expectOne({ method: 'POST', url: '/api/invoices/i1/book' });
    expect(book.request.body).toEqual({ confirmMismatch: false });
    book.flush(detail({ status: 'booked', version: 5 }));
    await settle(f);
    http.match((q) => q.url === '/api/invoices' && q.params.get('status') === 'needs_review').forEach((r) => r.flush({ items: [], page: 0, size: 25, total: 0 }));
    await settle(f);
    expect(el.querySelector('[role=status]')?.textContent).toContain('Geboekt');
    expect(sessionStorage.getItem('voorraad.concept.i1')).toBeNull();
  });

  it('ongeldig aantal -> foutmelding bij het veld en boeken uit', async () => {
    const { f, el } = await open();
    input(el, '#qty-1', 'abc');
    await settle(f);
    expect(el.querySelector('#qty-1')?.getAttribute('aria-invalid')).toBe('true');
    expect(el.querySelector('#qty-1-fout')?.textContent).toContain('Vul een getal in');
    expect(btn(el, 'Boeken')!.disabled).toBe(true);
  });

  it('verschil in totaal -> bevestigingsdialoog met bedrag; bevestigen boekt met confirmMismatch', async () => {
    const { f, el } = await open(detail({ totalExclCents: 4990, sumCheck: 'mismatch' }));
    btn(el, 'Boeken')!.click();
    await settle(f);
    const dlg = el.querySelector('[role=dialog]') as HTMLElement;
    expect(dlg.getAttribute('aria-modal')).toBe('true');
    expect(dlg.textContent?.replace(/\s/g, ' ')).toContain('Totaal wijkt € 0,10 af');
    http.expectNone({ method: 'POST', url: '/api/invoices/i1/book' });
    btn(dlg, 'Toch boeken')!.click();
    await settle(f);
    expect(http.expectOne({ method: 'POST', url: '/api/invoices/i1/book' }).request.body).toEqual({ confirmMismatch: true });
  });

  it('409 bij opslaan -> melding "Iemand anders..." met Herladen; herladen haalt de factuur opnieuw op', async () => {
    const { f, el } = await open();
    input(el, '#qty-1', '7');
    await settle(f);
    btn(el, 'Boeken')!.click();
    await settle(f);
    http.expectOne({ method: 'PUT', url: '/api/invoices/i1/lines' }).flush(
      { status: 409, code: 'conflict', message: 'Iemand anders heeft deze factuur gewijzigd — herladen' }, { status: 409, statusText: 'x' });
    await settle(f);
    expect(el.querySelector('[role=alert]')?.textContent).toContain('Iemand anders heeft deze factuur gewijzigd');
    http.expectNone({ method: 'POST', url: '/api/invoices/i1/book' });
    btn(el, 'Herladen')!.click();
    await settle(f);
    http.expectOne('/api/invoices/i1').flush(detail({ version: 4 }));
  });

  it('afwijzen: reden verplicht; daarna POST reject', async () => {
    const { f, el } = await open();
    btn(el, 'Afwijzen')!.click();
    await settle(f);
    const dlg = el.querySelector('[role=dialog]') as HTMLElement;
    btn(dlg, 'Afwijzen')!.click();
    await settle(f);
    expect(dlg.querySelector('[role=alert]')?.textContent).toContain('Vul een reden in');
    http.expectNone((q) => q.url.endsWith('/reject'));
    input(dlg, 'textarea', 'Geen factuur van ons');
    btn(dlg, 'Afwijzen')!.click();
    await settle(f);
    expect(http.expectOne({ method: 'POST', url: '/api/invoices/i1/reject' }).request.body).toEqual({ reason: 'Geen factuur van ons' });
  });

  it('AC57: geboekt: alleen lezen; terugdraaien alleen voor praktijkhouder, dialoog noemt het effect', async () => {
    const r2 = await open(detail({ status: 'booked' }));
    expect(r2.el.querySelector('#qty-1')).toBeNull();
    expect(btn(r2.el, 'Boeken')).toBeUndefined();
    expect(btn(r2.el, 'Terugdraaien')).toBeUndefined();
    r2.f.destroy();
    TestBed.inject(AuthService).session.set({ userId: 'u', practiceId: 'p', role: 'R1', mfaPending: false });
    const { f, el } = await open(detail({ status: 'booked' }));
    btn(el, 'Terugdraaien')!.click();
    await settle(f);
    const dlg = el.querySelector('[role=dialog]') as HTMLElement;
    expect(dlg.textContent).toContain('tegengeboekt');
    input(dlg, 'textarea', 'Dubbel geboekt');
    btn(dlg, 'Terugdraaien')!.click();
    await settle(f);
    expect(http.expectOne({ method: 'POST', url: '/api/invoices/i1/reverse' }).request.body).toEqual({ reason: 'Dubbel geboekt' });
  });

  it('mislukt uitlezen: reden zichtbaar, afwijzen kan, geen regels bewerken', async () => {
    const { el } = await open(detail({ status: 'extraction_failed', extractionError: 'Het model weigerde deze factuur te lezen', lines: [] }));
    expect(el.textContent).toContain('Het model weigerde deze factuur te lezen');
    expect(btn(el, 'Afwijzen')).toBeDefined();
    expect(btn(el, 'Boeken')).toBeUndefined();
  });

  it('concept van vóór het verlopen van de sessie wordt hersteld (zelfde versie) met melding', async () => {
    saveDraft('i1', 3, [{ lineNo: 1, quantity: '9' }]);
    const { el } = await open();
    expect((el.querySelector('#qty-1') as HTMLInputElement).value).toBe('9');
    expect(el.textContent).toContain('Niet-opgeslagen wijzigingen hersteld');
  });
});
