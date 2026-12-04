// implements: [S6, A15, A16, ux.a11y, ux.error_ux, AC119, AC120, T35] — meldingenscherm met bevestigen en snoozen
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { AlertsPage } from './alerts.page';
import { localIsoToday, snoozeDate } from './alert-model';

const flush = () => new Promise((r) => setTimeout(r, 0));
const settle = async (f: { detectChanges(): void; whenStable(): Promise<unknown> }) => { await flush(); f.detectChanges(); await f.whenStable(); await flush(); f.detectChanges(); };
const alert = (id: string, over: Record<string, unknown> = {}) => ({
  id, kind: 'reorder_now', status: 'open', overdue: false, createdAt: '2026-12-01T06:30:00Z', productId: `p-${id}`, productName: `Product ${id}`, unit: 'doos', expectedQty: '4.000', predictedStockoutOn: '2026-12-12', ...over,
});
const list = () => [
  alert('s', { status: 'snoozed', snoozedUntil: '2026-12-10' }),
  alert('k', { status: 'acknowledged', acknowledgedAt: '2026-12-02T08:00:00Z' }),
  alert('o', { kind: 'out_of_stock', expectedQty: '0.000', predictedStockoutOn: '2026-12-04' }),
  alert('d', { overdue: true }),
  alert('r', { status: 'resolved', resolvedAt: '2026-12-03T08:00:00Z' }),
  alert('i', { kind: 'sum_mismatch', productId: null, productName: null, invoiceId: 'inv1', invoiceNumber: 'F-100', expectedQty: null, predictedStockoutOn: null }),
];
const btn = (el: ParentNode, text: string) => [...el.querySelectorAll('button')].find((b) => b.textContent?.trim() === text) as HTMLButtonElement | undefined;
const URL = '/api/alerts?status=all';

