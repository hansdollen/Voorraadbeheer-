// implements: [S1, A11, A12, A13, A9, ux.a11y, ux.error_ux, AC112, AC113, AC114, AC115, AC116, T34] — voorraaddashboard: tegels = filter, sorteerbare tabel, bijstellen-paneel
import { Component, OnDestroy, OnInit, computed, inject, signal } from '@angular/core';
import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { RouterLink } from '@angular/router';
import { firstValueFrom } from 'rxjs';
import type { components } from '../api/schema';
import { errorMessage } from '../api/http-errors';
import { formatCents, formatDecimalNl, formatIsoDate } from '../shared/money';
import { AdjustPanel } from './adjust-panel';
import { DashItem, SortDir, SortKey, filterItems, methodLabel, sortItems, statusInfo, weeklyUsage } from './stock-model';

type StockDashboard = components['schemas']['StockDashboard'];
const TILES = [
  { status: 'out', counter: 'out' },
  { status: 'reorder_now', counter: 'reorderNow' },
  { status: 'reorder_soon', counter: 'reorderSoon' },
  { status: 'unknown', counter: 'unknown' },
] as const;
const SORTABLE: { key: SortKey; label: string }[] = [
  { key: 'name', label: 'Product' }, { key: 'category', label: 'Categorie' }, { key: 'expected', label: 'Verwacht' },
  { key: 'usage', label: 'Verbruik per week' },
];
const TOAST_MS = 8000;

@Component({
  selector: 'app-dashboard',
  imports: [RouterLink, AdjustPanel],
  template: `
    <main class="stock">
      <div class="page-head">
        <h1>Voorraad</h1>
        <a routerLink="/bestellijst" class="btn">Bestellijst</a>
      </div>
      @if (toast()) { <p role="status" class="toast">{{ toast() }}</p> }
      @if (error()) {
        <div class="error-box">
          <p role="alert" class="error">{{ error() }}</p>
          <button type="button" (click)="load()">Opnieuw proberen</button>
        </div>
      }
      @if (data(); as d) {
        <div class="tiles" role="group" aria-label="Filter op status">
          @for (t of tiles; track t.status) {
            <button type="button" class="tile" [attr.data-status]="t.status" [attr.aria-pressed]="status() === t.status" (click)="toggleStatus(t.status)">
              <span class="tile-n">{{ d.counters[t.counter] }}</span>&ngsp;<span>{{ info(t.status).icon }} {{ info(t.status).text }}</span>
            </button>
          }
        </div>
        <div class="filters">
          <label for="zoek">Zoeken</label>
          <input id="zoek" type="search" autocomplete="off" [value]="q()" (input)="q.set($any($event.target).value)" />
          <label for="categorie">Categorie</label>
          <select id="categorie" [value]="category()" (change)="category.set($any($event.target).value)">
            <option value="">Alle categorieën</option>
            @for (c of categories(); track c.id) { <option [value]="c.id" [selected]="c.id === category()">{{ c.name }}</option> }
          </select>
        </div>
        @if (rows().length === 0) {
          <p class="empty">Geen producten gevonden</p>
        } @else {
          <div class="table-wrap">
            <table>
              <caption class="visually-hidden">Voorraad per product</caption>
              <thead>
                <tr>
                  @for (c of sortable; track c.key) {
                    <th scope="col" [attr.aria-sort]="ariaSort(c.key)"><button type="button" class="sort" (click)="sortBy(c.key)">{{ c.label }}</button></th>
                  }
                  <th scope="col">Besteld elke</th>
                  <th scope="col">Methode</th>
                  <th scope="col">Bestelpunt</th>
                  <th scope="col" [attr.aria-sort]="ariaSort('stockout')"><button type="button" class="sort" (click)="sortBy('stockout')">Verwacht op</button></th>
                  <th scope="col">Laatste prijs</th>
                  <th scope="col">Status</th>
                </tr>
              </thead>
              <tbody>
                @for (i of rows(); track i.productId) {
                  <tr>
                    <td><button type="button" class="row-open link" (click)="open(i, $event)">{{ i.name }}</button></td>
                    <td>{{ i.categoryName }}</td>
                    <td class="num">{{ qty(i.expectedQty, i) }} @if (!i.counted) { <span class="badge-match">ongeteld</span> }</td>
                    <td class="num">{{ weekly(i.dailyUsage) }}</td>
                    <td class="num">{{ i.avgOrderIntervalDays ? dec(i.avgOrderIntervalDays) + ' dagen' : '—' }}</td>
                    <td>{{ method(i.method) }} @if (i.countInconsistent) { <span class="badge-match">tellingen wijken af</span> }</td>
                    <td class="num">{{ i.reorderPoint ? qty(i.reorderPoint, i) : '—' }}</td>
                    <td class="num">{{ date(i.predictedStockoutOn) }}</td>
                    <td class="num">{{ price(i.lastPriceCents) }}</td>
                    <td><span class="chip" [attr.data-tone]="info(i.status).tone">{{ info(i.status).icon }} {{ info(i.status).text }}</span></td>
                  </tr>
                }
              </tbody>
            </table>
          </div>
        }
      } @else if (loading() && !error()) {
        <p>Laden…</p>
      }
      @if (selected(); as s) {
        <app-adjust-panel [item]="s" (closed)="close()" (saved)="onSaved($event)" />
      }
    </main>
  `,
})
export class DashboardPage implements OnInit, OnDestroy {
  private readonly http = inject(HttpClient);
  readonly tiles = TILES;
  readonly sortable = SORTABLE;
  readonly data = signal<StockDashboard | null>(null);
  readonly loading = signal(false);
  readonly error = signal('');
  readonly toast = signal('');
  readonly status = signal('');
  readonly q = signal('');
  readonly category = signal('');
  readonly sortKey = signal<SortKey | null>(null);
  readonly sortDir = signal<SortDir>('asc');
  readonly selected = signal<DashItem | null>(null);
  private opener: HTMLElement | null = null;
  private toastTimer: ReturnType<typeof setTimeout> | undefined;

