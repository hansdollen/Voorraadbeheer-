// implements: [S4, A8, A9, A25, AC51, AS29, ux.error_ux.P2, ux.a11y, T23, T42] — productdetail: bewerken, eenheid vast na bewegingen, artikelen met per verpakking
import { Component, OnInit, computed, inject, input, signal } from '@angular/core';
import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { Router, RouterLink } from '@angular/router';
import { firstValueFrom } from 'rxjs';
import type { components } from '../api/schema';
import { errorMessage } from '../api/http-errors';
import { diffProduct, ProductDraft } from '../admin/admin-model';
import { parseDecimal } from '../shared/decimal-input';
import { formatDecimalNl } from '../shared/money';
import { AuthService } from '../auth/auth.service';
import { MergeSection } from './merge.section';
import { CountsSection } from './counts.section';

type S = components['schemas'];
type ProductView = S['ProductView'];
type CategoryView = S['CategoryView'];
type ArticleView = S['SupplierArticleView'];
const msg = (e: unknown) => (e instanceof HttpErrorResponse ? errorMessage(e) : 'Er ging iets mis. Probeer het opnieuw.');
const UPP_ERROR = 'Vul een getal in tussen 0 en 10.000';

@Component({
  selector: 'app-product',
  imports: [RouterLink, MergeSection, CountsSection],
  template: `
    <main class="product">
      <p><a routerLink="/producten">← Producten</a></p>
      @if (loadError()) {
        <p role="alert" class="error">{{ loadError() }}</p>
      } @else if (product(); as p) {
        <h1>{{ p.name }}</h1>
        <p>Voorraad: {{ formatDecimal(p.stockOnHand) }} {{ p.stockUnit }}</p>

        <form (submit)="save($event)" novalidate aria-labelledby="h-gegevens">
          <h2 id="h-gegevens">Gegevens</h2>
          @if (notice()) { <p role="status" class="notice">{{ notice() }}</p> }
          @if (formError()) { <p role="alert" class="error">{{ formError() }}</p> }

          <label for="naam">Naam</label>
          <input id="naam" type="text" [value]="draft().name" (input)="set('name', $any($event.target).value)" [attr.aria-invalid]="errors()['name'] ? 'true' : null" aria-describedby="naam-fout" />
          <span id="naam-fout" class="field-error">{{ errors()['name'] }}</span>

          <label for="categorie">Categorie</label>
          <select id="categorie" [value]="draft().categoryId" (change)="set('categoryId', $any($event.target).value)">
            @for (c of categories(); track c.id) { <option [value]="c.id" [selected]="c.id === draft().categoryId">{{ c.name }}</option> }
          </select>

          <label for="eenheid">Eenheid</label>
          <input id="eenheid" type="text" [value]="draft().stockUnit" [disabled]="p.hasMovements" (input)="set('stockUnit', $any($event.target).value)" [attr.aria-invalid]="errors()['stockUnit'] ? 'true' : null" aria-describedby="eenheid-uitleg eenheid-fout" />
          <span id="eenheid-uitleg" class="hint">@if (p.hasMovements) { Eenheid kan niet meer gewijzigd worden: er zijn al voorraadbewegingen } @else { Kan nog gewijzigd worden zolang er geen voorraadbewegingen zijn }</span>
          <span id="eenheid-fout" class="field-error">{{ errors()['stockUnit'] }}</span>

          <label for="levertijd">Levertijd (dagen, leeg = praktijkstandaard)</label>
          <input id="levertijd" type="text" inputmode="numeric" [value]="draft().leadTime" (input)="set('leadTime', $any($event.target).value)" [attr.aria-invalid]="errors()['leadTime'] ? 'true' : null" aria-describedby="levertijd-fout" />
          <span id="levertijd-fout" class="field-error">{{ errors()['leadTime'] }}</span>

          <label for="veiligheid">Veiligheidsmarge (dagen, leeg = praktijkstandaard)</label>
          <input id="veiligheid" type="text" inputmode="numeric" [value]="draft().safety" (input)="set('safety', $any($event.target).value)" [attr.aria-invalid]="errors()['safety'] ? 'true' : null" aria-describedby="veiligheid-fout" />
          <span id="veiligheid-fout" class="field-error">{{ errors()['safety'] }}</span>

          <label class="check"><input id="volgen" type="checkbox" [checked]="draft().tracking" (change)="set('tracking', $any($event.target).checked)" /> Voorraad bijhouden</label>
          <label class="check"><input id="gearchiveerd" type="checkbox" [checked]="draft().archived" (change)="set('archived', $any($event.target).checked)" /> Gearchiveerd</label>

          <button type="submit" [disabled]="busy()">Opslaan</button>
        </form>

        @if (p.status !== 'merged') {
          <app-counts [productId]="p.id" [name]="p.name" [unit]="p.stockUnit" [expectedQty]="p.stockOnHand" />
        }

        <section aria-labelledby="h-artikelen">
          <h2 id="h-artikelen">Artikelen per leverancier</h2>
          <p class="hint">Een gewijzigd aantal per verpakking geldt voor nieuwe ontvangsten; bestaande boekingen blijven zoals ze waren.</p>
          @if (articleError()) { <p role="alert" class="error">{{ articleError() }}</p> }
          @if (articles().length === 0) {
            <p class="empty">Nog geen artikelen. Ze ontstaan vanzelf wanneer je een factuurregel aan dit product boekt.</p>
          } @else {
            <table class="articles">
              <caption class="visually-hidden">Artikelen per leverancier</caption>
              <thead><tr><th scope="col">Leverancier</th><th scope="col">Artikelnummer</th><th scope="col">Besteleenheid</th><th scope="col">Per verpakking</th><th scope="col"><span class="visually-hidden">Actie</span></th></tr></thead>
              <tbody>
                @for (a of articles(); track a.id) {
                  <tr>
                    <td>{{ a.supplierName }}</td>
                    <td>{{ a.supplierSku }}</td>
                    <td>{{ a.orderUnit }}</td>
                    <td>
                      <label [for]="'upp-' + a.id" class="visually-hidden">Aantal per verpakking, {{ a.supplierSku }}</label>
                      <input [id]="'upp-' + a.id" type="text" inputmode="decimal" [value]="uppText(a)" (input)="setUpp(a.id, $any($event.target).value)" [attr.aria-invalid]="uppErrors()[a.id] ? 'true' : null" [attr.aria-describedby]="'upp-' + a.id + '-fout'" />
                      <span [id]="'upp-' + a.id + '-fout'" class="field-error">{{ uppErrors()[a.id] }}</span>
                    </td>
                    <td><button type="button" (click)="saveUpp(a)" [disabled]="busy()">Opslaan</button></td>
                  </tr>
                }
              </tbody>
            </table>
          }
        </section>

        @if (auth.isOwner()) {
          <app-merge [productId]="p.id" [name]="p.name" [unit]="p.stockUnit" (merged)="onMerged($event)" />
        }
      }
    </main>
  `,
})
export class ProductPage implements OnInit {
  private readonly http = inject(HttpClient);
  private readonly router = inject(Router);
  readonly auth = inject(AuthService);
  readonly id = input.required<string>();
  readonly product = signal<ProductView | null>(null);
  readonly categories = signal<CategoryView[]>([]);
  readonly articles = signal<ArticleView[]>([]);
  readonly draft = signal<ProductDraft>({ name: '', categoryId: '', stockUnit: '', leadTime: '', safety: '', tracking: true, archived: false });
  readonly errors = signal<Record<string, string>>({});
  readonly uppErrors = signal<Record<string, string>>({});
  readonly uppDraft = signal<Record<string, string>>({});
  readonly notice = signal<string | null>(null);
  readonly formError = signal<string | null>(null);
  readonly articleError = signal<string | null>(null);
  readonly loadError = signal<string | null>(null);
  readonly busy = signal(false);
  readonly formatDecimal = formatDecimalNl;
  readonly uppText = (a: ArticleView) => this.uppDraft()[a.id] ?? formatDecimalNl(a.unitsPerPack);
  private readonly hasProduct = computed(() => this.product() !== null);

