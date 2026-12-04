// implements: [S4, A10, A24, DR9, AS28, ux.error_ux.P1, ux.a11y, AC127, T35] — samenvoegen (alleen P1): doel zoeken, voorbeeld, bevestigingsdialoog
import { Component, ElementRef, computed, inject, input, output, signal } from '@angular/core';
import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { firstValueFrom } from 'rxjs';
import type { components } from '../api/schema';
import { errorMessage } from '../api/http-errors';
import { trapFocus } from '../shared/focus-trap';
import { MergePreview, parseFactor, previewLines } from './merge-model';

type ProductView = components['schemas']['ProductView'];
type MergeResult = components['schemas']['MergeResult'];
const msg = (e: unknown) => (e instanceof HttpErrorResponse ? errorMessage(e) : 'Er ging iets mis. Probeer het opnieuw.');

@Component({
  selector: 'app-merge',
  template: `
    <section class="merge" aria-labelledby="h-merge">
      <h2 id="h-merge">Samenvoegen</h2>
      <p class="hint">Voeg {{ name() }} samen met een ander product, bijvoorbeeld bij een ander merk of een andere verpakking. De voorraad en de artikelen gaan over naar het doelproduct. Dit kan niet ongedaan worden gemaakt.</p>
      <label for="merge-zoek">Zoek het doelproduct</label>
      <input id="merge-zoek" type="search" autocomplete="off" [value]="q()" (input)="q.set($any($event.target).value)" (keydown.enter)="search()" />
      <button type="button" (click)="search()">Zoeken</button>
      @if (searchError()) { <p role="alert" class="error">{{ searchError() }}</p> }
      @if (results(); as list) {
        @if (list.length === 0) { <p class="empty">Geen producten gevonden</p> }
        @else {
          <fieldset>
            <legend>Doelproduct</legend>
            @for (p of list; track p.id) {
              <div class="check">
                <input type="radio" name="merge-doel" [id]="'merge-doel-' + p.id" [checked]="target()?.id === p.id" (change)="pick(p)" />
                <label [for]="'merge-doel-' + p.id">{{ p.name }} <span class="unit">({{ p.stockUnit }})</span></label>
              </div>
            }
          </fieldset>
        }
      }
      @if (target(); as t) {
        <label for="merge-factor">Factor: 1 {{ unit() }} van {{ name() }} = … {{ t.stockUnit }}</label>
        <input id="merge-factor" inputmode="decimal" autocomplete="off" [value]="factor()" (input)="setFactor($any($event.target).value)"
               [attr.aria-invalid]="factorError() ? 'true' : null" [attr.aria-describedby]="factorError() ? 'merge-factor-fout' : null" />
        @if (factorError()) { <span class="field-error" id="merge-factor-fout">{{ factorError() }}</span> }
        <button type="button" (click)="previewMerge()">Voorbeeld bekijken</button>
      }
      @if (previewError()) { <p role="alert" class="error">{{ previewError() }}</p> }
      @if (preview(); as p) {
        <div class="merge-preview">
          <h3>Wat er gebeurt</h3>
          <ul>@for (l of lines(); track l) { <li>{{ l }}</li> }</ul>
          @if (p.warning) { <p role="alert" class="error">{{ p.warning }}</p> }
          <button type="button" (click)="askConfirm($event)">Samenvoegen…</button>
        </div>
      }
      @if (confirming()) {
        <div class="backdrop">
          <div class="dialog" role="dialog" aria-modal="true" aria-labelledby="merge-titel" (keydown)="onKey($event)">
            <h2 id="merge-titel">{{ name() }} samenvoegen?</h2>
            <p>{{ name() }} verdwijnt en gaat op in {{ target()?.name }}.</p>
            <ul>@for (l of lines(); track l) { <li>{{ l }}</li> }</ul>
            <p><strong>Dit kan niet worden teruggedraaid.</strong></p>
            @if (mergeError()) { <p role="alert" class="error">{{ mergeError() }}</p> }
            <div class="dialog-actions">
              <button type="button" (click)="cancel()">Annuleren</button>
              <button type="button" class="primary" (click)="confirm()">Samenvoegen</button>
            </div>
          </div>
        </div>
      }
    </section>
  `,
})
export class MergeSection {
  private readonly http = inject(HttpClient);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  readonly productId = input.required<string>();
  readonly name = input.required<string>();
  readonly unit = input.required<string>();
  readonly merged = output<MergeResult>();

  readonly q = signal('');
  readonly results = signal<ProductView[] | null>(null);
  readonly searchError = signal('');
  readonly target = signal<ProductView | null>(null);
  readonly factor = signal('1');
  readonly factorError = signal('');
  readonly preview = signal<MergePreview | null>(null);
  readonly previewError = signal('');
  readonly confirming = signal(false);
  readonly mergeError = signal('');
  readonly lines = computed(() => {
    const p = this.preview();
    const t = this.target();
    return p && t ? previewLines(p, t.stockUnit, this.unit()) : [];
  });
  private opener: HTMLElement | null = null;
  private busy = false;
  /** Gefactoriseerde waarde waarmee het voorbeeld is opgevraagd; het bevestigen gebruikt precies die. */
  private previewFactor = '';

  async search(): Promise<void> {
    this.searchError.set('');
    try {
      const page = await firstValueFrom(this.http.get<components['schemas']['ProductPage']>('/api/products', { params: { q: this.q().trim(), status: 'active' } }));
      this.results.set(page.items.filter((p) => p.id !== this.productId() && p.status === 'active'));
    } catch (e) { this.searchError.set(msg(e)); }
  }

  pick(p: ProductView): void {
    this.target.set(p);
    this.dropPreview();
  }

  setFactor(v: string): void {
    this.factor.set(v);
    this.factorError.set('');
    this.dropPreview();
  }

  private dropPreview(): void {
    this.preview.set(null);
    this.previewError.set('');
  }

  async previewMerge(): Promise<void> {
    const t = this.target();
    if (!t || this.busy) return;
    this.previewError.set('');
    const f = parseFactor(this.factor());
    if (!f.ok) { this.factorError.set(f.error); return; }
    this.factorError.set('');
    this.busy = true;
    try {
      this.preview.set(await firstValueFrom(this.http.post<MergePreview>(`/api/products/${this.productId()}/merge-preview`, { intoProductId: t.id, factor: f.value })));
      this.previewFactor = f.value;
    } catch (e) { this.preview.set(null); this.previewError.set(msg(e)); }
    finally { this.busy = false; }
  }

  askConfirm(e: Event): void {
    this.opener = e.currentTarget as HTMLElement;
    this.mergeError.set('');
    this.confirming.set(true);
  }

  cancel(): void {
    this.confirming.set(false);
    this.opener?.focus();
  }

  onKey(e: KeyboardEvent): void {
    if (e.key === 'Escape') { e.stopPropagation(); this.cancel(); return; }
    trapFocus(e, this.host.nativeElement.querySelector('[role=dialog]'));
  }

  async confirm(): Promise<void> {
    const t = this.target();
    const p = this.preview();
    if (!t || !p || this.busy) return;
    this.busy = true;
    this.mergeError.set('');
    try {
      const r = await firstValueFrom(this.http.post<MergeResult>(`/api/products/${this.productId()}/merge`, { intoProductId: t.id, factor: this.previewFactor, previewToken: p.previewToken }));
      this.confirming.set(false);
      this.merged.emit(r);
    } catch (e) { this.mergeError.set(msg(e)); }
    finally { this.busy = false; }
  }
}
