// implements: [S4, A8, A9, A25, AC51, ux.a11y, T23] — producten (zoeken) en productdetail (bewerken, eenheid vast na bewegingen, artikelen met per verpakking)
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ProductsPage } from './products.page';
import { ProductPage } from './product.page';

const flushAll = () => new Promise((r) => setTimeout(r, 0));
const settle = async (f: { whenStable(): Promise<unknown> }) => { await flushAll(); await f.whenStable(); };
const prod = (id: string, over: Record<string, unknown> = {}) => ({
  id, name: `Product ${id}`, categoryId: 'c1', categoryName: 'Handschoenen', stockUnit: 'doos', leadTimeDays: null, safetyDays: 2, usageOverridePerDay: null,
  tracking: true, status: 'active', lastUnitPriceCents: 1250, stockOnHand: '12.500', hasMovements: false, version: 4, ...over,
});
const btn = (el: ParentNode, text: string) => [...el.querySelectorAll('button')].find((b) => b.textContent?.trim().startsWith(text)) as HTMLButtonElement | undefined;
function type(el: ParentNode, sel: string, value: string) {
  const i = el.querySelector(sel) as HTMLInputElement | HTMLSelectElement;
  i.value = value;
  i.dispatchEvent(new Event('input'));
  i.dispatchEvent(new Event('change'));
}

describe('S4 producten', () => {
  let http: HttpTestingController;
  beforeEach(() => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });
    TestBed.configureTestingModule({ providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()] });
    http = TestBed.inject(HttpTestingController);
  });
  afterEach(() => vi.useRealTimers());

  it('lijst: naam als link, categorie, voorraad nl-notatie met eenheid, laatste prijs; zoeken met debounce', async () => {
    const f = TestBed.createComponent(ProductsPage);
    f.detectChanges();
    await vi.runAllTimersAsync();
    http.expectOne((q) => q.url === '/api/products' && !q.params.has('q')).flush({ items: [prod('p1'), prod('p2', { stockOnHand: '0.000', stockUnit: 'stuk', lastUnitPriceCents: null, status: 'archived' })], page: 0, size: 50, total: 2 });
    await vi.runAllTimersAsync();
    f.detectChanges();
    const el = f.nativeElement as HTMLElement;
    const rows = [...el.querySelectorAll('tbody tr')];
    expect(rows[0]!.querySelector('a')?.getAttribute('href')).toBe('/producten/p1');
    expect(rows[0]!.textContent).toContain('12,5 doos');
    expect(rows[0]!.textContent?.replace(/\s/g, ' ')).toContain('€ 12,50');
    expect(rows[1]!.textContent).toContain('0 stuk');
    expect(rows[1]!.textContent).toContain('Gearchiveerd');
    expect(rows[1]!.textContent).toContain('—');
    type(el, '#zoek', 'nit');
    f.detectChanges();
    await vi.advanceTimersByTimeAsync(249);
    http.expectNone((q) => q.params.get('q') === 'nit');
    await vi.advanceTimersByTimeAsync(1);
    http.expectOne((q) => q.url === '/api/products' && q.params.get('q') === 'nit').flush({ items: [], page: 0, size: 50, total: 0 });
    await vi.runAllTimersAsync();
    f.detectChanges();
    expect(el.textContent).toContain('Geen producten gevonden');
  });

  it('statusfilter: standaard actief; "Gearchiveerd tonen" stuurt status=archived mee', async () => {
    const f = TestBed.createComponent(ProductsPage);
    f.detectChanges();
    await vi.runAllTimersAsync();
    expect(http.expectOne((q) => q.url === '/api/products').request.params.get('status')).toBe('active');
    http.match(() => true).forEach((r) => r.flush({ items: [], page: 0, size: 50, total: 0 }));
    await vi.runAllTimersAsync();
    f.detectChanges();
    (f.nativeElement as HTMLElement).querySelector<HTMLInputElement>('#archief')!.click();
    f.detectChanges();
    await vi.runAllTimersAsync();
    expect(http.expectOne((q) => q.url === '/api/products').request.params.get('status')).toBe('archived');
  });
});

