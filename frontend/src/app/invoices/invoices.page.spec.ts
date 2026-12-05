// implements: [S2, A1, A2, AC25, ux.a11y, T21] — facturenscherm: dropzone + foto maken, lijst met statuschips, verversen tijdens lezen
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { InvoicesPage, REFRESH_SCHEDULER, HEIC_CONVERTER } from './invoices.page';

const flushAll = () => new Promise((r) => setTimeout(r, 0));
const row = (over: Record<string, unknown> = {}) => ({
  id: 'i1', status: 'needs_review', supplierId: 's1', supplierName: 'Henry Schein', invoiceNumber: 'F-1001',
  invoiceDate: '2026-11-03', totalInclCents: 123456, isCreditNote: false, sumCheck: 'ok', createdAt: '2026-11-03T10:00:00Z', ...over,
});

describe('S2 facturen', () => {
  let http: HttpTestingController;
  let scheduled: (() => void)[];
  let cancelled: number;

  beforeEach(() => {
    scheduled = [];
    cancelled = 0;
    TestBed.configureTestingModule({
      providers: [
        provideRouter([]), provideHttpClient(), provideHttpClientTesting(),
        { provide: REFRESH_SCHEDULER, useValue: (_ms: number, fn: () => void) => { scheduled.push(fn); return () => cancelled++; } },
        { provide: HEIC_CONVERTER, useValue: async () => new Blob([new Uint8Array([0xff, 0xd8])], { type: 'image/jpeg' }) },
      ],
    });
    http = TestBed.inject(HttpTestingController);
  });

  async function open(items = [row()], total = items.length) {
    const f = TestBed.createComponent(InvoicesPage);
    await f.whenStable();
    http.expectOne((q) => q.url === '/api/invoices' && !q.params.has('status')).flush({ items, page: 0, size: 25, total });
    await flushAll();
    await f.whenStable();
    return { f, el: f.nativeElement as HTMLElement };
  }

  it('tabel: datum nl (3-11-2026), leverancier, nummer, bedrag in euro, chip met icoon + tekst, link naar controleren', async () => {
    const { el } = await open();
    const tr = el.querySelector('tbody tr') as HTMLElement;
    expect(tr.textContent).toContain('3-11-2026');
    expect(tr.textContent).toContain('Henry Schein');
    expect(tr.textContent).toContain('F-1001');
    expect(tr.textContent?.replace(/\s/g, ' ')).toContain('€ 1.234,56');
    const chip = tr.querySelector('.chip') as HTMLElement;
    expect(chip.textContent).toContain('Te controleren');
    expect(chip.querySelector('[aria-hidden=true]')?.textContent?.trim().length).toBeGreaterThan(0);
    expect(tr.querySelector('a')?.getAttribute('href')).toBe('/facturen/i1');
    expect(el.querySelector('table caption')).not.toBeNull();
    http.verify();
  });

  it('creditnota: bedrag negatief en label; onbekende velden -> streepje', async () => {
    const { el } = await open([row({ isCreditNote: true, totalInclCents: -5000, supplierName: null, invoiceNumber: null, invoiceDate: null, status: 'extraction_failed' })]);
    const tr = el.querySelector('tbody tr') as HTMLElement;
    expect(tr.textContent?.replace(/\s/g, ' ')).toContain('-€ 50,00');
    expect(tr.textContent).toContain('Creditnota');
    expect(tr.textContent).toContain('—');
  });

  it('lege lijst -> uitleg', async () => {
    const { el } = await open([]);
    expect(el.textContent).toContain('Nog geen facturen');
  });

  it('statusfilter: knop met aria-pressed, request met status, pagina terug naar 0', async () => {
    const { f, el } = await open(Array.from({ length: 25 }, (_, i) => row({ id: 'i' + i })), 30);
    ([...el.querySelectorAll('button')].find((b) => b.textContent?.includes('Volgende')) as HTMLButtonElement).click();
    http.expectOne((q) => q.url === '/api/invoices' && q.params.get('page') === '1').flush({ items: [row()], page: 1, size: 25, total: 30 });
    await flushAll();
    await f.whenStable();
    const btn = [...el.querySelectorAll('.filters button')].find((b) => b.textContent?.includes('Mislukt')) as HTMLButtonElement;
    btn.click();
    http.expectOne((q) => q.url === '/api/invoices' && q.params.get('status') === 'extraction_failed' && q.params.get('page') === '0').flush({ items: [], page: 0, size: 25, total: 0 });
    await flushAll();
    await f.whenStable();
    expect(btn.getAttribute('aria-pressed')).toBe('true');
  });

  it('paginering: volgende alleen als er meer zijn', async () => {
    const { f, el } = await open(Array.from({ length: 25 }, (_, i) => row({ id: 'i' + i })), 30);
    const next = [...el.querySelectorAll('button')].find((b) => b.textContent?.includes('Volgende')) as HTMLButtonElement;
    expect(next.disabled).toBe(false);
    next.click();
    http.expectOne((q) => q.url === '/api/invoices' && q.params.get('page') === '1').flush({ items: [row()], page: 1, size: 25, total: 30 });
    await flushAll();
    await f.whenStable();
    expect(next.disabled).toBe(true);
    expect(el.textContent).toContain('Pagina 2 van 2');
  });

  it('paginering: precies 25 -> 1 pagina, volgende uit', async () => {
    const { el } = await open(Array.from({ length: 25 }, (_, i) => row({ id: 'i' + i })), 25);
    expect(el.textContent).toContain('Pagina 1 van 1');
    expect(([...el.querySelectorAll('button')].find((b) => b.textContent?.includes('Volgende')) as HTMLButtonElement).disabled).toBe(true);
  });

  it('AC54: camera-invoer en bestandskeuze aanwezig en toegankelijk', async () => {
    const { el } = await open();
    const cam = el.querySelector('input#camera') as HTMLInputElement;
    expect(cam.getAttribute('accept')).toBe('image/*');
    expect(cam.getAttribute('capture')).toBe('environment');
    expect(el.querySelector('label[for=camera]')?.textContent).toContain('Foto maken');
    const pick = el.querySelector('input#bestand') as HTMLInputElement;
    expect(pick.multiple).toBe(true);
    expect(pick.getAttribute('accept')).toContain('application/pdf');
    expect(el.querySelector('label[for=bestand]')?.textContent).toContain('Bestand kiezen');
  });

  it('AC54: slepen: twee bestanden na elkaar; resultaat per bestand; duplicaat met link; lijst + teller ververst', async () => {
    const { f, el } = await open();
    const zone = el.querySelector('.dropzone') as HTMLElement;
    const a = new File(['%PDF-1.7'], 'a.pdf', { type: 'application/pdf' });
    const b = new File(['%PDF-1.7'], 'b.pdf', { type: 'application/pdf' });
    const drop = new Event('drop', { cancelable: true }) as Event & { dataTransfer: unknown };
    drop.dataTransfer = { files: [a, b] };
    zone.dispatchEvent(drop);
    expect(drop.defaultPrevented).toBe(true);
    await flushAll();
    http.expectOne({ method: 'POST', url: '/api/invoices' }).flush({ id: 'n1', status: 'uploaded' }, { status: 202, statusText: 'Accepted' });
    await flushAll();
    http.expectOne({ method: 'POST', url: '/api/invoices' }).flush(
      { status: 409, code: 'conflict', message: 'Deze factuur is al geüpload op 3-11-2026', ref: '/api/invoices/old1' }, { status: 409, statusText: 'x' });
    await flushAll();
    http.expectOne((q) => q.url === '/api/invoices' && q.params.get('status') === 'needs_review').flush({ items: [], page: 0, size: 25, total: 4 });
    http.expectOne((q) => q.url === '/api/invoices' && !q.params.has('status')).flush({ items: [row({ id: 'n1', status: 'uploaded' }), row()], page: 0, size: 25, total: 2 });
    await flushAll();
    await f.whenStable();
    const results = el.querySelector('[aria-live=polite].uploads') as HTMLElement;
    expect(results.textContent).toContain('a.pdf');
    expect(results.textContent).toContain('Geüpload, wordt gelezen');
    expect(results.textContent).toContain('Deze factuur is al geüpload op 3-11-2026');
    expect(results.querySelector('a[href="/facturen/old1"]')).not.toBeNull();
  });

  it('niet-toegestaan bestand -> melding, geen request', async () => {
    const { f, el } = await open();
    const input = el.querySelector('input#bestand') as HTMLInputElement;
    Object.defineProperty(input, 'files', { value: [new File(['x'], 'brief.docx', { type: 'application/msword' })] });
    input.dispatchEvent(new Event('change'));
    await flushAll();
    await f.whenStable();
    expect(el.querySelector('.uploads')?.textContent).toContain('brief.docx: alleen PDF, JPEG, PNG, iPhone-foto (HEIC) of e-factuur (XML)');
    http.expectNone({ method: 'POST', url: '/api/invoices' });
  });

  it('AC54: ververst automatisch zolang er een factuur gelezen wordt, stopt daarna', async () => {
    const { f } = await open([row({ status: 'extracting' })]);
    expect(scheduled.length).toBe(1);
    scheduled[0]!();
    http.expectOne((q) => q.url === '/api/invoices').flush({ items: [row({ status: 'needs_review' })], page: 0, size: 25, total: 1 });
    await flushAll();
    http.expectOne((q) => q.url === '/api/invoices' && q.params.get('status') === 'needs_review').flush({ items: [], page: 0, size: 25, total: 1 });
    await flushAll();
    await f.whenStable();
    expect(scheduled.length).toBe(1);
    f.destroy();
  });

  it('weg van de pagina -> geplande verversing geannuleerd', async () => {
    const { f } = await open([row({ status: 'uploaded' })]);
    f.destroy();
    expect(cancelled).toBe(1);
  });
});
