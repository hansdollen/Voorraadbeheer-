// implements: [S3, A8, ux.a11y, T22] — productkoppeling: toegankelijke combobox met zoeken en 'nieuw product'
import { TestBed } from '@angular/core/testing';
import { Component, signal } from '@angular/core';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { ProductPicker, PickerValue, SEARCH_DEBOUNCE_MS } from './product-picker';

@Component({
  imports: [ProductPicker],
  template: `<app-product-picker [inputId]="'p1'" [label]="'Product regel 1'" [suggestion]="'Gaas steriel'" [current]="current()" (picked)="picked.set($event)" />`,
})
class Host {
  current = signal<{ id: string; name: string } | null>(null);
  picked = signal<PickerValue | null>(null);
}

const flushAll = () => new Promise((r) => setTimeout(r, 0));
const product = (id: string, name: string) => ({ id, name, stockUnit: 'stuk', categoryId: 'c', categoryName: 'C', hasMovements: false, status: 'active', stockOnHand: '0', tracking: true, version: 0 });

describe('ProductPicker', () => {
  let http: HttpTestingController;
  beforeEach(() => {
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] });
    TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
    http = TestBed.inject(HttpTestingController);
  });
  afterEach(() => vi.useRealTimers());

  async function setup() {
    const f = TestBed.createComponent(Host);
    f.detectChanges();
    await vi.runAllTimersAsync();
    return { f, el: f.nativeElement as HTMLElement, input: (f.nativeElement as HTMLElement).querySelector('input[role=combobox]') as HTMLInputElement };
  }

  async function type(f: { detectChanges(): void }, input: HTMLInputElement, text: string) {
    input.value = text;
    input.dispatchEvent(new Event('input'));
    f.detectChanges();
  }

  it('combobox-attributen: label, aria-expanded, aria-controls, aria-autocomplete', async () => {
    const { el, input } = await setup();
    expect(el.querySelector('label[for=p1]')?.textContent).toContain('Product regel 1');
    expect(input.getAttribute('aria-expanded')).toBe('false');
    expect(input.getAttribute('aria-autocomplete')).toBe('list');
    expect(input.getAttribute('aria-controls')).toBe('p1-lijst');
  });

  it('zoekt pas na de debounce en met minstens 2 tekens; toont opties + "Nieuw product"', async () => {
    const { f, el, input } = await setup();
    await type(f, input, 'n');
    await vi.advanceTimersByTimeAsync(SEARCH_DEBOUNCE_MS);
    http.expectNone((q) => q.url === '/api/products');
    await type(f, input, 'ni');
    await vi.advanceTimersByTimeAsync(SEARCH_DEBOUNCE_MS - 1);
    http.expectNone((q) => q.url === '/api/products');
    await type(f, input, 'nit');
    await vi.advanceTimersByTimeAsync(SEARCH_DEBOUNCE_MS);
    const r = http.expectOne((q) => q.url === '/api/products' && q.params.get('q') === 'nit');
    r.flush({ items: [product('a', 'Nitril S'), product('b', 'Nitril M')], page: 0, size: 50, total: 2 });
    await vi.runAllTimersAsync();
    f.detectChanges();
    const opts = [...el.querySelectorAll('[role=option]')].map((o) => o.textContent?.trim());
    expect(opts).toEqual(['Nitril S', 'Nitril M', 'Nieuw product: nit']);
    expect(input.getAttribute('aria-expanded')).toBe('true');
  });

  it('pijltjes + Enter kiest; aria-activedescendant volgt; Esc sluit', async () => {
    const { f, el, input } = await setup();
    await type(f, input, 'nit');
    await vi.advanceTimersByTimeAsync(SEARCH_DEBOUNCE_MS);
    http.expectOne((q) => q.url === '/api/products').flush({ items: [product('a', 'Nitril S'), product('b', 'Nitril M')], page: 0, size: 50, total: 2 });
    await vi.runAllTimersAsync();
    f.detectChanges();
    input.dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowDown' }));
    input.dispatchEvent(new KeyboardEvent('keydown', { key: 'ArrowDown' }));
    f.detectChanges();
    const active = input.getAttribute('aria-activedescendant');
    expect(el.querySelector('#' + active)?.textContent?.trim()).toBe('Nitril M');
    input.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter' }));
    f.detectChanges();
    expect(f.componentInstance.picked()).toEqual({ kind: 'product', product: { id: 'b', name: 'Nitril M', stockUnit: 'stuk' } });
    expect(input.getAttribute('aria-expanded')).toBe('false');
    await type(f, input, 'gaas');
    await vi.advanceTimersByTimeAsync(SEARCH_DEBOUNCE_MS);
    http.expectOne((q) => q.url === '/api/products').flush({ items: [], page: 0, size: 50, total: 0 });
    await vi.runAllTimersAsync();
    f.detectChanges();
    expect(input.getAttribute('aria-expanded')).toBe('true');
    input.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' }));
    f.detectChanges();
    expect(input.getAttribute('aria-expanded')).toBe('false');
  });

  it('"Nieuw product" geeft de getypte naam, of de omschrijving van de factuur als er niets getypt is', async () => {
    const { f, el, input } = await setup();
    input.dispatchEvent(new Event('focus'));
    f.detectChanges();
    const opt = [...el.querySelectorAll('[role=option]')].find((o) => o.textContent?.includes('Nieuw product')) as HTMLElement;
    expect(opt.textContent).toContain('Gaas steriel');
    opt.dispatchEvent(new MouseEvent('mousedown'));
    f.detectChanges();
    expect(f.componentInstance.picked()).toEqual({ kind: 'new', name: 'Gaas steriel' });
  });

  it('huidige koppeling staat als waarde in het veld', async () => {
    const f = TestBed.createComponent(Host);
    f.componentInstance.current.set({ id: 'p1', name: 'Nitril M' });
    f.detectChanges();
    await vi.runAllTimersAsync();
    f.detectChanges();
    expect(((f.nativeElement as HTMLElement).querySelector('input[role=combobox]') as HTMLInputElement).value).toBe('Nitril M');
  });
});
