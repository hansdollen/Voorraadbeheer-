// implements: [S9, A23, A16, ux.a11y, ux.error_ux, AC124, AC125, T35] — bestellijst: per leverancier, lokaal aanpasbaar, print, CSV, markeer als besteld
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { OrderListPage } from './order-list.page';

const flush = () => new Promise((r) => setTimeout(r, 0));
const settle = async (f: { detectChanges(): void; whenStable(): Promise<unknown> }) => { await flush(); f.detectChanges(); await f.whenStable(); await flush(); f.detectChanges(); };
const art = { id: 'a1', sku: 'HS-1', orderUnit: 'doos', unitsPerPack: '100.000', packs: 3 };
const list = () => ({
  generatedOn: '2026-12-04',
  totalCents: 3600 + 500,
  groups: [
    {
      supplierId: 's1', supplierName: 'Henry Schein', subtotalCents: 3600, items: [
        { productId: 'o', name: 'Handschoen S', unit: 'stuk', status: 'out', expectedQty: '0.000', suggestedUnits: 250, article: art, lastUnitPriceCents: 12, lineTotalCents: 3600, alertId: 'al1', alertStatus: 'open' },
        { productId: 'k', name: 'Gaasjes', unit: 'pak', status: 'reorder_now', expectedQty: '2.000', suggestedUnits: 10, lastUnitPriceCents: null, lineTotalCents: null, alertId: 'al2', alertStatus: 'acknowledged' },
      ],
    },
    {
      supplierId: null, supplierName: null, subtotalCents: 500, items: [
        { productId: 'z', name: 'Zalf', unit: 'tube', status: 'reorder_now', expectedQty: '1.000', suggestedUnits: 5, lastUnitPriceCents: 100, lineTotalCents: 500, alertId: 'al3', alertStatus: 'open' },
      ],
    },
  ],
});
const btn = (el: ParentNode, text: string) => [...el.querySelectorAll('button')].filter((b) => b.textContent?.trim() === text) as HTMLButtonElement[];
const t = (e: Element) => e.textContent!.replace(/\s+/g, ' ').trim();
function type(el: ParentNode, sel: string, value: string) {
  const i = el.querySelector(sel) as HTMLInputElement;
  i.value = value; i.dispatchEvent(new Event('input')); i.dispatchEvent(new Event('change'));
}

