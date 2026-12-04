// implements: [S4, A8, ux.a11y, T23] — productlijst: zoeken (debounce), archief tonen, naar detail
import { Component, OnDestroy, OnInit, inject, signal } from '@angular/core';
import { HttpClient, HttpErrorResponse, HttpParams } from '@angular/common/http';
import { RouterLink } from '@angular/router';
import { firstValueFrom } from 'rxjs';
import type { components } from '../api/schema';
import { errorMessage } from '../api/http-errors';
import { formatCents, formatDecimalNl } from '../shared/money';

type ProductView = components['schemas']['ProductView'];
const SIZE = 50;
const DEBOUNCE_MS = 250;

@Component({
  selector: 'app-products',
  imports: [RouterLink],
  template: `
    <main class="products">
      <h1>Producten</h1>
      <div class="filters">
        <label for="zoek">Zoeken</label>
        <input id="zoek" type="search" autocomplete="off" [value]="q()" (input)="onSearch($any($event.target).value)" />
        <label class="check"><input id="archief" type="checkbox" [checked]="archived()" (change)="toggleArchived($any($event.target).checked)" /> Gearchiveerd tonen</label>
      </div>
      @if (error()) { <p role="alert" class="error">{{ error() }}</p> }
      <p class="visually-hidden" role="status" aria-live="polite">{{ loading() ? 'Laden…' : total() + ' producten' }}</p>
      @if (!loading() && items().length === 0 && !error()) {
        <p class="empty">Geen producten gevonden</p>
      } @else {
        <table>
          <caption class="visually-hidden">Producten</caption>
          <thead><tr><th scope="col">Naam</th><th scope="col">Categorie</th><th scope="col" class="num">Voorraad</th><th scope="col" class="num">Laatste prijs</th><th scope="col">Status</th></tr></thead>
          <tbody>
            @for (p of items(); track p.id) {
              <tr>
                <td><a [routerLink]="['/producten', p.id]">{{ p.name }}</a></td>
                <td>{{ p.categoryName }}</td>
                <td class="num">{{ qty(p) }}</td>
                <td class="num">{{ price(p) }}</td>
                <td>{{ p.status === 'archived' ? 'Gearchiveerd' : '' }}</td>
              </tr>
            }
          </tbody>
        </table>
      }
      @if (pages() > 1) {
        <nav aria-label="Paginering" class="pager">
          <button type="button" (click)="goto(page() - 1)" [disabled]="page() === 0">Vorige</button>
          <span>Pagina {{ page() + 1 }} van {{ pages() }}</span>
          <button type="button" (click)="goto(page() + 1)" [disabled]="page() + 1 >= pages()">Volgende</button>
        </nav>
      }
    </main>
  `,
})
export class ProductsPage implements OnInit, OnDestroy {
  private readonly http = inject(HttpClient);
  readonly q = signal('');
  readonly archived = signal(false);
  readonly page = signal(0);
  readonly pages = signal(1);
  readonly total = signal(0);
  readonly items = signal<ProductView[]>([]);
  readonly loading = signal(true);
  readonly error = signal<string | null>(null);
  private timer: ReturnType<typeof setTimeout> | null = null;
  private seq = 0;

  ngOnInit(): void {
    void this.load();
  }

  ngOnDestroy(): void {
    if (this.timer) clearTimeout(this.timer);
  }

  qty = (p: ProductView) => `${formatDecimalNl(p.stockOnHand)} ${p.stockUnit}`;
  price = (p: ProductView) => formatCents(p.lastUnitPriceCents);

  onSearch(v: string): void {
    this.q.set(v);
    if (this.timer) clearTimeout(this.timer);
    this.timer = setTimeout(() => { this.page.set(0); void this.load(); }, DEBOUNCE_MS);
  }

  toggleArchived(on: boolean): void {
    this.archived.set(on);
    this.page.set(0);
    void this.load();
  }

  goto(p: number): void {
    this.page.set(Math.max(0, p));
    void this.load();
  }

  private async load(): Promise<void> {
    const my = ++this.seq;
    this.loading.set(true);
    let params = new HttpParams().set('status', this.archived() ? 'archived' : 'active').set('page', this.page()).set('size', SIZE);
    const q = this.q().trim();
    if (q) params = params.set('q', q);
    try {
      const r = await firstValueFrom(this.http.get<components['schemas']['ProductPage']>('/api/products', { params }));
      if (my !== this.seq) return;
      this.items.set(r.items);
      this.total.set(r.total);
      this.pages.set(Math.max(1, Math.ceil(r.total / r.size)));
      this.error.set(null);
    } catch (e) {
      if (my !== this.seq) return;
      this.error.set(e instanceof HttpErrorResponse ? errorMessage(e) : 'Er ging iets mis. Probeer het opnieuw.');
    } finally {
      if (my === this.seq) this.loading.set(false);
    }
  }
}
