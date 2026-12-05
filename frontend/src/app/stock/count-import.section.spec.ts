// implements: [S5, A28, W11, AC147, ux.error_ux, ux.a11y, T42] — S5 Importeren uit bestand: voorbeeld per regel, foute regels rood, Importeren pas als alles goed is, voorbeeldbestand
import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting, TestRequest } from '@angular/common/http/testing';
import { CountImportSection } from './count-import.section';

const flush = () => new Promise((r) => setTimeout(r, 0));
const btn = (el: ParentNode, text: string) => [...el.querySelectorAll('button')].find((b) => b.textContent!.trim() === text) as HTMLButtonElement;
const isDry = (r: { url: string; params: { get(k: string): string | null } }) => r.url === '/api/stock-counts/import' && r.params.get('dry_run') === 'true';
const isImport = (r: { url: string; params: { get(k: string): string | null } }) => r.url === '/api/stock-counts/import' && r.params.get('dry_run') === null;

function choose(el: HTMLElement, content = 'product;aantal\nP1;1') {
  const input = el.querySelector('input[type="file"]') as HTMLInputElement;
  const file = new File([content], 'telling.csv', { type: 'text/csv' });
  Object.defineProperty(input, 'files', { value: [file], configurable: true });
  input.dispatchEvent(new Event('change'));
  return file;
}
const good = {
  valid: true, importToken: 'tok',
  lines: [
    { line: 1, productId: 'p1', productName: 'Handschoen M', foundVia: 'sku', qty: '4', countedOn: '2026-12-05', expectedNow: '3.000' },
    { line: 2, productId: 'p2', productName: 'Gaas', foundVia: 'naam', qty: '0.5', countedOn: '2026-03-15', lastCountOn: '2026-03-15', warning: 'heeft al telling van 15-03-2026' },
  ],
};
const bad = {
  valid: false,
  lines: [
    { line: 1, productId: 'p1', productName: 'Handschoen M', foundVia: 'sku', qty: '4', countedOn: '2026-12-05' },
    { line: 2, qty: '3', countedOn: '2026-12-05', error: 'product niet gevonden' },
  ],
};

describe('S5 Importeren uit bestand', () => {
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

  async function open() {
    const f = TestBed.createComponent(CountImportSection);
    const imported: number[] = [];
    f.componentInstance.imported.subscribe((n: number) => imported.push(n));
    f.detectChanges(); await f.whenStable();
    return { f, el: f.nativeElement as HTMLElement, imported };
  }
  async function preview(f: { detectChanges(): void }, el: HTMLElement, body: object): Promise<TestRequest> {
    choose(el);
    const r = http.expectOne(isDry);
    expect(r.request.method).toBe('POST');
    expect((r.request.body as FormData).get('file')).toBeInstanceOf(File);
    r.flush(body);
    await flush(); f.detectChanges();
    return r;
  }

  it('AC147: voorbeeldbestand is downloadbaar zonder serveraanroep; bestandskiezer heeft een label en accepteert .csv', async () => {
    const { el } = await open();
    btn(el, 'Voorbeeldbestand downloaden').click();
    expect(clicked).toEqual(['voorbeeld-telling.csv']);
    const input = el.querySelector('input[type="file"]') as HTMLInputElement;
    expect(el.querySelector(`label[for="${input.id}"]`)!.textContent).toContain('Importeren uit bestand');
    expect(input.accept).toContain('.csv');
  });

  it('AC147: foute regels rood met de fout, Importeren uit; samenvatting', async () => {
    const { f, el } = await open();
    await preview(f, el, bad);
    const rows = el.querySelectorAll('tbody tr');
    expect(rows.length).toBe(2);
    expect(rows[1]!.classList).toContain('row-error');
    expect(rows[1]!.textContent).toContain('product niet gevonden');
    expect(rows[0]!.classList).not.toContain('row-error');
    expect(btn(el, 'Importeren').disabled).toBe(true);
    expect(el.textContent).toContain('1 regel met fout, 1 regel goed');
  });

  it('AC147: alles goed -> waarschuwing zichtbaar, Importeren stuurt bestand + token; daarna melding en event', async () => {
    const { f, el, imported } = await open();
    await preview(f, el, good);
    expect(el.querySelectorAll('tbody tr')[1]!.textContent).toContain('heeft al telling van 15-03-2026');
    expect(el.querySelectorAll('tbody tr')[1]!.textContent).toContain('0,5');
    expect(el.querySelectorAll('tbody tr')[1]!.textContent).toContain('15-03-2026');
    const b = btn(el, 'Importeren');
    expect(b.disabled).toBe(false);
    b.click(); b.click(); f.detectChanges();
    const r = http.expectOne(isImport);
    const form = r.request.body as FormData;
    expect(form.get('import_token')).toBe('tok');
    expect(form.get('file')).toBeInstanceOf(File);
    r.flush({ imported: 2 }, { status: 201, statusText: 'Created' });
    await flush(); f.detectChanges();
    expect(el.querySelector('[role="status"]')!.textContent).toContain('2 tellingen geïmporteerd');
    expect(el.querySelector('tbody')).toBeNull();
    expect(imported).toEqual([2]);
  });

  it('AC147: verlopen voorbeeld (409) of fout bij voorbeeld (400) -> melding, geen tabel', async () => {
    const { f, el } = await open();
    await preview(f, el, good);
    btn(el, 'Importeren').click();
    http.expectOne(isImport).flush({ status: 409, code: 'voorbeeld_verlopen', message: 'Het voorbeeld is verlopen of het bestand is gewijzigd; controleer opnieuw' }, { status: 409, statusText: 'Conflict' });
    await flush(); f.detectChanges();
    expect(el.querySelector('[role="alert"]')!.textContent).toContain('voorbeeld is verlopen');
    expect(el.querySelector('tbody')).toBeNull();
    choose(el);
    http.expectOne(isDry).flush({ status: 400, code: 'validatie', message: 'Bestand is groter dan 1 MB' }, { status: 400, statusText: 'Bad Request' });
    await flush(); f.detectChanges();
    expect(el.querySelector('[role="alert"]')!.textContent).toContain('Bestand is groter dan 1 MB');
    expect(el.querySelector('tbody')).toBeNull();
  });
});