describe('S9 bestellijst', () => {
  let http: HttpTestingController;
  beforeEach(() => {
    TestBed.configureTestingModule({ providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()] });
    http = TestBed.inject(HttpTestingController);
  });
  afterEach(() => { http.verify(); vi.restoreAllMocks(); });

  async function open(data: object = list()) {
    const f = TestBed.createComponent(OrderListPage);
    f.detectChanges();
    http.expectOne('/api/order-list').flush(data);
    await settle(f);
    return { f, el: f.nativeElement as HTMLElement };
  }

  it('AC124: per leverancier een tabel met product, sku, verwacht, aantal, prijs, regeltotaal en subtotaal; onbekende leverancier apart; totaal', async () => {
    const { el } = await open();
    const sections = [...el.querySelectorAll('section.supplier')];
    expect(sections.map((s) => s.querySelector('h2')!.textContent!.trim())).toEqual(['Henry Schein', 'Onbekende leverancier']);
    expect([...sections[0]!.querySelectorAll('thead th')].map((h) => t(h))).toEqual(['Product', 'SKU', 'Verwacht', 'Aantal', 'Laatste prijs', 'Regeltotaal']);
    const r0 = t(sections[0]!.querySelectorAll('tbody tr')[0]!);
    expect(r0).toContain('Handschoen S'); expect(r0).toContain('⛔ Op'); expect(r0).toContain('HS-1'); expect(r0).toContain('0 stuk'); expect(r0).toContain('€ 0,12'); expect(r0).toContain('€ 36,00'); expect(r0).toContain('3 doos');
    expect((el.querySelector('#qty-o') as HTMLInputElement).value).toBe('3');
    const r1 = t(sections[0]!.querySelectorAll('tbody tr')[1]!);
    expect(r1).toContain('Gaasjes'); expect(r1).toContain('⚠ Nu bestellen'); expect(r1).toContain('2 pak'); expect(r1).toContain('—');
    expect((el.querySelector('#qty-k') as HTMLInputElement).value).toBe('10');
    expect(t(sections[0]!.querySelector('tfoot')!)).toContain('€ 36,00');
    expect(t(sections[1]!.querySelector('tfoot')!)).toContain('€ 5,00');
    expect(t(el.querySelector('.order-total')!)).toContain('€ 41,00');
  });

  it('AC124: aantal aanpassen werkt lokaal: totalen rekenen mee, er gaat niets naar de server; ongeldig blokkeert niet maar markeert', async () => {
    const { f, el } = await open();
    type(el, '#qty-o', '5'); f.detectChanges();
    const s0 = el.querySelector('section.supplier')!;
    expect(t(s0.querySelectorAll('tbody tr')[0]!)).toContain('€ 60,00'); // 5 x 100 x 12 ct
    expect(t(s0.querySelector('tfoot')!)).toContain('€ 60,00');
    expect(t(el.querySelector('.order-total')!)).toContain('€ 65,00');
    type(el, '#qty-o', '2,5'); f.detectChanges();
    expect(el.querySelector('#qty-o')!.getAttribute('aria-invalid')).toBe('true');
    expect(t(el.querySelector('#qty-o-fout')!)).toContain('Vul een heel getal in');
    http.expectNone((r) => r.method !== 'GET');
  });

  it('AC124: markeer als besteld bevestigt alleen de open meldingen van die leverancier; al bevestigd (422) is geen fout; daarna herladen', async () => {
    const { f, el } = await open();
    btn(el, 'Markeer als besteld')[0]!.click();
    http.expectOne('/api/alerts/al1/ack').flush({ id: 'al1', status: 'acknowledged' });
    await settle(f);
    http.expectNone('/api/alerts/al2/ack');
    http.expectNone('/api/alerts/al3/ack');
    http.expectOne('/api/order-list').flush(list());
    await settle(f);
    expect(el.querySelector('[role=status]')?.textContent).toContain('1 melding bevestigd');
    expect(el.querySelector('[role=alert]')).toBeNull();
    // tweede leverancier met 422 op een al bevestigde melding
    btn(el, 'Markeer als besteld')[1]!.click();
    http.expectOne('/api/alerts/al3/ack').flush({ status: 422, code: 'bedrijfsregel', message: 'Deze melding is al bevestigd' }, { status: 422, statusText: 'x' });
    await settle(f);
    http.expectOne('/api/order-list').flush(list());
    await settle(f);
    expect(el.querySelector('[role=alert]')).toBeNull();
    expect(el.querySelector('[role=status]')?.textContent).toContain('0 meldingen bevestigd');
  });

  it('AC124: een andere fout bij bevestigen staat als melding', async () => {
    const { f, el } = await open();
    btn(el, 'Markeer als besteld')[0]!.click();
    http.expectOne('/api/alerts/al1/ack').flush({ status: 500, code: 'server', message: 'Er ging iets mis aan onze kant.' }, { status: 500, statusText: 'x' });
    await settle(f);
    http.expectOne('/api/order-list').flush(list());
    await settle(f);
    expect(el.querySelector('[role=alert]')?.textContent).toContain('1 melding kon niet bevestigd worden');
  });

  it('AC125: CSV volgt de aangepaste aantallen; ongeldig aantal blokkeert de CSV; print opent de printdialoog', async () => {
    const { f, el } = await open();
    const blobs: Blob[] = [];
    vi.spyOn(URL, 'createObjectURL').mockImplementation((b) => { blobs.push(b as Blob); return 'blob:x'; });
    vi.spyOn(URL, 'revokeObjectURL').mockImplementation(() => undefined);
    const click = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => undefined);
    type(el, '#qty-o', '5'); f.detectChanges();
    btn(el, 'CSV')[0]!.click();
    expect(click).toHaveBeenCalledTimes(1);
    const bytes = new Uint8Array(await blobs[0]!.arrayBuffer());
    expect([...bytes.slice(0, 3)]).toEqual([0xef, 0xbb, 0xbf]); // UTF-8 BOM voor Excel
    const csv = new TextDecoder('utf-8', { ignoreBOM: true }).decode(bytes);
    expect(csv).toContain('Henry Schein;Handschoen S;HS-1;0,000;stuk;500;doos;5;0,12;60,00\r\n');
    expect(csv).toContain('Onbekend;Zalf;;1,000;tube;5;;;1,00;5,00\r\n');
    expect(csv.startsWith('﻿Leverancier;')).toBe(true);
    type(el, '#qty-o', '-1'); f.detectChanges();
    btn(el, 'CSV')[0]!.click(); f.detectChanges();
    expect(click).toHaveBeenCalledTimes(1);
    expect(el.querySelector('[role=alert]')?.textContent).toContain('Controleer de gemarkeerde aantallen');
    const print = vi.spyOn(window, 'print').mockImplementation(() => undefined);
    btn(el, 'Print')[0]!.click();
    expect(print).toHaveBeenCalledTimes(1);
  });

  it('AC124: zonder enige prijs is subtotaal en totaal 0 (geen verzonnen bedrag)', async () => {
    const { el } = await open({ generatedOn: '2026-12-04', totalCents: 0, groups: [{ supplierId: 's9', supplierName: 'X', subtotalCents: null, items: [{ productId: 'q', name: 'Q', unit: 'st', status: 'out', expectedQty: '0.000', suggestedUnits: 4, lastUnitPriceCents: null, lineTotalCents: null, alertId: null, alertStatus: null }] }] });
    expect(t(el.querySelector('tfoot')!)).toContain('—');
    expect(t(el.querySelector('.order-total')!)).toContain('€ 0,00');
  });

  it('AC124: lege bestellijst en laadfout', async () => {
    const { el } = await open({ generatedOn: '2026-12-04', totalCents: 0, groups: [] });
    expect(el.textContent).toContain('Niets te bestellen');
    expect(btn(el, 'CSV')).toHaveLength(0);
  });

  it('AC124: laadfout toont melding met opnieuw proberen', async () => {
    const f = TestBed.createComponent(OrderListPage);
    f.detectChanges();
    http.expectOne('/api/order-list').flush({ status: 500, code: 'server', message: 'Er ging iets mis aan onze kant.' }, { status: 500, statusText: 'x' });
    await settle(f);
    const el = f.nativeElement as HTMLElement;
    expect(el.querySelector('[role=alert]')?.textContent).toContain('Er ging iets mis');
    btn(el, 'Opnieuw proberen')[0]!.click();
    http.expectOne('/api/order-list').flush(list());
    await settle(f);
    expect(el.querySelectorAll('section.supplier')).toHaveLength(2);
  });
});
