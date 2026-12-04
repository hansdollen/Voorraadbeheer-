// implements: [S1, A12, A13, A9, ux.a11y, AC113, AC114, AC115, AC116, T34] — bijstellen-paneel: telling, correctie, verbruik (modale dialoog met focusval)
import { AfterViewInit, Component, ElementRef, inject, input, output, signal } from '@angular/core';
import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { RouterLink } from '@angular/router';
import { firstValueFrom } from 'rxjs';
import type { components } from '../api/schema';
import { errorMessage } from '../api/http-errors';
import { formatDecimalNl } from '../shared/money';
import { DashItem, parseCount, parseDelta, parseWeeklyUsage, weeklyUsage } from './stock-model';

type ProductView = components['schemas']['ProductView'];
type CountResult = components['schemas']['CountResult'];
type AdjustResult = components['schemas']['AdjustResult'];
type Tab = 'telling' | 'correctie' | 'verbruik' | 'instellingen';
const TABS: { id: Tab; label: string }[] = [
  { id: 'telling', label: 'Telling' }, { id: 'correctie', label: 'Correctie' }, { id: 'verbruik', label: 'Verbruik' }, { id: 'instellingen', label: 'Instellingen' },
];
const FOCUSABLE = 'button, input, a[href], select, textarea';

function todayIso(): string {
  const d = new Date();
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
}

@Component({
  selector: 'app-adjust-panel',
  imports: [RouterLink],
  template: `
    <div class="backdrop">
      <div class="dialog panel" role="dialog" aria-modal="true" aria-labelledby="panel-title" (keydown)="onKey($event)">
        <div class="panel-head">
          <h2 id="panel-title">{{ item().name }}</h2>
          <button type="button" (click)="closed.emit()">Sluiten</button>
        </div>
        <p>Verwacht nu: {{ expected() }} {{ item().unit }}</p>
        <div role="tablist" aria-label="Bijstellen" class="tabs">
          @for (t of tabs; track t.id) {
            <button type="button" role="tab" [attr.aria-selected]="tab() === t.id" [attr.aria-controls]="'tab-' + t.id" (click)="select(t.id)">{{ t.label }}</button>
          }
        </div>
        <div role="tabpanel" [id]="'tab-' + tab()" class="tabpanel">
          @switch (tab()) {
            @case ('telling') {
              <label for="telling-aantal">Geteld aantal ({{ item().unit }})</label>
              <input id="telling-aantal" inputmode="decimal" autocomplete="off" [attr.aria-invalid]="field() === 'telling' ? 'true' : null" [value]="countQty()" (input)="countQty.set($any($event.target).value)" />
              <label for="telling-datum">Geteld op</label>
              <input id="telling-datum" type="date" [max]="today" [value]="countDate()" (input)="countDate.set($any($event.target).value)" (change)="countDate.set($any($event.target).value)" />
              <button type="button" class="primary" (click)="saveCount()">Telling opslaan</button>
            }
            @case ('correctie') {
              <label for="corr-aantal">Aantal erbij (+) of eraf (−) ({{ item().unit }})</label>
              <input id="corr-aantal" inputmode="decimal" autocomplete="off" [attr.aria-invalid]="field() === 'delta' ? 'true' : null" [value]="deltaQty()" (input)="deltaQty.set($any($event.target).value)" />
              <label for="corr-reden">Reden</label>
              <input id="corr-reden" autocomplete="off" maxlength="200" [attr.aria-invalid]="field() === 'reason' ? 'true' : null" [value]="reason()" (input)="reason.set($any($event.target).value)" />
              <button type="button" class="primary" (click)="saveAdjust()">Correctie opslaan</button>
            }
            @case ('verbruik') {
              @if (product(); as p) {
                <p>{{ p.usageOverridePerDay ? 'Handmatig: ' + weekly(p.usageOverridePerDay) + ' per week' : 'Automatisch' }}</p>
                <label for="verbruik-week">Verbruik per week ({{ item().unit }})</label>
                <input id="verbruik-week" inputmode="decimal" autocomplete="off" [attr.aria-invalid]="field() === 'usage' ? 'true' : null" [value]="usageText()" (input)="usageText.set($any($event.target).value)" />
                <div class="dialog-actions">
                  <button type="button" class="primary" (click)="saveUsage()">Verbruik opslaan</button>
                  <button type="button" (click)="clearUsage()">Wissen</button>
                </div>
              } @else if (!error()) {
                <p>Laden…</p>
              }
            }
            @case ('instellingen') {
              <p><a [routerLink]="['/producten', item().productId]">Levertijd, marge, eenheid en categorie…</a></p>
            }
          }
        </div>
        @if (error()) { <p role="alert" class="error">{{ error() }}</p> }
      </div>
    </div>
  `,
})
export class AdjustPanel implements AfterViewInit {
  private readonly http = inject(HttpClient);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  readonly item = input.required<DashItem>();
  readonly closed = output<void>();
  readonly saved = output<string>();

