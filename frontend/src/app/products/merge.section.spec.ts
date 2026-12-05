// implements: [S4, A10, A24, DR9, AS28, ux.error_ux.P1, ux.error_ux.P2, ux.a11y, AC127, T35] — samenvoegen: zoeken, preview, bevestigen (alleen P1)
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { MergeSection } from './merge.section';
import { ProductPage } from './product.page';
import { AuthService } from '../auth/auth.service';

const flush = () => new Promise((r) => setTimeout(r, 0));
const settle = async (f: { detectChanges(): void; whenStable(): Promise<unknown> }) => { await flush(); f.detectChanges(); await f.whenStable(); await flush(); f.detectChanges(); };
const prod = (id: string, name: string, unit = 'doos') => ({ id, name, categoryId: 'c1', categoryName: 'Handschoenen', stockUnit: unit, tracking: true, status: 'active', stockOnHand: '1.000', hasMovements: true, version: 1 });
const preview = (over: Record<string, unknown> = {}) => ({
  alertsClosing: 2, articlesMoving: 3, expectedAfter: '15.500', expectedBefore: '12.500', expectedSource: '3.000', expiresAt: '2026-12-04T12:15:00Z', factor: '1.000000', intoProductId: 'p2', previewToken: 'tok', ...over,
});
const btn = (el: ParentNode, text: string) => [...el.querySelectorAll('button')].find((b) => b.textContent?.trim() === text) as HTMLButtonElement | undefined;
function type(el: ParentNode, sel: string, value: string) {
  const i = el.querySelector(sel) as HTMLInputElement;
  i.value = value; i.dispatchEvent(new Event('input')); i.dispatchEvent(new Event('change'));
}

