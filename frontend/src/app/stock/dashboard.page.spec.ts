// implements: [S1, A11, A12, A13, A9, ux.a11y, AC112, AC113, AC114, AC115, AC116, AC117, T34] — dashboard met tegels, tabel en bijstellen-paneel
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { DashboardPage } from './dashboard.page';
import { routes } from '../app.routes';

const flush = () => new Promise((r) => setTimeout(r, 0));
const settle = async (f: { detectChanges(): void; whenStable(): Promise<unknown> }) => { await flush(); f.detectChanges(); await f.whenStable(); await flush(); f.detectChanges(); };
const row = (id: string, over: Record<string, unknown> = {}) => ({
  productId: id, name: `Product ${id}`, categoryId: 'c1', categoryName: 'Handschoenen', unit: 'doos', expectedQty: '10.000', dailyUsage: '0.5', method: 'counts', countInconsistent: false,
  avgOrderIntervalDays: '30.0', ordersLast365: 6, counted: true, reorderPoint: '5.000', status: 'ok', predictedStockoutOn: '2026-12-24', lastReceiptOn: '2026-11-20', lastPriceCents: 1250, ...over,
});
const dash = (items: unknown[], counters: Record<string, number> = { ok: 1, reorderSoon: 1, reorderNow: 1, out: 1, unknown: 1 }) => ({ counters, items });
const items5 = () => [
  row('o', { name: 'Desinfectie', status: 'out', expectedQty: '0.000', predictedStockoutOn: '2026-12-04', categoryId: 'c2', categoryName: 'Desinfectie' }),
  row('n', { name: 'Handschoen S', status: 'reorder_now', expectedQty: '4.000', predictedStockoutOn: '2026-12-12' }),
  row('s', { name: 'Handschoen M', status: 'reorder_soon', expectedQty: '8.000', counted: false, method: 'orders' }),
  row('u', { name: 'Gaasjes', status: 'unknown', method: 'insufficient_data', dailyUsage: null, avgOrderIntervalDays: null, reorderPoint: null, predictedStockoutOn: null, lastPriceCents: null, ordersLast365: 0, categoryId: 'c2', categoryName: 'Desinfectie' }),
  row('k', { name: 'Mondmasker', status: 'ok', method: 'manual', countInconsistent: true }),
];
const btn = (el: ParentNode, text: string) => [...el.querySelectorAll('button')].find((b) => b.textContent?.trim().startsWith(text)) as HTMLButtonElement | undefined;
function type(el: ParentNode, sel: string, value: string) {
  const i = el.querySelector(sel) as HTMLInputElement | HTMLSelectElement;
  i.value = value;
  i.dispatchEvent(new Event('input'));
  i.dispatchEvent(new Event('change'));
}

