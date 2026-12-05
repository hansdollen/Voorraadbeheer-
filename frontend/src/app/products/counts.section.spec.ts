// implements: [S4, A14, A27, A12, AC147, ux.error_ux, ux.a11y, T42] — S4 tellingen: ingetrokken doorgestreept, Corrigeren/Intrekken alleen bij de laatste telling, knop Tellen
import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { provideRouter } from '@angular/router';
import { CountsSection } from './counts.section';

const flush = () => new Promise((r) => setTimeout(r, 0));
const btn = (el: ParentNode, text: string) => [...el.querySelectorAll('button')].find((b) => b.textContent!.trim() === text) as HTMLButtonElement | undefined;
const all = (el: ParentNode, text: string) => [...el.querySelectorAll('button')].filter((b) => b.textContent!.trim() === text);
function type(el: ParentNode, sel: string, value: string) {
  const i = el.querySelector(sel) as HTMLInputElement;
  i.value = value; i.dispatchEvent(new Event('input'));
}
const history = {
  movements: [], receipts: [], series: [], truncated: false,
  usage: { perDay: null, method: 'none', dataPoints: 0, windowDays: 0, countInconsistent: false },
  counts: [
    { id: 'c3', kind: 'physical', countedQty: '80.000', countedOn: '2026-03-15', expectedQtyAtCount: '10.000', userName: 'Piet', source: 'manual', voidedAt: '2026-12-05T10:00:00Z', voidedByName: 'Eva', voidReason: 'typfout' },
    { id: 'c2', kind: 'physical', countedQty: '12.000', countedOn: '2026-03-01', expectedQtyAtCount: '10.000', userName: 'Piet', source: 'import' },
    { id: 'c1', kind: 'physical', countedQty: '20.000', countedOn: '2026-02-01', expectedQtyAtCount: '0.000', userName: 'Piet', source: 'manual' },
  ],
};

describe('S4 tellingen', () => {
  let http: HttpTestingController;
  beforeEach(() => {
    TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting(), provideRouter([])] });
    http = TestBed.inject(HttpTestingController);
  });
  afterEach(() => http.verify());

  async function open() {
    const f = TestBed.createComponent(CountsSection);
    f.componentRef.setInput('productId', 'p1');
    f.componentRef.setInput('name', 'Handschoen M');
    f.componentRef.setInput('unit', 'doos');
    f.componentRef.setInput('expectedQty', '12.000');
    f.detectChanges();
    http.expectOne('/api/products/p1/history').flush(history);
    await flush(); f.detectChanges();
    return { f, el: f.nativeElement as HTMLElement };
  }
  const row = (el: HTMLElement, id: string) => el.querySelector(`tr[data-count="${id}"]`) as HTMLElement;

  it('AC147: ingetrokken telling doorgestreept met wie en reden; Corrigeren en Intrekken alleen bij de laatste niet-ingetrokken telling', async () => {
    const { el } = await open();
    expect(el.querySelectorAll('tr[data-count]').length).toBe(3);
    expect(row(el, 'c3').classList).toContain('voided');
    expect(row(el, 'c3').querySelector('s')!.textContent).toContain('80');
    expect(row(el, 'c3').textContent).toContain('Ingetrokken door Eva: typfout');
    expect(all(el, 'Corrigeren').length).toBe(1);
    expect(all(el, 'Intrekken').length).toBe(1);
    expect(btn(row(el, 'c2'), 'Corrigeren')).toBeTruthy();
    expect(btn(row(el, 'c2'), 'Intrekken')).toBeTruthy();
    expect(row(el, 'c2').textContent).toContain('01-03-2026');
    expect(row(el, 'c2').textContent).toContain('uit bestand');
    expect(btn(row(el, 'c1'), 'Intrekken')).toBeUndefined();
  });

  it('AC147: Intrekken vraagt een reden (3-200 tekens) en roept A27 aan; daarna opnieuw laden en melding', async () => {
    const { f, el } = await open();
    btn(row(el, 'c2'), 'Intrekken')!.click(); f.detectChanges();
    expect(el.querySelector('#void-qty')).toBeNull();
    type(el, '#void-reason', 'ab'); f.detectChanges();
    btn(el, 'Telling intrekken')!.click(); f.detectChanges();
    http.expectNone('/api/stock-counts/c2/void');
    expect(el.querySelector('#void-reason')!.getAttribute('aria-invalid')).toBe('true');
    expect(el.textContent).toContain('Geef een reden op (3 tot 200 tekens)');
    type(el, '#void-reason', '  telfout  '); f.detectChanges();
    btn(el, 'Telling intrekken')!.click(); f.detectChanges();
    const r = http.expectOne('/api/stock-counts/c2/void');
    expect(r.request.method).toBe('POST');
    expect(r.request.body).toEqual({ reason: 'telfout' });
    r.flush({ voidedCountId: 'c2', productId: 'p1', expectedQty: '20.000', status: 'ok' });
    await flush(); f.detectChanges();
    http.expectOne('/api/products/p1/history').flush(history);
    await flush(); f.detectChanges();
    expect(el.querySelector('[role="status"]')!.textContent).toContain('Telling ingetrokken');
    expect(el.querySelector('#void-reason')).toBeNull();
  });

  it('AC147: Corrigeren stuurt reden en nieuw aantal (komma mag, 0 mag, -1 niet); serverfout zichtbaar', async () => {
    const { f, el } = await open();
    btn(row(el, 'c2'), 'Corrigeren')!.click(); f.detectChanges();
    type(el, '#void-reason', 'typfout');
    type(el, '#void-qty', '-1'); f.detectChanges();
    btn(el, 'Correctie opslaan')!.click(); f.detectChanges();
    http.expectNone('/api/stock-counts/c2/void');
    expect(el.querySelector('#void-qty')!.getAttribute('aria-invalid')).toBe('true');
    type(el, '#void-qty', '0,5'); f.detectChanges();
    btn(el, 'Correctie opslaan')!.click(); f.detectChanges();
    const r = http.expectOne('/api/stock-counts/c2/void');
    expect(r.request.body).toEqual({ reason: 'typfout', newCountedQty: '0.5' });
    r.flush({ status: 422, code: 'bedrijfsregel', message: 'Alleen de laatste telling kan worden ingetrokken of gecorrigeerd' }, { status: 422, statusText: 'Unprocessable' });
    await flush(); f.detectChanges();
    expect(el.querySelector('[role="alert"]')!.textContent).toContain('Alleen de laatste telling');
    type(el, '#void-qty', '0'); f.detectChanges();
    btn(el, 'Correctie opslaan')!.click(); f.detectChanges();
    expect(http.expectOne('/api/stock-counts/c2/void').request.body).toEqual({ reason: 'typfout', newCountedQty: '0' });
  });

  it('AC147: knop Tellen opent het bijstellen-paneel; Annuleren sluit het intrek-formulier', async () => {
    const { f, el } = await open();
    btn(el, 'Tellen')!.click(); f.detectChanges();
    expect(el.querySelector('app-adjust-panel [role="dialog"]')).toBeTruthy();
    expect(el.querySelector('#panel-title')!.textContent).toContain('Handschoen M');
    btn(el, 'Sluiten')!.click(); f.detectChanges();
    expect(el.querySelector('app-adjust-panel')).toBeNull();
    btn(row(el, 'c2'), 'Intrekken')!.click(); f.detectChanges();
    btn(el, 'Annuleren')!.click(); f.detectChanges();
    expect(el.querySelector('#void-reason')).toBeNull();
  });
});
