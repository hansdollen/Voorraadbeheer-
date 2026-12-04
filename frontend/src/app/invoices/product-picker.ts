// implements: [S3, A8, ux.a11y, T22] — productkoppeling als ARIA-combobox (zoeken in A8, 'Nieuw product' met voorgevulde naam)
import { Component, ElementRef, OnDestroy, effect, inject, input, output, signal, viewChild } from '@angular/core';
import { HttpClient, HttpParams } from '@angular/common/http';
import { firstValueFrom } from 'rxjs';
import type { components } from '../api/schema';

type ProductPage = components['schemas']['ProductPage'];
export const SEARCH_DEBOUNCE_MS = 250;
export const MIN_QUERY = 2;
export type PickerValue = { kind: 'product'; product: { id: string; name: string; stockUnit: string } } | { kind: 'new'; name: string };
interface Option { id: string; label: string; value: PickerValue }

@Component({
  selector: 'app-product-picker',
  template: `
    <label [for]="inputId()" class="visually-hidden">{{ label() }}</label>
    <div class="combo">
      <input #box [id]="inputId()" role="combobox" type="text" autocomplete="off" [disabled]="disabled()"
             aria-autocomplete="list" [attr.aria-expanded]="open()" [attr.aria-controls]="inputId() + '-lijst'"
             [attr.aria-activedescendant]="active() >= 0 ? inputId() + '-opt-' + active() : null"
             [value]="text()" placeholder="Zoek product…"
             (input)="onInput($event)" (focus)="onFocus()" (blur)="close()" (keydown)="onKey($event)" />
      <ul [id]="inputId() + '-lijst'" role="listbox" [attr.aria-label]="label()" [hidden]="!open()">
        @for (o of options(); track o.id; let i = $index) {
          <li role="option" [id]="inputId() + '-opt-' + i" [attr.aria-selected]="i === active()" [class.active]="i === active()"
              (mousedown)="$event.preventDefault(); choose(o)">{{ o.label }}</li>
        }
      </ul>
      @if (loading()) { <span class="visually-hidden" aria-live="polite">Zoeken…</span> }
    </div>
  `,
})
export class ProductPicker implements OnDestroy {
  private readonly http = inject(HttpClient);
  readonly inputId = input.required<string>();
  readonly label = input.required<string>();
  readonly suggestion = input<string>('');
  readonly current = input<{ id: string; name: string } | null>(null);
  readonly disabled = input(false);
  readonly picked = output<PickerValue>();

  readonly text = signal('');
  readonly open = signal(false);
  readonly active = signal(-1);
  readonly options = signal<Option[]>([]);
  readonly loading = signal(false);
  private timer: ReturnType<typeof setTimeout> | null = null;
  private seq = 0;
  readonly box = viewChild<ElementRef<HTMLInputElement>>('box');

  constructor() {
    effect(() => this.text.set(this.current()?.name ?? ''));
  }

  ngOnDestroy(): void {
    if (this.timer) clearTimeout(this.timer);
  }

  private newOption(): Option {
    const name = this.text().trim() || this.suggestion();
    return { id: 'nieuw', label: `Nieuw product: ${name}`, value: { kind: 'new', name } };
  }

  onFocus(): void {
    if (!this.text().trim() || this.text() === this.current()?.name) {
      this.options.set([this.newOption()]);
      this.active.set(-1);
      this.open.set(true);
    }
  }

  onInput(e: Event): void {
    this.text.set((e.target as HTMLInputElement).value);
    if (this.timer) clearTimeout(this.timer);
    const q = this.text().trim();
    if (q.length < MIN_QUERY) {
      this.options.set([this.newOption()]);
      return;
    }
    this.timer = setTimeout(() => void this.search(q), SEARCH_DEBOUNCE_MS);
  }

  private async search(q: string): Promise<void> {
    const mine = ++this.seq;
    this.loading.set(true);
    try {
      const page = await firstValueFrom(this.http.get<ProductPage>('/api/products', { params: new HttpParams().set('q', q) }));
      if (mine !== this.seq) return; // verouderd antwoord
      this.options.set([
        ...page.items.map((p) => ({ id: p.id, label: p.name, value: { kind: 'product' as const, product: { id: p.id, name: p.name, stockUnit: p.stockUnit } } })),
        this.newOption(),
      ]);
      this.active.set(-1);
      this.open.set(true);
    } catch {
      this.options.set([this.newOption()]);
    } finally {
      if (mine === this.seq) this.loading.set(false);
    }
  }

  onKey(e: KeyboardEvent): void {
    const n = this.options().length;
    if (e.key === 'ArrowDown') {
      e.preventDefault();
      if (!this.open()) this.open.set(true);
      this.active.set(n ? (this.active() + 1) % n : -1);
    } else if (e.key === 'ArrowUp') {
      e.preventDefault();
      this.active.set(n ? (this.active() - 1 + n) % n : -1);
    } else if (e.key === 'Enter' && this.open() && this.active() >= 0) {
      e.preventDefault();
      const o = this.options()[this.active()];
      if (o) this.choose(o);
    } else if (e.key === 'Escape') {
      this.close();
    }
  }

  choose(o: Option): void {
    this.text.set(o.value.kind === 'product' ? o.value.product.name : o.value.name);
    this.picked.emit(o.value);
    this.close();
  }

  close(): void {
    this.open.set(false);
    this.active.set(-1);
  }
}
