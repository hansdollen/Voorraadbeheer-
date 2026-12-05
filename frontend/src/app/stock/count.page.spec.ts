// implements: [S5, A12, ux.a11y, ux.error_ux, AC122, T35] — tellen: mobiel-eerst lijst per categorie, één batch
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { CountPage } from './count.page';

const flush = () => new Promise((r) => setTimeout(r, 0));
const settle = async (f: { detectChanges(): void; whenStable(): Promise<unknown> }) => { await flush(); f.detectChanges(); await f.whenStable(); await flush(); f.detectChanges(); };
const row = (id: string, name: string, cat: string, catName: string, expected = '10.000') => ({
  productId: id, name, categoryId: cat, categoryName: catName, unit: 'doos', expectedQty: expected, dailyUsage: '0.5', method: 'counts', countInconsistent: false, ordersLast365: 6, counted: true, status: 'ok',
});
const dash = () => ({ counters: { ok: 3, reorderSoon: 0, reorderNow: 0, out: 0, unknown: 0 }, items: [row('z', 'Zalf', 'c2', 'Verzorging', '2.500'), row('h', 'Handschoen M', 'c1', 'Handschoenen'), row('g', 'Gaasjes', 'c2', 'Verzorging', '0.000')] });
const btn = (el: ParentNode, text: string) => [...el.querySelectorAll('button')].find((b) => b.textContent?.trim() === text) as HTMLButtonElement | undefined;
function type(el: ParentNode, sel: string, value: string) {
  const i = el.querySelector(sel) as HTMLInputElement;
  i.value = value; i.dispatchEvent(new Event('input')); i.dispatchEvent(new Event('change'));
}

