// implements: [S5, A12, A28, ux.a11y, ux.error_ux, AC122, T35, T42] — tellen: mobiel-eerst lijst per categorie, één batch-opslag
import { Component, ElementRef, OnInit, computed, inject, signal } from '@angular/core';
import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { firstValueFrom } from 'rxjs';
import type { components } from '../api/schema';
import { errorMessage } from '../api/http-errors';
import { formatDecimalNl } from '../shared/money';
import { localIsoToday } from '../alerts/alert-model';
import { buildCountLines, groupByCategory } from './count-model';
import { CountImportSection } from './count-import.section';

type StockDashboard = components['schemas']['StockDashboard'];
type CountResult = components['schemas']['CountResult'];
const msg = (e: unknown) => (e instanceof HttpErrorResponse ? errorMessage(e) : 'Er ging iets mis. Probeer het opnieuw.');

@Component({
  selector: 'app-count',
  imports: [CountImportSection],
  template: `
    <main class="count">
      <h1>Tellen</h1>
      @if (loadError()) {
        <div class="error-box">
          <p role="alert" class="error">{{ loadError() }}</p>
          <button type="button" (click)="load()">Opnieuw proberen</button>
        </div>
      }
      @if (saved()) { <p role="status" class="toast">{{ saved() }}</p> }
      @if (data()) {
        <div class="count-date">
          <label for="tel-datum">Geteld op</label>
          <input id="tel-datum" type="date" [max]="today" [value]="date()" (input)="date.set($any($event.target).value)" (change)="date.set($any($event.target).value)" />
        </div>
        @if (message()) { <p role="alert" class="error">{{ message() }}</p> }
        @for (g of groups(); track g.categoryId) {
          <section [attr.aria-labelledby]="'cat-' + g.categoryId">
            <h2 [id]="'cat-' + g.categoryId">{{ g.name }}</h2>
            @for (i of g.items; track i.productId) {
              <div class="count-row">
                <label [for]="'tel-' + i.productId">{{ i.name }} <span class="unit">({{ i.unit }})</span></label>
                <input class="count-input" [id]="'tel-' + i.productId" inputmode="decimal" autocomplete="off" [placeholder]="expected(i.expectedQty)"
                       [value]="text()[i.productId] ?? ''" (input)="set(i.productId, $any($event.target).value)"
                       [attr.aria-invalid]="errors()[i.productId] ? 'true' : null" [attr.aria-describedby]="errors()[i.productId] ? 'tel-' + i.productId + '-fout' : null" />
                @if (errors()[i.productId]) { <span class="field-error" [id]="'tel-' + i.productId + '-fout'">{{ errors()[i.productId] }}</span> }
              </div>
            }
          </section>
        }
        <div class="count-actions"><button type="button" class="primary" (click)="save()">Opslaan</button></div>
        <app-count-import (imported)="load()" />
      } @else if (!loadError()) {
        <p>Laden…</p>
      }
    </main>
  `,
})
export class CountPage implements OnInit {
  private readonly http = inject(HttpClient);
  readonly today = localIsoToday(new Date());
  readonly data = signal<StockDashboard | null>(null);
  readonly loadError = signal('');
  readonly message = signal('');
  readonly saved = signal('');
  readonly errors = signal<Record<string, string>>({});
  readonly text = signal<Record<string, string>>({});
  readonly date = signal(localIsoToday(new Date()));
  readonly groups = computed(() => groupByCategory(this.data()?.items ?? []));
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  private busy = false;

  expected = (v: string) => formatDecimalNl(v);

  ngOnInit(): void { void this.load(); }

  async load(): Promise<void> {
    this.loadError.set('');
    try { this.data.set(await firstValueFrom(this.http.get<StockDashboard>('/api/dashboard/stock'))); }
    catch (e) { this.loadError.set(msg(e)); }
  }

  set(id: string, value: string): void { this.text.update((t) => ({ ...t, [id]: value })); }

  async save(): Promise<void> {
    if (this.busy) return;
    this.saved.set('');
    const entries = this.groups().flatMap((g) => g.items).map((i) => ({ productId: i.productId, text: this.text()[i.productId] ?? '' }));
    const built = buildCountLines(entries, this.date(), this.today);
    this.errors.set(built.ok ? {} : built.errors);
    this.message.set(built.ok ? '' : built.message);
    if (!built.ok) return;
    this.busy = true;
    try {
      const res = await firstValueFrom(this.http.post<CountResult[]>('/api/stock-counts', built.lines));
      this.saved.set(`${res.length} ${res.length === 1 ? 'telling' : 'tellingen'} opgeslagen`);
      this.text.set({});
      // [value] ziet geen verschil als het veld niet is gerenderd sinds het typen; daarom het veld zelf leegmaken
      this.host.nativeElement.querySelectorAll<HTMLInputElement>('input.count-input').forEach((i) => { i.value = ''; });
      await this.load();
    } catch (e) { this.message.set(msg(e)); }
    finally { this.busy = false; }
  }
}
