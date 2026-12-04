// implements: [S9, A23, A16, ux.a11y, ux.error_ux, AC124, AC125, T35] — bestellijst per leverancier, lokaal aanpasbaar; print, CSV, markeer als besteld
import { DOCUMENT } from '@angular/common';
import { Component, OnInit, computed, inject, signal } from '@angular/core';
import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { firstValueFrom } from 'rxjs';
import { errorMessage } from '../api/http-errors';
import { formatCents, formatDecimalNl } from '../shared/money';
import { statusInfo } from './stock-model';
import { CsvLine, OrderLine, OrderList, lineTotalCents, orderCsv, parseOrderQty, qtyText, toLine, totals, unitsFor } from './order-model';

const msg = (e: unknown) => (e instanceof HttpErrorResponse ? errorMessage(e) : 'Er ging iets mis. Probeer het opnieuw.');

interface RowView { line: OrderLine; text: string; error: string; units: string | null; total: number | null; qty: number | null }
interface GroupView { key: string; supplierName: string | null; rows: RowView[]; subtotal: number | null }

@Component({
  selector: 'app-order-list',
  template: `
    <main class="order">
      <div class="page-head">
        <h1>Bestellijst</h1>
        @if (groups().length > 0) {
          <div class="order-actions">
            <button type="button" (click)="print()">Print</button>
            <button type="button" (click)="csv()">CSV</button>
          </div>
        }
      </div>
      @if (notice()) { <p role="status" class="toast">{{ notice() }}</p> }
      @if (error()) { <p role="alert" class="error">{{ error() }}</p> }
      @if (loadError()) {
        <div class="error-box">
          <p role="alert" class="error">{{ loadError() }}</p>
          <button type="button" (click)="load()">Opnieuw proberen</button>
        </div>
      } @else if (list()) {
        @if (groups().length === 0) {
          <p class="empty">Niets te bestellen</p>
        }
        @for (g of groups(); track g.key) {
          <section class="supplier" [attr.aria-labelledby]="'lev-' + g.key">
            <div class="page-head">
              <h2 [id]="'lev-' + g.key">{{ g.supplierName ?? 'Onbekende leverancier' }}</h2>
              <button type="button" class="no-print" (click)="markOrdered(g)">Markeer als besteld</button>
            </div>
            <div class="table-wrap">
              <table>
                <caption class="visually-hidden">Bestelregels van {{ g.supplierName ?? 'onbekende leverancier' }}</caption>
                <thead><tr><th scope="col">Product</th><th scope="col">SKU</th><th scope="col" class="num">Verwacht</th><th scope="col">Aantal</th><th scope="col" class="num">Laatste prijs</th><th scope="col" class="num">Regeltotaal</th></tr></thead>
                <tbody>
                  @for (r of g.rows; track r.line.productId) {
                    <tr>
                      <td>{{ r.line.name }} <span class="chip" [attr.data-tone]="info(r.line.status).tone">{{ info(r.line.status).icon }} {{ info(r.line.status).text }}</span></td>
                      <td>{{ r.line.sku ?? '—' }}</td>
                      <td class="num">{{ dec(r.line.expectedQty) }} {{ r.line.unit }}</td>
                      <td>
                        <label class="visually-hidden" [for]="'qty-' + r.line.productId">Aantal {{ r.line.orderUnit ? 'verpakkingen' : r.line.unit }} van {{ r.line.name }}</label>
                        <input class="qty-input" [id]="'qty-' + r.line.productId" inputmode="numeric" autocomplete="off" [value]="r.text" (input)="set(r.line.productId, $any($event.target).value)"
                               [attr.aria-invalid]="r.error ? 'true' : null" [attr.aria-describedby]="r.error ? 'qty-' + r.line.productId + '-fout' : null" />
                        @if (r.error) { <span class="field-error" [id]="'qty-' + r.line.productId + '-fout'">{{ r.error }}</span> }
                        @else if (r.line.orderUnit && r.qty !== null) { <span class="hint">{{ r.qty }} {{ r.line.orderUnit }} à {{ dec(r.line.unitsPerPack ?? '') }} {{ r.line.unit }}</span> }
                      </td>
                      <td class="num">{{ money(r.line.priceCents) }}</td>
                      <td class="num">{{ money(r.total) }}</td>
                    </tr>
                  }
                </tbody>
                <tfoot><tr><th scope="row" colspan="5">Subtotaal</th><td class="num">{{ money(g.subtotal) }}</td></tr></tfoot>
              </table>
            </div>
          </section>
        }
        @if (groups().length > 0) { <p class="order-total"><strong>Totaal: {{ money(total()) }}</strong></p> }
      } @else {
        <p>Laden…</p>
      }
    </main>
  `,
})
export class OrderListPage implements OnInit {
  private readonly http = inject(HttpClient);
  private readonly doc = inject(DOCUMENT);
  readonly list = signal<OrderList | null>(null);
  readonly loadError = signal('');
  readonly error = signal('');
  readonly notice = signal('');
  /** Alleen lokaal: aanpassingen worden niet opgeslagen en gaan niet naar de server. */
  readonly edits = signal<Record<string, string>>({});