describe('S6 meldingen', () => {
  let http: HttpTestingController;
  beforeEach(() => {
    TestBed.configureTestingModule({ providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()] });
    http = TestBed.inject(HttpTestingController);
  });
  afterEach(() => http.verify());

  async function open(items: unknown[] = list()) {
    const f = TestBed.createComponent(AlertsPage);
    f.detectChanges();
    http.expectOne(URL).flush(items);
    await settle(f);
    return { f, el: f.nativeElement as HTMLElement };
  }
  const rows = (el: HTMLElement) => [...el.querySelectorAll<HTMLElement>('li.alert')];
  const text = (e: Element) => e.textContent!.replace(/\s+/g, ' ').trim();

  it('AC119: actieve meldingen, open eerst (op, dan nu bestellen), status als icoon + tekst, overdue-label, links naar product en factuur', async () => {
    const { el } = await open();
    const r = rows(el);
    expect(r).toHaveLength(5); // opgelost staat niet in het filter Actief
    expect(r.map((x) => x.dataset['status'])).toEqual(['open', 'open', 'open', 'acknowledged', 'snoozed']);
    expect(text(r[0]!)).toContain('Op: Product o'); expect(text(r[0]!)).toContain('🔔 Open'); expect(text(r[0]!)).toContain('Verwacht 0 doos, op 4-12-2026');
    expect(text(r[1]!)).toContain('Nu bestellen: Product d'); expect(text(r[1]!)).toContain('Levering uitgebleven?');
    expect(text(r[2]!)).toContain('Factuur F-100: de som klopt niet');
    expect(r[2]!.querySelector('a')?.getAttribute('href')).toBe('/facturen/inv1');
    expect(r[0]!.querySelector('a')?.getAttribute('href')).toBe('/producten/p-o');
    expect(text(r[3]!)).toContain('✓ Bevestigd');
    expect(text(r[4]!)).toContain('💤 Gesnoozed tot 10-12-2026');
    expect(btn(r[0]!, 'Bevestigen')).toBeDefined();
    expect(btn(r[3]!, 'Bevestigen')).toBeUndefined(); expect(btn(r[3]!, 'Snooze')).toBeDefined();
    expect(btn(r[4]!, 'Snooze')).toBeUndefined(); expect(btn(r[4]!, 'Bevestigen')).toBeUndefined();
  });

  it('AC119: bevestigen = POST ack, de rij toont Bevestigd en verliest de knop; een 422 staat als melding en laat de rij staan', async () => {
    const { f, el } = await open();
    btn(rows(el)[0]!, 'Bevestigen')!.click();
    const r = http.expectOne('/api/alerts/o/ack');
    expect(r.request.method).toBe('POST');
    r.flush(alert('o', { kind: 'out_of_stock', status: 'acknowledged', acknowledgedAt: '2026-12-04T09:00:00Z' }));
    await settle(f);
    const byName = (n: string) => rows(el).find((x) => x.querySelector('h2')!.textContent!.includes(n))!;
    expect(byName('Product o').dataset['status']).toBe('acknowledged'); // verschuift naar beneden: open staat eerst
    expect(btn(byName('Product o'), 'Bevestigen')).toBeUndefined();
    btn(byName('Product d'), 'Bevestigen')!.click();
    http.expectOne('/api/alerts/d/ack').flush({ status: 422, code: 'bedrijfsregel', message: 'Deze melding is al bevestigd' }, { status: 422, statusText: 'x' });
    await settle(f);
    expect(el.querySelector('[role=alert]')?.textContent).toContain('Deze melding is al bevestigd');
    expect(byName('Product d').dataset['status']).toBe('open');
  });

  it('AC119: snoozen = POST met datum vandaag + gekozen dagen (standaard 7); andere keuze; serverfout blijft zichtbaar', async () => {
    const { f, el } = await open();
    const row = rows(el)[1]!;
    const today = localIsoToday(new Date());
    btn(row, 'Snooze')!.click();
    const a = http.expectOne('/api/alerts/d/snooze');
    expect(a.request.body).toEqual({ until: snoozeDate(today, 7) });
    a.flush(alert('d', { status: 'snoozed', snoozedUntil: snoozeDate(today, 7) }));
    await settle(f);
    expect(rows(el).find((x) => x.querySelector('h2')!.textContent!.includes('Product d'))!.dataset['status']).toBe('snoozed');
    const row2 = rows(el)[0]!;
    const sel = row2.querySelector('select') as HTMLSelectElement;
    expect([...sel.options].map((o) => o.textContent!.trim())).toEqual(['1 dag', '3 dagen', '7 dagen', '14 dagen', '30 dagen']);
    sel.value = '30'; sel.dispatchEvent(new Event('change'));
    btn(row2, 'Snooze')!.click();
    const b = http.expectOne('/api/alerts/o/snooze');
    expect(b.request.body).toEqual({ until: snoozeDate(today, 30) });
    b.flush({ status: 400, code: 'validatie', message: 'Snooze maximaal 30 dagen' }, { status: 400, statusText: 'x' });
    await settle(f);
    expect(el.querySelector('[role=alert]')?.textContent).toContain('Snooze maximaal 30 dagen');
  });

  it('AC120: filter Opgelost toont opgeloste meldingen zonder acties; leeg en laadfout hebben een duidelijke melding', async () => {
    const { f, el } = await open();
    expect(btn(el, 'Actief')!.getAttribute('aria-pressed')).toBe('true');
    btn(el, 'Opgelost')!.click(); f.detectChanges();
    expect(btn(el, 'Opgelost')!.getAttribute('aria-pressed')).toBe('true');
    expect(rows(el)).toHaveLength(1);
    expect(text(rows(el)[0]!)).toContain('✔ Opgelost');
    expect(rows(el)[0]!.querySelectorAll('button')).toHaveLength(0);
  });

  it('AC120: zonder actieve meldingen staat er Geen openstaande meldingen', async () => {
    const { el } = await open([alert('r', { status: 'resolved' })]);
    expect(el.textContent).toContain('Geen openstaande meldingen');
    expect(rows(el)).toHaveLength(0);
  });

  it('AC120: laadfout toont melding met opnieuw proberen', async () => {
    const f = TestBed.createComponent(AlertsPage);
    f.detectChanges();
    http.expectOne(URL).flush({ status: 500, code: 'server', message: 'Er ging iets mis aan onze kant.' }, { status: 500, statusText: 'x' });
    await settle(f);
    const el = f.nativeElement as HTMLElement;
    expect(el.querySelector('[role=alert]')?.textContent).toContain('Er ging iets mis');
    btn(el, 'Opnieuw proberen')!.click();
    http.expectOne(URL).flush(list());
    await settle(f);
    expect(rows(el)).toHaveLength(5);
  });
});