  readonly categories = computed(() => {
    const m = new Map<string, string>();
    for (const i of this.data()?.items ?? []) m.set(i.categoryId, i.categoryName);
    return [...m].map(([id, name]) => ({ id, name })).sort((a, b) => a.name.localeCompare(b.name, 'nl'));
  });
  readonly rows = computed(() => {
    const byStatus = (this.data()?.items ?? []).filter((i) => this.status() === '' || i.status === this.status());
    return sortItems(filterItems(byStatus, this.q(), this.category()), this.sortKey(), this.sortDir());
  });

  ngOnInit(): void { void this.load(); }
  ngOnDestroy(): void { clearTimeout(this.toastTimer); }

  async load(): Promise<void> {
    this.loading.set(true);
    this.error.set('');
    try { this.data.set(await firstValueFrom(this.http.get<StockDashboard>('/api/dashboard/stock'))); }
    catch (e) { this.error.set(e instanceof HttpErrorResponse ? errorMessage(e) : 'Er ging iets mis. Probeer het opnieuw.'); }
    finally { this.loading.set(false); }
  }

  info = statusInfo;
  method = methodLabel;
  dec = (s: string) => formatDecimalNl(s);
  qty = (v: string, i: DashItem) => `${formatDecimalNl(v)} ${i.unit}`;
  weekly = (d: string | null | undefined) => weeklyUsage(d);
  date = (d: string | null | undefined) => formatIsoDate(d);
  price = (c: number | null | undefined) => formatCents(c);

  toggleStatus(s: string): void { this.status.set(this.status() === s ? '' : s); }

  /** Eerste klik oplopend, tweede aflopend, derde terug naar de volgorde van de server. */
  sortBy(key: SortKey): void {
    if (this.sortKey() !== key) { this.sortKey.set(key); this.sortDir.set('asc'); }
    else if (this.sortDir() === 'asc') this.sortDir.set('desc');
    else this.sortKey.set(null);
  }
  ariaSort(key: SortKey): 'none' | 'ascending' | 'descending' {
    return this.sortKey() !== key ? 'none' : this.sortDir() === 'asc' ? 'ascending' : 'descending';
  }

  open(i: DashItem, e: Event): void {
    this.opener = e.currentTarget as HTMLElement;
    this.selected.set(i);
  }
  close(): void {
    this.selected.set(null);
    this.opener?.focus();
  }
  onSaved(message: string): void {
    this.close();
    this.toast.set(message);
    clearTimeout(this.toastTimer);
    this.toastTimer = setTimeout(() => this.toast.set(''), TOAST_MS);
    void this.load();
  }
}