  readonly tabs = TABS;
  readonly today = todayIso();
  readonly tab = signal<Tab>('telling');
  readonly error = signal('');
  readonly field = signal<'' | 'telling' | 'delta' | 'reason' | 'usage'>('');
  readonly countQty = signal('');
  readonly countDate = signal(todayIso());
  readonly deltaQty = signal('');
  readonly reason = signal('');
  readonly product = signal<ProductView | null>(null);
  readonly usageText = signal('');
  private busy = false;

  expected(): string { return formatDecimalNl(this.item().expectedQty); }
  weekly(daily: string): string { return weeklyUsage(daily); }

  ngAfterViewInit(): void {
    this.host.nativeElement.querySelector<HTMLElement>('#telling-aantal')?.focus();
  }

  select(t: Tab): void {
    this.tab.set(t);
    this.error.set('');
    this.field.set('');
    if (t === 'verbruik') void this.loadProduct();
  }

  /** Tab houdt de focus binnen het paneel (WCAG 2.4.3); Esc sluit. */
  onKey(e: KeyboardEvent): void {
    if (e.key === 'Escape') { e.stopPropagation(); this.closed.emit(); return; }
    if (e.key !== 'Tab') return;
    const nodes = [...(this.host.nativeElement.querySelector('[role=dialog]')?.querySelectorAll<HTMLElement>(FOCUSABLE) ?? [])];
    if (nodes.length === 0) return;
    const first = nodes[0]!;
    const last = nodes[nodes.length - 1]!;
    const active = document.activeElement;
    if (e.shiftKey && (active === first || !nodes.includes(active as HTMLElement))) { e.preventDefault(); last.focus(); }
    else if (!e.shiftKey && (active === last || !nodes.includes(active as HTMLElement))) { e.preventDefault(); first.focus(); }
  }

  private fail(message: string, field: '' | 'telling' | 'delta' | 'reason' | 'usage' = ''): void {
    this.error.set(message);
    this.field.set(field);
  }

  private async run<T>(call: () => Promise<T>, reset = true): Promise<T | undefined> {
    if (this.busy) return undefined;
    this.busy = true;
    if (reset) { this.error.set(''); this.field.set(''); }
    try { return await call(); }
    catch (e) { this.fail(e instanceof HttpErrorResponse ? errorMessage(e) : 'Er ging iets mis. Probeer het opnieuw.'); return undefined; }
    finally { this.busy = false; }
  }

  async saveCount(): Promise<void> {
    const q = parseCount(this.countQty());
    if (!q.ok) return this.fail(q.error, 'telling');
    const line: { productId: string; countedQty: string; countedOn?: string } = { productId: this.item().productId, countedQty: q.value };
    if (this.countDate() !== '' && this.countDate() !== this.today) line.countedOn = this.countDate();
    const res = await this.run(() => firstValueFrom(this.http.post<CountResult[]>('/api/stock-counts', [line])));
    if (!res) return;
    const after = res[0]?.expectedAfter ?? q.value;
    this.saved.emit(`Telling opgeslagen: verwacht ${this.expected()} → ${formatDecimalNl(after)} ${this.item().unit}`);
  }

  async saveAdjust(): Promise<void> {
    const d = parseDelta(this.deltaQty());
    if (!d.ok) return this.fail(d.error, 'delta');
    const reason = this.reason().trim();
    if (reason.length < 3 || reason.length > 200) return this.fail('Geef een reden op (3 tot 200 tekens)', 'reason');
    const res = await this.run(() => firstValueFrom(this.http.post<AdjustResult>('/api/stock-adjustments', { productId: this.item().productId, qtyDelta: d.value, reason })));
    if (!res) return;
    this.saved.emit(`Correctie opgeslagen: verwacht ${this.expected()} → ${formatDecimalNl(res.expectedQty)} ${this.item().unit}`);
  }

  private async loadProduct(clearError = true): Promise<void> {
    const p = await this.run(() => firstValueFrom(this.http.get<ProductView>(`/api/products/${this.item().productId}`)), clearError);
    if (!p) return;
    this.product.set(p);
    this.usageText.set(p.usageOverridePerDay ? weeklyUsage(p.usageOverridePerDay) : '');
  }

  async saveUsage(): Promise<void> {
    const u = parseWeeklyUsage(this.usageText());
    if (!u.ok) return this.fail(u.error, 'usage');
    await this.patch(u.value, (p) => `Verbruik opgeslagen: ${weeklyUsage(p.usageOverridePerDay)} per week`);
  }

  async clearUsage(): Promise<void> {
    await this.patch(null, () => 'Verbruik wordt weer automatisch berekend');
  }

  private async patch(value: string | null, message: (p: ProductView) => string): Promise<void> {
    const current = this.product();
    if (!current) return;
    const res = await this.run(() => firstValueFrom(this.http.patch<ProductView>(`/api/products/${current.id}`, { version: current.version, usageOverridePerDay: value })));
    if (res) { this.saved.emit(message(res)); return; }
    // verouderde versie of andere fout: melding blijft staan, product opnieuw ophalen
    await this.loadProduct(false);
  }
}