describe('S1 dashboard', () => {
  let http: HttpTestingController;
  beforeEach(() => {
    TestBed.configureTestingModule({ providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()] });
    http = TestBed.inject(HttpTestingController);
  });
  afterEach(() => http.verify());

  async function open(items: unknown[] = items5()) {
    const f = TestBed.createComponent(DashboardPage);
    f.detectChanges();
    http.expectOne('/api/dashboard/stock').flush(dash(items));
    await settle(f);
    return { f, el: f.nativeElement as HTMLElement };
  }

  it('AC112: tegels met aantallen, tabel met kolommen en labels (icoon + tekst), ongeteld-label, link naar de bestellijst', async () => {
    const { el } = await open();
    const tiles = [...el.querySelectorAll('.tile')];
    expect(tiles.map((t) => t.textContent!.replace(/\s+/g, ' ').trim())).toEqual(['1 ⛔ Op', '1 ⚠ Nu bestellen', '1 ⏳ Binnenkort', '1 ❔ Onbekend']);
    expect(el.querySelector('a[href="/bestellijst"]')?.textContent).toContain('Bestellijst');
    const heads = [...el.querySelectorAll('thead th')].map((h) => h.textContent!.replace(/\s+/g, ' ').trim());
    expect(heads).toEqual(['Product', 'Categorie', 'Verwacht', 'Verbruik per week', 'Besteld elke', 'Methode', 'Bestelpunt', 'Verwacht op', 'Laatste prijs', 'Status']);
    const rows = [...el.querySelectorAll('tbody tr')];
    expect(rows).toHaveLength(5);
    const t = (i: number) => rows[i]!.textContent!.replace(/\s+/g, ' ');
    expect(t(0)).toContain('Desinfectie'); expect(t(0)).toContain('0 doos'); expect(t(0)).toContain('⛔ Op'); expect(t(0)).toContain('4-12-2026');
    expect(t(1)).toContain('4 doos'); expect(t(1)).toContain('3,5'); expect(t(1)).toContain('30 dagen'); expect(t(1)).toContain('geteld'); expect(t(1)).toContain('5 doos'); expect(t(1)).toContain('€ 12,50'); expect(t(1)).toContain('⚠ Nu bestellen');
    expect(t(2)).toContain('ongeteld'); expect(t(2)).toContain('uit bestellingen'); expect(t(2)).toContain('⏳ Binnenkort');
    expect(t(3)).toContain('te weinig data'); expect(t(3)).toContain('❔ Onbekend'); expect(t(3)).toContain('—');
    expect(t(4)).toContain('handmatig'); expect(t(4)).toContain('tellingen wijken af'); expect(t(4)).toContain('✓ Voldoende');
    expect(t(1)).not.toContain('ongeteld');
  });

  it('AC112: tegel = filter (aria-pressed, nogmaals klikken wist), categorie en zoekveld, lege uitkomst', async () => {
    const { f, el } = await open();
    const tile = (s: string) => el.querySelector<HTMLButtonElement>(`.tile[data-status="${s}"]`)!;
    tile('out').click(); f.detectChanges();
    expect(tile('out').getAttribute('aria-pressed')).toBe('true'); expect(tile('reorder_now').getAttribute('aria-pressed')).toBe('false');
    expect([...el.querySelectorAll('tbody tr')].map((r) => r.textContent)).toHaveLength(1);
    expect(el.querySelector('tbody')!.textContent).toContain('Desinfectie');
    tile('out').click(); f.detectChanges();
    expect(el.querySelectorAll('tbody tr')).toHaveLength(5);
    type(el, '#categorie', 'c2'); f.detectChanges();
    expect(el.querySelectorAll('tbody tr')).toHaveLength(2);
    type(el, '#zoek', 'gaas'); f.detectChanges();
    expect(el.querySelectorAll('tbody tr')).toHaveLength(1);
    type(el, '#zoek', 'bestaatniet'); f.detectChanges();
    expect(el.textContent).toContain('Geen producten gevonden');
    expect([...el.querySelectorAll('#categorie option')].map((o) => o.textContent)).toEqual(['Alle categorieën', 'Desinfectie', 'Handschoenen']);
  });

  it('AC112: categorieën staan alfabetisch, ook als de server ze in andere volgorde geeft', async () => {
    const { el } = await open([row('z', { categoryId: 'c9', categoryName: 'Zalf' }), row('a', { categoryId: 'c1', categoryName: 'Anesthesie' }), row('m', { categoryId: 'c5', categoryName: 'Mondspoeling' })]);
    expect([...el.querySelectorAll('#categorie option')].map((o) => o.textContent)).toEqual(['Alle categorieën', 'Anesthesie', 'Mondspoeling', 'Zalf']);
  });

  it('AC112: sorteerbare kolomkoppen met aria-sort: oplopend, aflopend, terug naar de volgorde van de server', async () => {
    const { f, el } = await open();
    const th = () => [...el.querySelectorAll('thead th')].find((h) => h.textContent!.trim().startsWith('Product'))!;
    const names = () => [...el.querySelectorAll('tbody tr')].map((r) => r.querySelector('.row-open')!.textContent!.trim());
    expect(th().getAttribute('aria-sort')).toBe('none');
    th().querySelector('button')!.click(); f.detectChanges();
    expect(th().getAttribute('aria-sort')).toBe('ascending');
    expect(names()).toEqual(['Desinfectie', 'Gaasjes', 'Handschoen M', 'Handschoen S', 'Mondmasker']);
    th().querySelector('button')!.click(); f.detectChanges();
    expect(th().getAttribute('aria-sort')).toBe('descending');
    expect(names()[0]).toBe('Mondmasker');
    th().querySelector('button')!.click(); f.detectChanges();
    expect(th().getAttribute('aria-sort')).toBe('none');
    expect(names()).toEqual(['Desinfectie', 'Handschoen S', 'Handschoen M', 'Gaasjes', 'Mondmasker']);
  });

  it('AC112: laadfout toont melding met opnieuw proberen', async () => {
    const f = TestBed.createComponent(DashboardPage);
    f.detectChanges();
    http.expectOne('/api/dashboard/stock').flush({ status: 500, code: 'server', message: 'Er ging iets mis aan onze kant.' }, { status: 500, statusText: 'x' });
    await settle(f);
    const el = f.nativeElement as HTMLElement;
    expect(el.querySelector('[role=alert]')?.textContent).toContain('Er ging iets mis');
    btn(el, 'Opnieuw proberen')!.click();
    http.expectOne('/api/dashboard/stock').flush(dash(items5()));
    await settle(f);
    expect(el.querySelectorAll('tbody tr')).toHaveLength(5);
  });

  describe('bijstellen-paneel', () => {
    async function panel() {
      const r = await open();
      const opener = r.el.querySelectorAll<HTMLButtonElement>('.row-open')[1]!; // Handschoen S, verwacht 4
      opener.focus(); opener.click(); r.f.detectChanges();
      await settle(r.f);
      return { ...r, opener, dlg: r.el.querySelector('[role=dialog]') as HTMLElement };
    }
    const tab = (el: ParentNode, name: string) => [...el.querySelectorAll<HTMLButtonElement>('[role=tab]')].find((t) => t.textContent!.trim() === name)!;

    it('AC113: opent als dialoog met focus erin, Tab blijft in het paneel, Esc sluit en geeft de focus terug', async () => {
      const { f, el, dlg, opener } = await panel();
      expect(dlg.getAttribute('aria-modal')).toBe('true');
      expect(dlg.getAttribute('aria-labelledby')).toBe('panel-title');
      expect(dlg.querySelector('#panel-title')!.textContent).toContain('Handschoen S');
      expect(dlg.textContent).toContain('Verwacht nu: 4 doos');
      expect(dlg.contains(document.activeElement)).toBe(true);
      expect([...dlg.querySelectorAll('[role=tab]')].map((t) => t.textContent!.trim())).toEqual(['Telling', 'Correctie', 'Verbruik', 'Instellingen']);
      const focusable = [...dlg.querySelectorAll<HTMLElement>('button, input, a[href], select, textarea')].filter((x) => !(x as HTMLButtonElement).disabled && x.offsetParent !== null || true);
      const last = focusable[focusable.length - 1]!;
      last.focus();
      const ev = new KeyboardEvent('keydown', { key: 'Tab', bubbles: true, cancelable: true });
      last.dispatchEvent(ev);
      expect(ev.defaultPrevented).toBe(true);
      expect(dlg.contains(document.activeElement)).toBe(true);
      const first = focusable[0]!;
      first.focus();
      const back = new KeyboardEvent('keydown', { key: 'Tab', shiftKey: true, bubbles: true, cancelable: true });
      first.dispatchEvent(back);
      expect(back.defaultPrevented).toBe(true);
      expect(dlg.contains(document.activeElement)).toBe(true);
      dlg.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape', bubbles: true }));
      f.detectChanges();
      expect(el.querySelector('[role=dialog]')).toBeNull();
      expect(document.activeElement).toBe(opener);
    });

    it('AC114: telling: komma-invoer -> POST zonder datum, toast oud -> nieuw, paneel dicht, dashboard ververst; datum wordt meegestuurd als aangepast', async () => {
      const { f, el, dlg } = await panel();
      type(dlg, '#telling-aantal', '8,5'); f.detectChanges();
      btn(dlg, 'Telling opslaan')!.click();
      const r = http.expectOne('/api/stock-counts');
      expect(r.request.method).toBe('POST');
      expect(r.request.body).toEqual([{ productId: 'n', countedQty: '8.5' }]);
      r.flush([{ countId: 'c', productId: 'n', countedQty: '8.500', countedOn: '2026-12-04', expectedBefore: '4.000', expectedAfter: '8.500', correction: '4.500', status: 'ok' }]);
      await settle(f);
      http.expectOne('/api/dashboard/stock').flush(dash(items5()));
      await settle(f);
      expect(el.querySelector('[role=dialog]')).toBeNull();
      expect(el.querySelector('[role=status].toast')?.textContent).toContain('Telling opgeslagen: verwacht 4 → 8,5 doos');
      // met datum
      const o = el.querySelectorAll<HTMLButtonElement>('.row-open')[1]!; o.click(); f.detectChanges(); await settle(f);
      const d2 = el.querySelector('[role=dialog]') as HTMLElement;
      type(d2, '#telling-aantal', '3'); type(d2, '#telling-datum', '2026-11-30'); f.detectChanges();
      btn(d2, 'Telling opslaan')!.click();
      const r2 = http.expectOne('/api/stock-counts');
      expect(r2.request.body).toEqual([{ productId: 'n', countedQty: '3', countedOn: '2026-11-30' }]);
      r2.flush({ status: 422, code: 'bedrijfsregel', message: 'Regel 1: datum niet in de toekomst' }, { status: 422, statusText: 'x' });
      await settle(f);
      expect(el.querySelector('[role=dialog] [role=alert]')?.textContent).toContain('Regel 1: datum niet in de toekomst');
      expect(el.querySelector('[role=dialog]')).not.toBeNull();
    });

    it('AC114: ongeldig aantal geeft een melding en stuurt niets', async () => {
      const { f, dlg } = await panel();
      type(dlg, '#telling-aantal', '-1'); btn(dlg, 'Telling opslaan')!.click(); f.detectChanges();
      expect(dlg.querySelector('[role=alert]')?.textContent).toContain('Vul een getal van 0 of meer in');
      expect(dlg.querySelector('#telling-aantal')!.getAttribute('aria-invalid')).toBe('true');
      type(dlg, '#telling-aantal', ''); btn(dlg, 'Telling opslaan')!.click(); f.detectChanges();
      expect(dlg.querySelector('[role=alert]')?.textContent).toContain('Vul het aantal in');
      http.expectNone('/api/stock-counts');
    });

    it('AC115: correctie: + of - met reden (3-200 tekens) -> POST, toast met nieuwe verwachte waarde', async () => {
      const { f, el, dlg } = await panel();
      tab(dlg, 'Correctie').click(); f.detectChanges();
      type(dlg, '#corr-aantal', '-2'); type(dlg, '#corr-reden', 'ab'); btn(dlg, 'Correctie opslaan')!.click(); f.detectChanges();
      expect(dlg.querySelector('[role=alert]')?.textContent).toContain('Geef een reden op (3 tot 200 tekens)');
      type(dlg, '#corr-aantal', '0'); type(dlg, '#corr-reden', 'Kapot gevallen'); btn(dlg, 'Correctie opslaan')!.click(); f.detectChanges();
      expect(dlg.querySelector('[role=alert]')?.textContent).toContain('Een correctie van 0 heeft geen effect');
      http.expectNone('/api/stock-adjustments');
      type(dlg, '#corr-aantal', '−2'); type(dlg, '#corr-reden', '  Kapot gevallen  '); btn(dlg, 'Correctie opslaan')!.click();
      const r = http.expectOne('/api/stock-adjustments');
      expect(r.request.body).toEqual({ productId: 'n', qtyDelta: '-2', reason: 'Kapot gevallen' });
      r.flush({ movementId: 'm', productId: 'n', qtyDelta: '-2.000', expectedQty: '2.000', status: 'reorder_now' }, { status: 201, statusText: 'Created' });
      await settle(f);
      http.expectOne('/api/dashboard/stock').flush(dash(items5()));
      await settle(f);
      expect(el.querySelector('.toast')?.textContent).toContain('Correctie opgeslagen: verwacht 4 → 2 doos');
    });

    it('AC116: verbruik per week: opslaan als per dag met versie; wissen = terug naar automatisch; Instellingen verwijst naar het product', async () => {
      const { f, el, dlg } = await panel();
      tab(dlg, 'Verbruik').click(); f.detectChanges();
      const get = http.expectOne('/api/products/n');
      get.flush({ id: 'n', name: 'Handschoen S', categoryId: 'c1', categoryName: 'Handschoenen', stockUnit: 'doos', tracking: true, status: 'active', stockOnHand: '4.000', hasMovements: true, version: 7, usageOverridePerDay: '0.5' });
      await settle(f);
      expect(dlg.textContent).toContain('Handmatig: 3,5 per week');
      expect((dlg.querySelector('#verbruik-week') as HTMLInputElement).value).toBe('3,5');
      type(dlg, '#verbruik-week', '7'); btn(dlg, 'Verbruik opslaan')!.click();
      const p = http.expectOne('/api/products/n');
      expect(p.request.method).toBe('PATCH'); expect(p.request.body).toEqual({ version: 7, usageOverridePerDay: '1' });
      p.flush({ id: 'n', name: 'Handschoen S', categoryId: 'c1', categoryName: 'Handschoenen', stockUnit: 'doos', tracking: true, status: 'active', stockOnHand: '4.000', hasMovements: true, version: 8, usageOverridePerDay: '1' });
      await settle(f);
      http.expectOne('/api/dashboard/stock').flush(dash(items5()));
      await settle(f);
      expect(el.querySelector('.toast')?.textContent).toContain('Verbruik opgeslagen: 7 per week');
      // wissen
      const o = el.querySelectorAll<HTMLButtonElement>('.row-open')[1]!; o.click(); f.detectChanges(); await settle(f);
      const d2 = el.querySelector('[role=dialog]') as HTMLElement;
      tab(d2, 'Verbruik').click(); f.detectChanges();
      http.expectOne('/api/products/n').flush({ id: 'n', name: 'Handschoen S', categoryId: 'c1', categoryName: 'Handschoenen', stockUnit: 'doos', tracking: true, status: 'active', stockOnHand: '4.000', hasMovements: true, version: 8, usageOverridePerDay: '1' });
      await settle(f);
      btn(d2, 'Wissen')!.click();
      const w = http.expectOne('/api/products/n');
      expect(w.request.body).toEqual({ version: 8, usageOverridePerDay: null });
      w.flush({ id: 'n', name: 'Handschoen S', categoryId: 'c1', categoryName: 'Handschoenen', stockUnit: 'doos', tracking: true, status: 'active', stockOnHand: '4.000', hasMovements: true, version: 9, usageOverridePerDay: null });
      await settle(f);
      http.expectOne('/api/dashboard/stock').flush(dash(items5()));
      await settle(f);
      expect(el.querySelector('.toast')?.textContent).toContain('Verbruik wordt weer automatisch berekend');
      // instellingen
      const o2 = el.querySelectorAll<HTMLButtonElement>('.row-open')[1]!; o2.click(); f.detectChanges(); await settle(f);
      const d3 = el.querySelector('[role=dialog]') as HTMLElement;
      tab(d3, 'Instellingen').click(); f.detectChanges();
      expect(d3.querySelector('a[href="/producten/n"]')?.textContent).toContain('Levertijd, marge, eenheid en categorie');
    });

    it('AC116: verbruik opslaan met een verouderde versie (409) toont de melding en herlaadt het product', async () => {
      const { f, dlg } = await panel();
      tab(dlg, 'Verbruik').click(); f.detectChanges();
      http.expectOne('/api/products/n').flush({ id: 'n', name: 'Handschoen S', categoryId: 'c1', categoryName: 'x', stockUnit: 'doos', tracking: true, status: 'active', stockOnHand: '4.000', hasMovements: true, version: 7, usageOverridePerDay: null });
      await settle(f);
      expect(dlg.textContent).toContain('Automatisch');
      type(dlg, '#verbruik-week', '2'); btn(dlg, 'Verbruik opslaan')!.click();
      http.expectOne('/api/products/n').flush({ status: 409, code: 'conflict', message: 'Iemand anders heeft dit product gewijzigd — herladen' }, { status: 409, statusText: 'x' });
      await settle(f);
      expect(dlg.querySelector('[role=alert]')?.textContent).toContain('Iemand anders heeft dit product gewijzigd');
      http.expectOne('/api/products/n').flush({ id: 'n', name: 'Handschoen S', categoryId: 'c1', categoryName: 'x', stockUnit: 'doos', tracking: true, status: 'active', stockOnHand: '4.000', hasMovements: true, version: 8, usageOverridePerDay: '0.2857' });
      await settle(f);
      expect(dlg.textContent).toContain('Handmatig: 2 per week');
    });

    it('AC115: reden van precies 200 tekens mag, 201 niet; dubbel klikken op opslaan stuurt één verzoek', async () => {
      const { f, dlg } = await panel();
      tab(dlg, 'Correctie').click(); f.detectChanges();
      type(dlg, '#corr-aantal', '1'); type(dlg, '#corr-reden', 'x'.repeat(201)); btn(dlg, 'Correctie opslaan')!.click(); f.detectChanges();
      expect(dlg.querySelector('[role=alert]')?.textContent).toContain('Geef een reden op (3 tot 200 tekens)');
      http.expectNone('/api/stock-adjustments');
      type(dlg, '#corr-reden', 'x'.repeat(200));
      const save = btn(dlg, 'Correctie opslaan')!;
      save.click(); save.click();
      const r = http.expectOne('/api/stock-adjustments');
      expect(r.request.body).toEqual({ productId: 'n', qtyDelta: '1', reason: 'x'.repeat(200) });
      r.flush({ movementId: 'm', productId: 'n', qtyDelta: '1.000', expectedQty: '5.000', status: 'ok' }, { status: 201, statusText: 'Created' });
      await settle(f);
      http.expectOne('/api/dashboard/stock').flush(dash(items5()));
      await settle(f);
    });
  });

  it('AC117: /voorraad is de startpagina en staat in de routes; leeg pad gaat ernaartoe', () => {
    const route = (p: string) => routes.find((r) => r.path === p);
    expect(route('voorraad')?.canActivate?.length).toBe(1);
    expect(route('voorraad')?.title).toBe('Voorraad · Voorraad');
    expect(route('bestellijst')?.canActivate?.length).toBe(1);
    expect(route('meldingen')?.canActivate?.length).toBe(1);
    expect(route('tellen')?.canActivate?.length).toBe(1);
    expect(routes.find((r) => r.path === '' && r.pathMatch === 'full')?.redirectTo).toBe('voorraad');
  });
});
