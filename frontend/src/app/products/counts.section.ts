// implements: [S4, A14, A27, A12, AC147, ux.error_ux, ux.a11y, T42] — S4 tellingen: ingetrokken doorgestreept, Corrigeren/Intrekken alleen bij de laatste telling, knop Tellen
import { Component, OnInit, computed, inject, input, signal } from '@angular/core';
import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { firstValueFrom } from 'rxjs';
import type { components } from '../api/schema';
import { errorMessage } from '../api/http-errors';
import { formatDecimalNl } from '../shared/money';
import { AdjustPanel } from '../stock/adjust-panel';
import { CountView, voidableCountId } from '../stock/import-model';
import { DashItem, parseCount } from '../stock/stock-model';

type ProductHistory = components['schemas']['ProductHistory'];
type Mode = { id: string; correct: boolean } | null;
const msg = (e: unknown) => (e instanceof HttpErrorResponse ? errorMessage(e) : 'Er ging iets mis. Probeer het opnieuw.');
const dmy = (iso: string) => { const m = iso.match(/^(\d{4})-(\d{2})-(\d{2})/); return m ? `${m[3]}-${m[2]}-${m[1]}` : iso; };
const SOURCE: Record<string, string> = { manual: 'handmatig', import: 'uit bestand' };

@Component({
  selector: 'app-counts',
  imports: [AdjustPanel],
  template: `
    <section aria-labelledby="h-tellingen">
      <h2 id="h-tellingen">Tellingen</h2>
      <button type="button" class="primary" (click)="panel.set(true)">Tellen</button>
      @if (notice()) { <p role="status" class="notice">{{ notice() }}</p> }
      @if (loadError()) { <p role="alert" class="error">{{ loadError() }}</p> }
      @if (counts().length === 0 && !loadError()) {
        <p class="empty">Nog geen tellingen.</p>
      } @else if (counts().length > 0) {
        <table class="counts">
          <caption class="visually-hidden">Tellingen van {{ name() }}</caption>
          <thead><tr><th scope="col">Datum</th><th scope="col">Geteld</th><th scope="col">Verwacht</th><th scope="col">Door</th><th scope="col"><span class="visually-hidden">Actie</span></th></tr></thead>
          <tbody>
            @for (c of counts(); track c.id) {
              <tr [attr.data-count]="c.id" [class.voided]="!!c.voidedAt">
                <td>{{ date(c.countedOn) }}</td>
                <td>
                  @if (c.voidedAt) { <s>{{ qty(c.countedQty) }} {{ unit() }}</s> } @else { {{ qty(c.countedQty) }} {{ unit() }} }
                  @if (c.kind === 'merge') { <span class="hint">(samenvoeg-startpunt)</span> }
                </td>
                <td>{{ qty(c.expectedQtyAtCount) }}</td>
                <td>
                  {{ c.userName ?? '—' }} <span class="hint">({{ source(c.source) }})</span>
                  @if (c.voidedAt) { <br /><span class="hint">Ingetrokken door {{ c.voidedByName ?? 'onbekend' }}: {{ c.voidReason }}</span> }
                </td>
                <td>
                  @if (c.id === voidable()) {
                    <button type="button" (click)="start(c.id, true)">Corrigeren</button>
                    <button type="button" (click)="start(c.id, false)">Intrekken</button>
                  }
                </td>
              </tr>
            }
          </tbody>
        </table>
      }
      @if (mode(); as m) {
        <form class="void-form" (submit)="submit($event)" novalidate [attr.aria-label]="m.correct ? 'Telling corrigeren' : 'Telling intrekken'">
          <p>{{ m.correct ? 'De telling wordt ingetrokken en vervangen door het nieuwe aantal op dezelfde datum.' : 'De telling wordt ingetrokken; de verwachte voorraad wordt opnieuw berekend.' }}</p>
          @if (m.correct) {
            <label for="void-qty">Juiste aantal ({{ unit() }})</label>
            <input id="void-qty" inputmode="decimal" autocomplete="off" [value]="newQty()" (input)="newQty.set($any($event.target).value)"
                   [attr.aria-invalid]="field() === 'qty' ? 'true' : null" aria-describedby="void-qty-fout" />
            <span id="void-qty-fout" class="field-error">{{ field() === 'qty' ? fieldError() : '' }}</span>
          }
          <label for="void-reason">Reden</label>
          <input id="void-reason" autocomplete="off" maxlength="200" [value]="reason()" (input)="reason.set($any($event.target).value)"
                 [attr.aria-invalid]="field() === 'reason' ? 'true' : null" aria-describedby="void-reason-fout" />
          <span id="void-reason-fout" class="field-error">{{ field() === 'reason' ? fieldError() : '' }}</span>
          @if (error()) { <p role="alert" class="error">{{ error() }}</p> }
          <div class="dialog-actions">
            <button type="submit" class="primary">{{ m.correct ? 'Correctie opslaan' : 'Telling intrekken' }}</button>
            <button type="button" (click)="cancel()">Annuleren</button>
          </div>
        </form>
      }
      @if (panel()) {
        <app-adjust-panel [item]="item()" (closed)="panel.set(false)" (saved)="onSaved($event)" />
      }
    </section>
  `,
})
export class CountsSection implements OnInit {
  private readonly http = inject(HttpClient);
  readonly productId = input.required<string>();
  readonly name = input.required<string>();
  readonly unit = input.required<string>();
  readonly expectedQty = input<string>('0');

