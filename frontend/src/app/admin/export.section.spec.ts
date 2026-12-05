// implements: [S7, A29, A30, AS33, AC136, ux.error_ux, ux.a11y, T39] — blok Exporteren: 3 CSV-knoppen met periode (P1, P2), ZIP-knop alleen P1
import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ExportSection } from './export.section';

const flush = () => new Promise((r) => setTimeout(r, 0));
const buttons = (el: ParentNode) => [...el.querySelectorAll('button')].map((b) => b.textContent!.replace(/\s+/g, ' ').trim());
const btn = (el: ParentNode, text: string) => [...el.querySelectorAll('button')].find((b) => b.textContent!.trim().startsWith(text)) as HTMLButtonElement;
function type(el: ParentNode, sel: string, value: string) {
  const i = el.querySelector(sel) as HTMLInputElement;
  i.value = value; i.dispatchEvent(new Event('input')); i.dispatchEvent(new Event('change'));
}

describe('S7 blok Exporteren', () => {
  let http: HttpTestingController;
  let clicked: string[];
  beforeEach(() => {
    TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
    http = TestBed.inject(HttpTestingController);
    clicked = [];
    vi.spyOn(URL, 'createObjectURL').mockReturnValue('blob:x');
    vi.spyOn(URL, 'revokeObjectURL').mockImplementation(() => undefined);
    vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(function (this: HTMLAnchorElement) { clicked.push(this.download); });
  });
  afterEach(() => { http.verify(); vi.restoreAllMocks(); });

  async function open(owner: boolean) {
    const f = TestBed.createComponent(ExportSection);
    f.componentRef.setInput('owner', owner);
    f.componentRef.setInput('today', '2026-12-05');
    f.detectChanges(); await f.whenStable();
    return { f, el: f.nativeElement as HTMLElement };
  }

  it('AC136: P2 ziet 3 CSV-knoppen met periodekiezer en geen ZIP-knop; P1 ziet ook "Volledige export (ZIP)"', async () => {
    const p2 = await open(false);
    expect(buttons(p2.el)).toEqual(['Voorraad (CSV)', 'Bewegingen (CSV)', 'Factuurregels (CSV)']);
    expect(p2.el.querySelector('label[for="export-from"]')!.textContent).toContain('Van');
    expect(p2.el.querySelector('label[for="export-to"]')!.textContent).toContain('Tot en met');
    expect((p2.el.querySelector('#export-from') as HTMLInputElement).type).toBe('date');
    expect((p2.el.querySelector('#export-from') as HTMLInputElement).value).toBe('2026-01-01');
    expect((p2.el.querySelector('#export-to') as HTMLInputElement).value).toBe('2026-12-05');
    const p1 = await open(true);
    expect(buttons(p1.el)).toEqual(['Voorraad (CSV)', 'Bewegingen (CSV)', 'Factuurregels (CSV)', 'Volledige export (ZIP)']);
    expect(p1.el.textContent).toContain('alle gegevens en originele facturen');
  });

  it('AC136: periode > 7 jaar toont de foutmelding vóór een aanroep; voorraad-CSV werkt zonder periode', async () => {
    const { f, el } = await open(false);
    type(el, '#export-from', '2020-01-01'); type(el, '#export-to', '2027-01-01'); f.detectChanges();
    btn(el, 'Bewegingen').click(); f.detectChanges();
    http.expectNone(() => true);
    expect(el.querySelector('[role="alert"]')!.textContent).toContain('Kies een periode van maximaal 7 jaar');
    expect(el.querySelector('#export-to')!.getAttribute('aria-invalid')).toBe('true');
    btn(el, 'Voorraad').click();
    const r = http.expectOne('/api/exports/stock.csv');
    expect(r.request.responseType).toBe('blob');
    r.flush(new Blob(['x']), { headers: { 'Content-Disposition': 'attachment; filename="voorraad-2026-12-05.csv"' } });
    await flush(); f.detectChanges();
    expect(clicked).toEqual(['voorraad-2026-12-05.csv']);
  });

  it('AC136: bewegingen en factuurregels gaan met from/to; bestandsnaam uit de server; knoppen uit tijdens het downloaden', async () => {
    const { f, el } = await open(false);
    type(el, '#export-from', '2026-01-01'); type(el, '#export-to', '2026-03-31'); f.detectChanges();
    btn(el, 'Factuurregels').click(); f.detectChanges();
    expect(btn(el, 'Bewegingen').disabled).toBe(true);
    http.expectOne('/api/exports/invoice-lines.csv?from=2026-01-01&to=2026-03-31')
      .flush(new Blob(['x']), { headers: { 'Content-Disposition': 'attachment; filename="factuurregels-2026-01-01-2026-03-31.csv"' } });
    await flush(); f.detectChanges();
    expect(btn(el, 'Bewegingen').disabled).toBe(false);
    btn(el, 'Bewegingen').click();
    http.expectOne('/api/exports/movements.csv?from=2026-01-01&to=2026-03-31').flush(new Blob(['x']));
    await flush(); f.detectChanges();
    expect(clicked).toEqual(['factuurregels-2026-01-01-2026-03-31.csv', 'bewegingen-2026-01-01-2026-03-31.csv']);
  });

  it('AC136: ZIP-export (P1) en serverfout 429 wordt als melding getoond', async () => {
    const { f, el } = await open(true);
    btn(el, 'Volledige export').click();
    http.expectOne('/api/exports/full.zip').flush(new Blob(['zip']), { headers: { 'Content-Disposition': 'attachment; filename="voorraad-export-2026-12-05.zip"' } });
    await flush(); f.detectChanges();
    expect(clicked).toEqual(['voorraad-export-2026-12-05.zip']);
    btn(el, 'Volledige export').click();
    const body = new Blob([JSON.stringify({ code: 'te_veel_verzoeken', message: 'Er is net een volledige export gemaakt; probeer het over 10 minuten opnieuw' })], { type: 'application/json' });
    http.expectOne('/api/exports/full.zip').flush(body, { status: 429, statusText: 'Too Many Requests' });
    await flush(); await flush(); f.detectChanges();
    expect(el.querySelector('[role="alert"]')!.textContent).toContain('probeer het over 10 minuten opnieuw');
    expect(clicked.length).toBe(1);
  });
});