describe('S5 tellen', () => {
  let http: HttpTestingController;
  beforeEach(() => {
    TestBed.configureTestingModule({ providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()] });
    http = TestBed.inject(HttpTestingController);
  });
  afterEach(() => http.verify());

  async function open() {
    const f = TestBed.createComponent(CountPage);
    f.detectChanges();
    http.expectOne('/api/dashboard/stock').flush(dash());
    await settle(f);
    return { f, el: f.nativeElement as HTMLElement };
  }

  it('AC122: per categorie een kop, per product een label met eenheid en een decimaal invoerveld met verwacht als placeholder', async () => {
    const { el } = await open();
    expect([...el.querySelectorAll('h2')].map((h) => h.textContent!.trim())).toEqual(['Handschoenen', 'Verzorging', 'Importeren uit bestand']);
    const input = el.querySelector<HTMLInputElement>('#tel-h')!;
    expect(input.getAttribute('inputmode')).toBe('decimal');
    expect(input.placeholder).toBe('10');
    expect(el.querySelector('label[for="tel-h"]')?.textContent).toContain('Handschoen M');
    expect(el.querySelector('label[for="tel-h"]')?.textContent).toContain('doos');
    expect(el.querySelector<HTMLInputElement>('#tel-z')!.placeholder).toBe('2,5');
    expect([...el.querySelectorAll('section[aria-labelledby^="cat-"]')].map((s) => [...s.querySelectorAll('label')].map((l) => l.textContent!.trim().split(' ')[0]))).toEqual([['Handschoen'], ['Gaasjes', 'Zalf']]);
  });

  it('AC122: opslaan = één POST met alleen de ingevulde regels; daarna bevestiging, lege velden en ververste verwachting', async () => {
    const { f, el } = await open();
    type(el, '#tel-h', '8,5'); type(el, '#tel-g', '0');
    btn(el, 'Opslaan')!.click();
    const r = http.expectOne('/api/stock-counts');
    expect(r.request.method).toBe('POST');
    expect(r.request.body).toEqual([{ productId: 'h', countedQty: '8.5' }, { productId: 'g', countedQty: '0' }]);
    r.flush([
      { countId: 'c1', productId: 'h', countedQty: '8.500', countedOn: '2026-12-04', expectedBefore: '10.000', expectedAfter: '8.500', correction: '-1.500', status: 'ok' },
      { countId: 'c2', productId: 'g', countedQty: '0.000', countedOn: '2026-12-04', expectedBefore: '0.000', expectedAfter: '0.000', correction: '0.000', status: 'out' },
    ]);
    await settle(f);
    const d = dash(); d.items[1] = row('h', 'Handschoen M', 'c1', 'Handschoenen', '8.500');
    http.expectOne('/api/dashboard/stock').flush(d);
    await settle(f);
    expect(el.querySelector('[role=status]')?.textContent).toContain('2 tellingen opgeslagen');
    expect(el.querySelector<HTMLInputElement>('#tel-h')!.value).toBe('');
    expect(el.querySelector<HTMLInputElement>('#tel-h')!.placeholder).toBe('8,5');
  });

  it('AC122: dubbel klikken op Opslaan stuurt één verzoek', async () => {
    const { f, el } = await open();
    type(el, '#tel-h', '3');
    const b = btn(el, 'Opslaan')!;
    b.click(); b.click();
    const r = http.expectOne('/api/stock-counts');
    r.flush([{ countId: 'c1', productId: 'h', countedQty: '3.000', countedOn: '2026-12-04', expectedBefore: '10.000', expectedAfter: '3.000', correction: '-7.000', status: 'ok' }]);
    await settle(f);
    http.expectOne('/api/dashboard/stock').flush(dash());
    await settle(f);
  });

  it('AC122: één telling is enkelvoud; datum alleen mee als aangepast', async () => {
    const { f, el } = await open();
    type(el, '#tel-h', '3'); type(el, '#tel-datum', '2026-11-30');
    btn(el, 'Opslaan')!.click();
    const r = http.expectOne('/api/stock-counts');
    expect(r.request.body).toEqual([{ productId: 'h', countedQty: '3', countedOn: '2026-11-30' }]);
    r.flush([{ countId: 'c1', productId: 'h', countedQty: '3.000', countedOn: '2026-11-30', expectedBefore: '10.000', expectedAfter: '3.000', correction: '-7.000', status: 'ok' }]);
    await settle(f);
    http.expectOne('/api/dashboard/stock').flush(dash());
    await settle(f);
    expect(el.querySelector('[role=status]')?.textContent).toContain('1 telling opgeslagen');
  });

  it('AC122: ongeldig aantal geeft een melding bij het product, niets ingevuld een melding bovenaan, en er wordt niets verstuurd', async () => {
    const { f, el } = await open();
    btn(el, 'Opslaan')!.click(); f.detectChanges();
    expect(el.querySelector('[role=alert]')?.textContent).toContain('Vul minstens één aantal in');
    type(el, '#tel-h', '-1'); type(el, '#tel-z', '4');
    btn(el, 'Opslaan')!.click(); f.detectChanges();
    expect(el.querySelector('#tel-h')!.getAttribute('aria-invalid')).toBe('true');
    expect(el.querySelector('#tel-z')!.getAttribute('aria-invalid')).toBeNull();
    expect(el.querySelector('#tel-h-fout')?.textContent).toContain('Vul een getal van 0 of meer in');
    expect(el.querySelector('#tel-h')!.getAttribute('aria-describedby')).toBe('tel-h-fout');
    expect(el.querySelector('[role=alert]')?.textContent).toContain('Controleer de gemarkeerde aantallen');
    http.expectNone('/api/stock-counts');
  });

  it('AC122: serverfout (422) blijft staan en wist de ingevulde aantallen niet', async () => {
    const { f, el } = await open();
    type(el, '#tel-h', '3');
    btn(el, 'Opslaan')!.click();
    http.expectOne('/api/stock-counts').flush({ status: 422, code: 'bedrijfsregel', message: 'Regel 1: product is samengevoegd' }, { status: 422, statusText: 'x' });
    await settle(f);
    expect(el.querySelector('[role=alert]')?.textContent).toContain('Regel 1: product is samengevoegd');
    expect(el.querySelector<HTMLInputElement>('#tel-h')!.value).toBe('3');
  });

  it('AC122: laadfout met opnieuw proberen', async () => {
    const f = TestBed.createComponent(CountPage);
    f.detectChanges();
    http.expectOne('/api/dashboard/stock').flush({ status: 500, code: 'server', message: 'Er ging iets mis aan onze kant.' }, { status: 500, statusText: 'x' });
    await settle(f);
    const el = f.nativeElement as HTMLElement;
    expect(el.querySelector('[role=alert]')?.textContent).toContain('Er ging iets mis');
    btn(el, 'Opnieuw proberen')!.click();
    http.expectOne('/api/dashboard/stock').flush(dash());
    await settle(f);
    expect(el.querySelectorAll('input[inputmode=decimal]')).toHaveLength(3);
  });
});