  ngOnInit(): void {
    void this.load();
  }

  private async load(): Promise<void> {
    const id = this.id();
    const product = firstValueFrom(this.http.get<ProductView>(`/api/products/${id}`));
    const categories = firstValueFrom(this.http.get<CategoryView[]>('/api/categories'));
    const articles = firstValueFrom(this.http.get<ArticleView[]>('/api/supplier-articles', { params: { productId: id } }));
    for (const p of [categories, articles]) p.catch(() => undefined);
    try {
      this.applyProduct(await product);
      this.categories.set(await categories);
      this.articles.set(await articles);
    } catch (e) {
      if (!this.hasProduct()) this.loadError.set(msg(e));
      else this.articleError.set(msg(e));
    }
  }

  /** Na samenvoegen bestaat dit product niet meer als actief product: naar het doelproduct. */
  async onMerged(r: components['schemas']['MergeResult']): Promise<void> {
    await this.router.navigate(['/producten', r.productId]);
    await this.load();
    this.notice.set(`Samengevoegd: ${r.articlesMoved} ${r.articlesMoved === 1 ? 'artikel' : 'artikelen'} verhuisd, ${r.alertsResolved} ${r.alertsResolved === 1 ? 'melding' : 'meldingen'} gesloten`);
  }

  private applyProduct(p: ProductView): void {
    this.product.set(p);
    this.draft.set({
      name: p.name, categoryId: p.categoryId, stockUnit: p.stockUnit,
      leadTime: p.leadTimeDays == null ? '' : String(p.leadTimeDays),
      safety: p.safetyDays == null ? '' : String(p.safetyDays),
      tracking: p.tracking, archived: p.status === 'archived',
    });
  }