  readonly groups = computed<GroupView[]>(() => (this.list()?.groups ?? []).map((g, gi) => {
    const rows: RowView[] = g.items.map((item) => {
      const line = toLine(item);
      const text = this.edits()[line.productId] ?? qtyText(line);
      const p = parseOrderQty(text);
      if (!p.ok) return { line, text, error: p.error, units: null, total: null, qty: null };
      const units = unitsFor(line, p.value);
      return { line, text, error: '', units, total: lineTotalCents(units, line.priceCents), qty: p.value };
    });
    return { key: g.supplierId ?? `onbekend-${gi}`, supplierName: g.supplierName ?? null, rows, subtotal: totals(rows.map((r) => r.total)).subtotal };
  }));
  readonly total = computed(() => this.groups().reduce((s, g) => s + (g.subtotal ?? 0), 0));

  info = statusInfo;
  dec = (s: string) => formatDecimalNl(s);
  money = (c: number | null) => formatCents(c);

  ngOnInit(): void { void this.load(); }

  async load(): Promise<void> {
    this.loadError.set('');
    try { this.list.set(await firstValueFrom(this.http.get<OrderList>('/api/order-list'))); }
    catch (e) { this.loadError.set(msg(e)); }
  }

  set(id: string, value: string): void { this.edits.update((m) => ({ ...m, [id]: value })); }

  print(): void { this.doc.defaultView?.print(); }

  csv(): void {
    this.error.set('');
    const groups = this.groups();
    if (groups.some((g) => g.rows.some((r) => r.error))) { this.error.set('Controleer de gemarkeerde aantallen'); return; }
    const text = orderCsv(groups.map((g) => ({
      supplierName: g.supplierName,
      lines: g.rows.map<CsvLine>((r) => ({
        name: r.line.name, sku: r.line.sku, expectedQty: r.line.expectedQty, unit: r.line.unit, units: r.units ?? '', orderUnit: r.line.orderUnit,
        packs: r.line.orderUnit ? r.qty : null, priceCents: r.line.priceCents, totalCents: r.total,
      })),
    })));
    const url = URL.createObjectURL(new Blob([text], { type: 'text/csv;charset=utf-8' }));
    const a = this.doc.createElement('a');
    a.href = url;
    a.download = `bestellijst-${this.list()?.generatedOn ?? 'vandaag'}.csv`;
    a.click();
    URL.revokeObjectURL(url);
  }

  /** A16: alleen open meldingen van deze leverancier; een al bevestigde melding (422) is geen fout. */
  async markOrdered(g: GroupView): Promise<void> {
    this.error.set('');
    this.notice.set('');
    const ids = g.rows.filter((r) => r.line.alertStatus === 'open' && r.line.alertId).map((r) => r.line.alertId!);
    const results = await Promise.allSettled(ids.map((id) => firstValueFrom(this.http.post(`/api/alerts/${id}/ack`, null))));
    const ok = results.filter((r) => r.status === 'fulfilled').length;
    const failed = results.filter((r) => r.status === 'rejected' && !(r.reason instanceof HttpErrorResponse && r.reason.status === 422)).length;
    this.notice.set(`${ok} ${ok === 1 ? 'melding' : 'meldingen'} bevestigd`);
    if (failed > 0) this.error.set(`${failed} ${failed === 1 ? 'melding kon' : 'meldingen konden'} niet bevestigd worden`);
    await this.load();
  }
}