describe('S4 samenvoegen', () => {
  let http: HttpTestingController;
  beforeEach(() => {
    TestBed.configureTestingModule({ providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()] });
    http = TestBed.inject(HttpTestingController);
  });
  afterEach(() => http.verify());

  async function open() {
    const f = TestBed.createComponent(MergeSection);
    f.componentRef.setInput('productId', 'p1');
    f.componentRef.setInput('name', 'Handschoen S');
    f.componentRef.setInput('unit', 'stuk');
    f.detectChanges();
    await f.whenStable();
    const el = f.nativeElement as HTMLElement;
    const merged: unknown[] = [];
    f.componentInstance.merged.subscribe((m) => merged.push(m));
    return { f, el, merged };
  }

  async function search(f: Awaited<ReturnType<typeof open>>['f'], el: HTMLElement) {
    type(el, '#merge-zoek', 'hand');
    btn(el, 'Zoeken')!.click();
    const r = http.expectOne((x) => x.url === '/api/products');
    expect(r.request.params.get('q')).toBe('hand'); expect(r.request.params.get('status')).toBe('active');
    r.flush({ items: [prod('p1', 'Handschoen S'), prod('p2', 'Handschoen M', 'doos')], page: 0, size: 50, total: 2 });
    await settle(f);
  }

  it('AC127: zoeken toont doelproducten zonder het product zelf; kiezen; factor standaard 1; preview vraagt POST met doel en factor', async () => {
    const { f, el } = await open();
    expect(el.querySelector('h2')?.textContent).toContain('Samenvoegen');
    expect(btn(el, 'Voorbeeld bekijken')).toBeUndefined(); // eerst een doel kiezen
    await search(f, el);
    const radios = [...el.querySelectorAll<HTMLInputElement>('input[type=radio][name=merge-doel]')];
    expect(radios).toHaveLength(1);
    expect(el.querySelector(`label[for="${radios[0]!.id}"]`)?.textContent).toContain('Handschoen M');
    radios[0]!.click(); f.detectChanges();
    expect((el.querySelector('#merge-factor') as HTMLInputElement).value).toBe('1');
    btn(el, 'Voorbeeld bekijken')!.click();
    const r = http.expectOne('/api/products/p1/merge-preview');
    expect(r.request.method).toBe('POST');
    expect(r.request.body).toEqual({ intoProductId: 'p2', factor: '1' });
    r.flush(preview({ warning: 'De eenheid van het te verdwijnen product (\'stuk\') verschilt van die van het doelproduct (\'doos\'), maar de factor is 1 — controleer dat' }));
    await settle(f);
    const text = el.querySelector('.merge-preview')!.textContent!.replace(/\s+/g, ' ');
    expect(text).toContain('Doelproduct nu: 12,5 doos'); expect(text).toContain('Dit product nu: 3 stuk'); expect(text).toContain('Na samenvoegen: 15,5 doos');
    expect(text).toContain('3 artikelen verhuizen'); expect(text).toContain('2 meldingen worden gesloten');
    expect(el.querySelector('.merge-preview [role=alert]')?.textContent).toContain('verschilt van die van het doelproduct');
  });

  it('AC127: ongeldige factor geeft een melding en stuurt niets; aanpassen na het voorbeeld laat het voorbeeld vervallen', async () => {
    const { f, el } = await open();
    await search(f, el);
    (el.querySelector('input[type=radio]') as HTMLInputElement).click(); f.detectChanges();
    type(el, '#merge-factor', '0'); btn(el, 'Voorbeeld bekijken')!.click(); f.detectChanges();
    expect(el.querySelector('#merge-factor')!.getAttribute('aria-invalid')).toBe('true');
    expect(el.querySelector('#merge-factor-fout')?.textContent).toContain('Factor moet groter dan 0 zijn');
    http.expectNone('/api/products/p1/merge-preview');
    type(el, '#merge-factor', '2,5'); btn(el, 'Voorbeeld bekijken')!.click();
    const r = http.expectOne('/api/products/p1/merge-preview');
    expect(r.request.body).toEqual({ intoProductId: 'p2', factor: '2.5' });
    r.flush(preview({ factor: '2.500000' }));
    await settle(f);
    expect(el.querySelector('.merge-preview')).not.toBeNull();
    type(el, '#merge-factor', '3'); f.detectChanges();
    expect(el.querySelector('.merge-preview')).toBeNull();
    expect(btn(el, 'Samenvoegen…')).toBeUndefined();
  });

  it('AC127: bevestigen gaat via een dialoog die het effect noemt en dat het niet terug kan; annuleren sluit; bevestigen = POST met token en meldt het resultaat', async () => {
    const { f, el, merged } = await open();
    await search(f, el);
    (el.querySelector('input[type=radio]') as HTMLInputElement).click(); f.detectChanges();
    type(el, '#merge-factor', '2,5');
    btn(el, 'Voorbeeld bekijken')!.click();
    http.expectOne('/api/products/p1/merge-preview').flush(preview({ factor: '2.500000' }));
    await settle(f);
    btn(el, 'Samenvoegen…')!.click(); f.detectChanges();
    const dlg = el.querySelector('[role=dialog]') as HTMLElement;
    expect(dlg.getAttribute('aria-modal')).toBe('true');
    expect(dlg.textContent).toContain('Handschoen S verdwijnt'); expect(dlg.textContent).toContain('Handschoen M'); expect(dlg.textContent).toContain('niet worden teruggedraaid');
    btn(dlg, 'Annuleren')!.click(); f.detectChanges();
    expect(el.querySelector('[role=dialog]')).toBeNull();
    btn(el, 'Samenvoegen…')!.click(); f.detectChanges();
    btn(el.querySelector('[role=dialog]')!, 'Samenvoegen')!.click();
    const r = http.expectOne('/api/products/p1/merge');
    expect(r.request.method).toBe('POST');
    expect(r.request.body).toEqual({ intoProductId: 'p2', factor: '2.5', previewToken: 'tok' });
    r.flush({ productId: 'p2', status: 'merged', expectedBefore: '12.500', startpoint: '15.500', articlesMoved: 3, alertsResolved: 2 });
    await settle(f);
    expect(el.querySelector('[role=dialog]')).toBeNull();
    expect(merged).toEqual([{ productId: 'p2', status: 'merged', expectedBefore: '12.500', startpoint: '15.500', articlesMoved: 3, alertsResolved: 2 }]);
  });

  it('AC127: een ander doel kiezen laat het voorbeeld vervallen; dubbel klikken op Voorbeeld stuurt één verzoek', async () => {
    const { f, el } = await open();
    type(el, '#merge-zoek', 'hand');
    btn(el, 'Zoeken')!.click();
    http.expectOne((x) => x.url === '/api/products').flush({ items: [prod('p2', 'Handschoen M'), prod('p3', 'Handschoen L')], page: 0, size: 50, total: 2 });
    await settle(f);
    const radios = el.querySelectorAll<HTMLInputElement>('input[type=radio]');
    radios[0]!.click(); f.detectChanges();
    const b = btn(el, 'Voorbeeld bekijken')!;
    b.click(); b.click();
    http.expectOne('/api/products/p1/merge-preview').flush(preview());
    await settle(f);
    expect(el.querySelector('.merge-preview')).not.toBeNull();
    radios[1]!.click(); f.detectChanges();
    expect(el.querySelector('.merge-preview')).toBeNull();
  });

  it('AC127: een serverfout bij bevestigen (verlopen token) staat in de dialoog en er wordt niets gemeld', async () => {
    const { f, el, merged } = await open();
    await search(f, el);
    (el.querySelector('input[type=radio]') as HTMLInputElement).click(); f.detectChanges();
    btn(el, 'Voorbeeld bekijken')!.click();
    http.expectOne('/api/products/p1/merge-preview').flush(preview());
    await settle(f);
    btn(el, 'Samenvoegen…')!.click(); f.detectChanges();
    btn(el.querySelector('[role=dialog]')!, 'Samenvoegen')!.click();
    http.expectOne('/api/products/p1/merge').flush({ status: 422, code: 'bedrijfsregel', message: 'Het voorbeeld is verlopen; vraag het opnieuw op' }, { status: 422, statusText: 'x' });
    await settle(f);
    expect(el.querySelector('[role=dialog] [role=alert]')?.textContent).toContain('Het voorbeeld is verlopen');
    expect(merged).toEqual([]);
  });

  it('AC127: alleen P1 ziet de sectie op het productdetail', async () => {
    const mk = async (role: string) => {
      TestBed.inject(AuthService).session.set({ mfaPending: false, practiceId: 'x', role, userId: 'u' });
      const f = TestBed.createComponent(ProductPage);
      f.componentRef.setInput('id', 'p1');
      await f.whenStable(); await flush();
      for (const r of http.match(() => true)) {
        if (r.request.url === '/api/products/p1') r.flush({ ...prod('p1', 'Handschoen S'), version: 2 });
        else if (r.request.url === '/api/categories') r.flush([]);
        else if (r.request.url === '/api/supplier-articles') r.flush([]);
        else throw new Error('onverwacht ' + r.request.url);
      }
      await settle(f);
      // T42: het productdetail laadt ook de tellingen (A14)
      http.match((r) => r.url === '/api/products/p1/history').forEach((r) => r.flush({ counts: [], movements: [], receipts: [], series: [], truncated: false, usage: { perDay: null, method: 'none', dataPoints: 0, windowDays: 0, countInconsistent: false } }));
      await settle(f);
      return f.nativeElement as HTMLElement;
    };
    expect((await mk('R1')).querySelector('app-merge')).not.toBeNull();
    TestBed.resetTestingModule();
    TestBed.configureTestingModule({ providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()] });
    http = TestBed.inject(HttpTestingController);
    expect((await mk('R2')).querySelector('app-merge')).toBeNull();
  });
});