  set<K extends keyof ProductDraft>(key: K, value: ProductDraft[K]): void {
    this.draft.update((d) => ({ ...d, [key]: value }));
  }

  async save(ev: Event): Promise<void> {
    ev.preventDefault();
    const p = this.product();
    if (!p || this.busy()) return;
    this.notice.set(null);
    this.formError.set(null);
    const r = diffProduct(p, this.draft());
    if (!r.ok) { this.errors.set(r.errors); return; }
    this.errors.set({});
    if (Object.keys(r.patch).length === 0) { this.notice.set('Geen wijzigingen'); return; }
    this.busy.set(true);
    try {
      this.applyProduct(await firstValueFrom(this.http.patch<ProductView>(`/api/products/${p.id}`, r.patch)));
      this.notice.set('Opgeslagen');
    } catch (e) {
      this.formError.set(msg(e));
    } finally {
      this.busy.set(false);
    }
  }

  setUpp(id: string, v: string): void {
    this.uppDraft.update((d) => ({ ...d, [id]: v }));
  }

  async saveUpp(a: ArticleView): Promise<void> {
    if (this.busy()) return;
    this.articleError.set(null);
    const parsed = parseDecimal(this.uppText(a), { maxScale: 3 });
    const bad = !parsed.ok || parsed.value === null || Number(parsed.value) <= 0 || Number(parsed.value) > 10000;
    if (bad) { this.uppErrors.update((e) => ({ ...e, [a.id]: UPP_ERROR })); return; }
    this.uppErrors.update((e) => ({ ...e, [a.id]: '' }));
    this.busy.set(true);
    try {
      const updated = await firstValueFrom(this.http.patch<ArticleView>(`/api/supplier-articles/${a.id}`, { unitsPerPack: parsed.value }));
      this.articles.update((l) => l.map((x) => (x.id === a.id ? { ...x, ...updated, supplierName: updated.supplierName ?? x.supplierName } : x)));
      this.uppDraft.update((d) => { const { [a.id]: _, ...rest } = d; return rest; });
    } catch (e) {
      this.uppErrors.update((m) => ({ ...m, [a.id]: msg(e) }));
    } finally {
      this.busy.set(false);
    }
  }
}