describe('S4 productdetail', () => {
  let http: HttpTestingController;
  beforeEach(() => {
    TestBed.configureTestingModule({ providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()] });
    http = TestBed.inject(HttpTestingController);
  });

  async function open(p = prod('p1'), articles: unknown[] = [{ id: 'a1', supplierId: 's1', supplierName: 'Henry Schein', supplierSku: '6033A2', normalizedDescription: 'nitril m', orderUnit: 'doos', unitsPerPack: '100.000000', productId: 'p1', confirmedCount: 3 }]) {
    const f = TestBed.createComponent(ProductPage);
    f.componentRef.setInput('id', 'p1');
    await f.whenStable();
    await flushAll();
    for (const r of http.match(() => true)) {
      if (r.request.url === '/api/products/p1') r.flush(p);
      else if (r.request.url === '/api/categories') r.flush([{ id: 'c1', name: 'Handschoenen', system: true }, { id: 'c2', name: 'Verbruik', system: false }]);
      else if (r.request.url === '/api/supplier-articles') { expect(r.request.params.get('productId')).toBe('p1'); r.flush(articles); }
      else throw new Error('onverwacht ' + r.request.url);
    }
    await settle(f);
    // T42: het productdetail laadt ook de tellingen (A14)
    http.match((r) => r.url === '/api/products/p1/history').forEach((r) => r.flush({ counts: [], movements: [], receipts: [], series: [], truncated: false, usage: { perDay: null, method: 'none', dataPoints: 0, windowDays: 0, countInconsistent: false } }));
    await settle(f);
    return { f, el: f.nativeElement as HTMLElement };
  }

  it('toont velden; stuurt niets als er niets gewijzigd is', async () => {
    const { f, el } = await open();
    expect(el.querySelector('h1')?.textContent).toContain('Product p1');
    expect((el.querySelector('#naam') as HTMLInputElement).value).toBe('Product p1');
    expect((el.querySelector('#eenheid') as HTMLInputElement).value).toBe('doos');
    expect(el.textContent).toContain('12,5 doos');
    btn(el, 'Opslaan')!.click();
    await settle(f);
    http.expectNone((q) => q.method === 'PATCH');
    expect(el.querySelector('[role=status]')?.textContent).toContain('Geen wijzigingen');
  });

  it('wijzigen: PATCH met alleen gewijzigde velden; scherm toont het antwoord', async () => {
    const { f, el } = await open();
    type(el, '#naam', 'Nitril handschoen M');
    type(el, '#levertijd', '5');
    btn(el, 'Opslaan')!.click();
    await settle(f);
    const p = http.expectOne({ method: 'PATCH', url: '/api/products/p1' });
    expect(p.request.body).toEqual({ name: 'Nitril handschoen M', leadTimeDays: 5 });
    p.flush(prod('p1', { name: 'Nitril handschoen M', leadTimeDays: 5, version: 5 }));
    await settle(f);
    expect(el.querySelector('h1')?.textContent).toContain('Nitril handschoen M');
    expect(el.querySelector('[role=status]')?.textContent).toContain('Opgeslagen');
  });

  it('AS29: eenheid is vergrendeld na voorraadbewegingen, met uitleg; zonder bewegingen bewerkbaar', async () => {
    const locked = await open(prod('p1', { hasMovements: true }));
    expect((locked.el.querySelector('#eenheid') as HTMLInputElement).disabled).toBe(true);
    expect(locked.el.textContent).toContain('er zijn al voorraadbewegingen');
    locked.f.destroy();
    const free = await open();
    expect((free.el.querySelector('#eenheid') as HTMLInputElement).disabled).toBe(false);
  });

  it('archiveren: checkbox -> status archived; backend-fout (422) komt bij het formulier', async () => {
    const { f, el } = await open();
    (el.querySelector('#gearchiveerd') as HTMLInputElement).click();
    btn(el, 'Opslaan')!.click();
    await settle(f);
    http.expectOne({ method: 'PATCH', url: '/api/products/p1' }).flush({ status: 422, code: 'bedrijfsregel', message: 'Samengevoegd product kan niet meer gewijzigd worden' }, { status: 422, statusText: 'x' });
    await settle(f);
    expect(el.querySelector('form [role=alert]')?.textContent).toContain('Samengevoegd product kan niet meer gewijzigd worden');
  });

  it('ongeldige levertijd -> fout bij het veld, geen call', async () => {
    const { f, el } = await open();
    type(el, '#levertijd', '61');
    btn(el, 'Opslaan')!.click();
    await settle(f);
    expect(el.querySelector('#levertijd')?.getAttribute('aria-invalid')).toBe('true');
    expect(el.querySelector('#levertijd-fout')?.textContent).toContain('0 tot 60');
    http.expectNone((q) => q.method === 'PATCH');
  });

  it('AC51: artikelen per leverancier met per verpakking (nl); wijzigen -> PATCH unitsPerPack; ongeldig -> fout; geldt voor nieuwe ontvangsten', async () => {
    const { f, el } = await open();
    const row = el.querySelector('table.articles tbody tr') as HTMLElement;
    expect(row.textContent).toContain('Henry Schein');
    expect(row.textContent).toContain('6033A2');
    expect((row.querySelector('#upp-a1') as HTMLInputElement).value).toBe('100');
    expect(el.textContent).toContain('geldt voor nieuwe ontvangsten');
    type(row, '#upp-a1', '0');
    btn(row, 'Opslaan')!.click();
    await settle(f);
    expect(row.querySelector('#upp-a1-fout')?.textContent).toContain('0 en 10.000');
    http.expectNone((q) => q.method === 'PATCH');
    type(row, '#upp-a1', '10001');
    btn(row, 'Opslaan')!.click();
    await settle(f);
    expect(row.querySelector('#upp-a1-fout')?.textContent).toContain('0 en 10.000');
    http.expectNone((q) => q.method === 'PATCH');
    type(row, '#upp-a1', '50,5');
    btn(row, 'Opslaan')!.click();
    await settle(f);
    const p = http.expectOne({ method: 'PATCH', url: '/api/supplier-articles/a1' });
    expect(p.request.body).toEqual({ unitsPerPack: '50.5' });
    p.flush({ id: 'a1', supplierId: 's1', supplierName: 'Henry Schein', supplierSku: '6033A2', normalizedDescription: 'nitril m', orderUnit: 'doos', unitsPerPack: '50.500000', productId: 'p1', confirmedCount: 3 });
    await settle(f);
    expect((el.querySelector('#upp-a1') as HTMLInputElement).value).toBe('50,5');
  });

  it('geen artikelen -> uitleg dat ze vanzelf ontstaan bij boeken', async () => {
    const { el } = await open(prod('p1'), []);
    expect(el.textContent).toContain('Nog geen artikelen');
  });

  it('niet gevonden (404) -> melding, geen formulier', async () => {
    const f = TestBed.createComponent(ProductPage);
    f.componentRef.setInput('id', 'nope');
    await f.whenStable();
    await flushAll();
    for (const r of http.match(() => true)) {
      if (r.request.url === '/api/products/nope') r.flush({ status: 404, code: 'niet_gevonden', message: 'Niet gevonden' }, { status: 404, statusText: 'x' });
      else r.flush([]);
    }
    await settle(f);
    const el = f.nativeElement as HTMLElement;
    expect(el.querySelector('[role=alert]')?.textContent).toContain('Niet gevonden');
    expect(el.querySelector('form')).toBeNull();
  });
});