  readonly counts = signal<CountView[]>([]);
  readonly voidable = computed(() => voidableCountId(this.counts()));
  readonly mode = signal<Mode>(null);
  readonly reason = signal('');
  readonly newQty = signal('');
  readonly field = signal<'' | 'reason' | 'qty'>('');
  readonly fieldError = signal('');
  readonly error = signal('');
  readonly notice = signal('');
  readonly loadError = signal('');
  readonly panel = signal(false);
  /** Verwacht nu = laatste punt van de reeks uit A14 (DR1), anders de meegegeven waarde. */
  private readonly expectedNow = signal<string | null>(null);
  /** Het paneel van S1 verwacht een dashboardregel; alleen naam, eenheid, id en verwacht worden gebruikt. */
  readonly item = computed(() => ({ productId: this.productId(), name: this.name(), unit: this.unit(), expectedQty: this.expectedNow() ?? this.expectedQty() }) as DashItem);
  private busy = false;

  readonly date = dmy;
  readonly qty = formatDecimalNl;
  source(s: string): string { return SOURCE[s] ?? s; }

  ngOnInit(): void { void this.load(); }

  async load(): Promise<void> {
    try {
      const h = await firstValueFrom(this.http.get<ProductHistory>(`/api/products/${this.productId()}/history`));
      this.counts.set(h.counts);
      this.expectedNow.set(h.series.at(-1)?.expectedQty ?? null);
      this.loadError.set('');
    } catch (e) { this.loadError.set(msg(e)); }
  }

  start(id: string, correct: boolean): void {
    this.mode.set({ id, correct });
    this.reason.set(''); this.newQty.set(''); this.field.set(''); this.fieldError.set(''); this.error.set(''); this.notice.set('');
  }

  cancel(): void { this.mode.set(null); }

  private invalid(field: 'reason' | 'qty', message: string): void { this.field.set(field); this.fieldError.set(message); }

  async submit(ev: Event): Promise<void> {
    ev.preventDefault();
    const m = this.mode();
    if (!m || this.busy) return;
    this.error.set('');
    const body: { reason: string; newCountedQty?: string } = { reason: this.reason().trim() };
    if (m.correct) {
      const q = parseCount(this.newQty());
      if (!q.ok) return this.invalid('qty', q.error);
      body.newCountedQty = q.value;
    }
    if (body.reason.length < 3 || body.reason.length > 200) return this.invalid('reason', 'Geef een reden op (3 tot 200 tekens)');
    this.field.set('');
    this.busy = true;
    try {
      await firstValueFrom(this.http.post(`/api/stock-counts/${m.id}/void`, body));
      this.mode.set(null);
      this.notice.set(m.correct ? 'Telling gecorrigeerd' : 'Telling ingetrokken');
      await this.load();
    } catch (e) { this.error.set(msg(e)); }
    finally { this.busy = false; }
  }

  onSaved(message: string): void {
    this.panel.set(false);
    this.notice.set(message);
    void this.load();
  }
}
