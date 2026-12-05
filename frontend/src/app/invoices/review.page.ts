// implements: [S3, A3, A4, A5, A6, A7, AC40, AC42, DR4, DR6, DR8, ux.error_ux, ux.a11y, T22, PA6, AC153, T44] — factuur controleren
import { Component, ElementRef, computed, effect, inject, input, signal, viewChild } from '@angular/core';
import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { RouterLink } from '@angular/router';
import { firstValueFrom } from 'rxjs';
import type { components } from '../api/schema';
import { AuthService } from '../auth/auth.service';
import { errorMessage } from '../api/http-errors';
import { formatCents, formatDecimalNl, formatIsoDate } from '../shared/money';
import { formatDecimal, parseDecimal } from '../shared/decimal-input';
import { centsToEuroInput, eurosToCents } from '../shared/decimal-math';
import { InvoiceService } from './invoice.service';
import { statusInfo } from './invoice-status';
import { ProductPicker, PickerValue } from './product-picker';
import { clearDraft, loadDraft, saveDraft } from './draft-store';
import {
  Draft, DraftEdit, DraftLine, InvoiceDetail, applyEdits, badge, blockers, conversionText, draftEdits, fromDetail, sumState, toUpdate,
} from './review-model';

type Category = components['schemas']['CategoryView'];
type DialogKind = 'mismatch' | 'reject' | 'reverse' | null;
const LINE_TYPES: [string, string][] = [['product', 'Product'], ['shipping', 'Verzendkosten'], ['discount', 'Korting'], ['deposit', 'Statiegeld'], ['other', 'Overig']];
const MAX_REASON = 500;

/** Alleen https (of lokaal http bij ontwikkelen): de URL komt van onze eigen API (signed URL, AC26). */
export function safeFileUrl(url: string): string | null {
  return /^https:\/\/[^\s"'<>]+$/.test(url) || /^http:\/\/(localhost|127\.0\.0\.1)(:\d+)?\/[^\s"'<>]*$/.test(url) ? url : null;
}

@Component({
  selector: 'app-review',
  imports: [RouterLink, ProductPicker],
  template: `
    <main class="review">
      <p><a routerLink="/facturen">← Facturen</a></p>
      @if (message()) { <p role="status" class="notice">{{ message() }}</p> }
      @if (error()) {
        <div class="error-box">
          <p role="alert" class="error">{{ error() }}</p>
          @if (stale()) { <button type="button" (click)="reload()">Herladen</button> }
        </div>
      }
      @if (detail(); as d) {
        <header class="review-head">
          <h1>Factuur {{ d.invoiceNumber ?? 'zonder nummer' }}</h1>
          <span class="chip" [attr.data-tone]="info(d.status).tone"><span aria-hidden="true">{{ info(d.status).icon }}</span> {{ info(d.status).label }}</span>
        </header>
        @if (restored()) { <p class="notice">Niet-opgeslagen wijzigingen hersteld.</p> }
        @if (d.duplicateHints.length) {
          <section class="duplicate" aria-label="Mogelijk dubbel">
            <p><span aria-hidden="true">⚠</span> Mogelijk dubbel: dezelfde leverancier en hetzelfde nummer bestaan al.</p>
            <ul>@for (h of d.duplicateHints; track h.id) {
              <li><a [routerLink]="['/facturen', h.id]">Factuur {{ h.invoiceNumber ?? '' }} van {{ date(h.invoiceDate) }}</a> ({{ info(h.status).label }})</li>
            }</ul>
          </section>
        }
        <div class="review-grid">
          <section class="viewer" aria-label="Factuurbestand" [attr.data-zoom]="zoom()">
            @if (isPdf()) {
              <iframe #pdf title="Factuur (PDF)" referrerpolicy="no-referrer"></iframe>
            } @else if (isXml()) {
              <h2 class="einvoice-title">E-factuur (XML)</h2>
              <p class="hint">Gelezen uit de e-factuur van de leverancier; er is geen pdf of foto.</p>
              <dl class="einvoice-head">
                <dt>Leverancier</dt><dd>{{ d.supplierName ?? '—' }}</dd>
                <dt>Factuurnummer</dt><dd>{{ d.invoiceNumber ?? '—' }}</dd>
                <dt>Datum</dt><dd>{{ dmy(d.invoiceDate) }}</dd>
                <dt>Totaal excl. btw</dt><dd>{{ money(d.totalExclCents) }}</dd>
                <dt>Btw</dt><dd>{{ money(d.vatCents) }}</dd>
                <dt>Totaal incl. btw</dt><dd>{{ money(d.totalInclCents) }}</dd>
              </dl>
              <table class="einvoice-lines">
                <caption>Regels uit de e-factuur</caption>
                <thead><tr><th scope="col">#</th><th scope="col">Omschrijving</th><th scope="col">Artikelnr.</th><th scope="col">Aantal</th><th scope="col">Eenheid</th><th scope="col">Stukprijs</th><th scope="col">Regeltotaal</th></tr></thead>
                <tbody>
                  @for (l of d.lines; track l.id) {
                    <tr><td>{{ l.lineNo }}</td><td>{{ l.rawDescription }}</td><td>{{ l.supplierSku ?? '—' }}</td><td>{{ decimal(l.quantity) }}</td><td>{{ l.unitRaw ?? '—' }}</td><td>{{ money(l.unitPriceCents) }}</td><td>{{ money(l.lineTotalCents) }}</td></tr>
                  }
                </tbody>
              </table>
            } @else if (fileUrl()) {
              <div class="zoom-buttons">
                <button type="button" (click)="setZoom(zoom() + 0.25)" [disabled]="zoom() >= 3">Inzoomen</button>
                <button type="button" (click)="setZoom(zoom() - 0.25)" [disabled]="zoom() <= 0.5">Uitzoomen</button>
              </div>
              <div class="img-wrap"><img [src]="fileUrl()" [style.width.%]="zoom() * 100" alt="Factuur (foto)" referrerpolicy="no-referrer" /></div>
            }
          </section>

          <section class="lines-pane" aria-label="Gegevens en regels">
            <dl class="head-data">
              <dt>Leverancier</dt><dd>{{ d.supplierName ?? '—' }}</dd>
              <dt>Datum</dt><dd>{{ date(d.invoiceDate) }}</dd>
              <dt>Totaal excl. btw</dt><dd>{{ money(d.totalExclCents) }}</dd>
              <dt>Btw</dt><dd>{{ money(d.vatCents) }}</dd>
              <dt>Totaal incl. btw</dt><dd>{{ money(d.totalInclCents) }}</dd>
            </dl>
            @if (d.status === 'extraction_failed') {
              <p class="error"><strong>Uitlezen mislukt:</strong> {{ d.extractionError ?? 'onbekende reden' }}</p>
            }
            @if (d.statusReason) { <p>Reden: {{ d.statusReason }}</p> }

            @if (draft(); as dr) {
              @if (dr.lines.length) {
                <div class="sumbar" [attr.data-state]="sum().state">
                  @switch (sum().state) {
                    @case ('ok') { <span aria-hidden="true">✓</span> Totaal klopt met de regels }
                    @case ('mismatch') { <span aria-hidden="true">⚠</span> Totaal wijkt {{ money(sum().diffCents) }} af van de regels }
                    @default { <span aria-hidden="true">?</span> Somcontrole onbekend (totaal of regeltotaal ontbreekt) }
                  }
                </div>
                <div class="table-scroll">
                <table class="lines">
                  <caption class="visually-hidden">Factuurregels</caption>
                  <thead><tr>
                    <th scope="col">#</th><th scope="col">Omschrijving</th><th scope="col">Aantal</th><th scope="col" class="num">Stukprijs</th>
                    <th scope="col" class="num">Regeltotaal</th><th scope="col">Type</th><th scope="col">Product</th>
                  </tr></thead>
                  <tbody>
                    @for (l of dr.lines; track l.lineNo) {
                      <tr [class.ignored]="l.ignored">
                        <td>{{ l.lineNo }}</td>
                        <td>{{ l.description }} @if (l.sku) { <small class="muted">({{ l.sku }})</small> }</td>
                        @if (editable()) {
                          <td>
                            <label class="visually-hidden" [for]="'qty-' + l.lineNo">Aantal regel {{ l.lineNo }}</label>
                            <input class="small" [id]="'qty-' + l.lineNo" inputmode="decimal" [value]="shown(l.quantity)"
                                   [attr.aria-invalid]="!!fieldError('qty-' + l.lineNo)" [attr.aria-describedby]="'qty-' + l.lineNo + '-fout'"
                                   (change)="setQty(l, $event)" /> {{ l.unitRaw ?? '' }}
                            <span class="field-error" [id]="'qty-' + l.lineNo + '-fout'">{{ fieldError('qty-' + l.lineNo) }}</span>
                          </td>
                          <td class="num">
                            <label class="visually-hidden" [for]="'price-' + l.lineNo">Stukprijs regel {{ l.lineNo }} in euro</label>
                            <input class="small" [id]="'price-' + l.lineNo" inputmode="decimal" [value]="euro(l.unitPriceCents)"
                                   [attr.aria-invalid]="!!fieldError('price-' + l.lineNo)" [attr.aria-describedby]="'price-' + l.lineNo + '-fout'" (change)="setCents(l, 'unitPriceCents', $event)" />
                            <span class="field-error" [id]="'price-' + l.lineNo + '-fout'">{{ fieldError('price-' + l.lineNo) }}</span>
                          </td>
                          <td class="num">
                            <label class="visually-hidden" [for]="'total-' + l.lineNo">Regeltotaal regel {{ l.lineNo }} in euro</label>
                            <input class="small" [id]="'total-' + l.lineNo" inputmode="decimal" [value]="euro(l.lineTotalCents)"
                                   [attr.aria-invalid]="!!fieldError('total-' + l.lineNo)" [attr.aria-describedby]="'total-' + l.lineNo + '-fout'" (change)="setCents(l, 'lineTotalCents', $event)" />
                            <span class="field-error" [id]="'total-' + l.lineNo + '-fout'">{{ fieldError('total-' + l.lineNo) }}</span>
                          </td>
                          <td>
                            <label class="visually-hidden" [for]="'type-' + l.lineNo">Type regel {{ l.lineNo }}</label>
                            <select [id]="'type-' + l.lineNo" (change)="setType(l, $event)">
                              @for (t of lineTypes; track t[0]) { <option [value]="t[0]" [selected]="t[0] === l.lineType">{{ t[1] }}</option> }
                            </select>
                          </td>
                          <td class="product-cell">
                            @if (l.lineType === 'product') {
                              <label class="ignore-label"><input type="checkbox" class="ignore" [checked]="l.ignored" (change)="setIgnored(l, $event)" /> Negeren</label>
                              @if (!l.ignored) {
                                <app-product-picker [inputId]="'prod-' + l.lineNo" [label]="'Product regel ' + l.lineNo" [suggestion]="l.description"
                                                    [current]="l.product ? { id: l.product.id, name: l.product.name } : null" (picked)="pick(l, $event)" />
                                @if (badge(l); as b) { <span class="badge-match">{{ b }}</span> }
                                @if (l.newProduct; as np) {
                                  <div class="new-product">
                                    <label [for]="'np-name-' + l.lineNo">Naam nieuw product</label>
                                    <input [id]="'np-name-' + l.lineNo" [value]="np.name" (change)="setNew(l, 'name', $event)" />
                                    <label [for]="'np-cat-' + l.lineNo">Categorie</label>
                                    <select [id]="'np-cat-' + l.lineNo" (change)="setNew(l, 'categoryId', $event)">
                                      <option value="" [selected]="!np.categoryId">Kies…</option>
                                      @for (c of categories(); track c.id) { <option [value]="c.id" [selected]="c.id === np.categoryId">{{ c.name }}</option> }
                                    </select>
                                    <label [for]="'np-unit-' + l.lineNo">Voorraadeenheid</label>
                                    <input [id]="'np-unit-' + l.lineNo" [value]="np.stockUnit" (change)="setNew(l, 'stockUnit', $event)" />
                                  </div>
                                }
                                <div class="upp">
                                  <label [for]="'upp-' + l.lineNo">Per verpakking = x {{ unitOf(l) || 'voorraadeenheid' }}</label>
                                  <input class="small" [id]="'upp-' + l.lineNo" inputmode="decimal" [value]="shown(l.unitsPerPack)"
                                         [attr.aria-invalid]="!!fieldError('upp-' + l.lineNo)" [attr.aria-describedby]="'upp-' + l.lineNo + '-fout upp-' + l.lineNo + '-om'" (change)="setUpp(l, $event)" />
                                  <span class="field-error" [id]="'upp-' + l.lineNo + '-fout'">{{ fieldError('upp-' + l.lineNo) }}</span>
                                  <span class="conversion" [id]="'upp-' + l.lineNo + '-om'" aria-live="polite">{{ conversion(l) ?? '' }}</span>
                                </div>
                              }
                            } @else { <span class="muted">—</span> }
                          </td>
                        } @else {
                          <td>{{ shown(l.quantity) }} {{ l.unitRaw ?? '' }}</td>
                          <td class="num">{{ money(l.unitPriceCents) }}</td>
                          <td class="num">{{ money(l.lineTotalCents) }}</td>
                          <td>{{ typeLabel(l.lineType) }}</td>
                          <td>{{ l.ignored ? 'genegeerd' : (l.product?.name ?? '—') }} @if (conversion(l); as c) { <small class="muted">({{ c }})</small> }</td>
                        }
                      </tr>
                    }
                  </tbody>
                </table>
                </div>
              }

              <div class="review-actions">
                @if (editable()) {
                  @if (problems().length) {
                    <ul class="blockers" aria-label="Nog te doen voor boeken">@for (p of problems(); track p) { <li>{{ p }}</li> }</ul>
                  }
                  <button type="button" [disabled]="!canBook()" (click)="book()">Boeken</button>
                }
                @if (d.status === 'needs_review' || d.status === 'extraction_failed') {
                  <button type="button" class="secondary" [disabled]="busy()" (click)="openDialog('reject')">Afwijzen</button>
                }
                @if (d.status === 'booked' && isOwner()) {
                  <button type="button" class="danger" [disabled]="busy()" (click)="openDialog('reverse')">Terugdraaien</button>
                }
              </div>
            }
          </section>
        </div>

        @if (dialog(); as kind) {
          <div class="backdrop">
            <div class="dialog" role="dialog" aria-modal="true" aria-labelledby="dlg-title" (keydown.escape)="closeDialog()">
              @switch (kind) {
                @case ('mismatch') {
                  <h2 id="dlg-title">Totaal klopt niet</h2>
                  <p>Totaal wijkt {{ money(sum().diffCents) }} af van de som van de regels. Controleer de regels of boek toch.</p>
                  <div class="dialog-actions">
                    <button type="button" #first (click)="confirmMismatch()">Toch boeken</button>
                    <button type="button" class="secondary" (click)="closeDialog()">Annuleren</button>
                  </div>
                }
                @case ('reject') {
                  <h2 id="dlg-title">Factuur afwijzen</h2>
                  <p>De factuur wordt niet geboekt en verdwijnt uit 'te controleren'.</p>
                  <label for="reden">Reden</label>
                  <textarea id="reden" #first maxlength="500" rows="3" [value]="reason()" (input)="reason.set(val($event))" aria-describedby="dlg-fout"></textarea>
                  <div id="dlg-fout">@if (dialogError()) { <p role="alert" class="error">{{ dialogError() }}</p> }</div>
                  <div class="dialog-actions">
                    <button type="button" (click)="reject()" [disabled]="busy()">Afwijzen</button>
                    <button type="button" class="secondary" (click)="closeDialog()">Annuleren</button>
                  </div>
                }
                @case ('reverse') {
                  <h2 id="dlg-title">Factuur terugdraaien</h2>
                  <p>Alle voorraadbewegingen van deze factuur worden tegengeboekt. De factuur krijgt de status 'teruggedraaid' en kan daarna opnieuw geüpload worden.</p>
                  <label for="reden">Reden</label>
                  <textarea id="reden" #first maxlength="500" rows="3" [value]="reason()" (input)="reason.set(val($event))" aria-describedby="dlg-fout"></textarea>
                  <div id="dlg-fout">@if (dialogError()) { <p role="alert" class="error">{{ dialogError() }}</p> }</div>
                  <div class="dialog-actions">
                    <button type="button" class="danger" (click)="reverse()" [disabled]="busy()">Terugdraaien</button>
                    <button type="button" class="secondary" (click)="closeDialog()">Annuleren</button>
                  </div>
                }
              }
            </div>
          </div>
        }
      } @else if (!error()) {
        <p aria-live="polite">Factuur laden…</p>
      }
    </main>
  `,
})
export class ReviewPage {
  private readonly http = inject(HttpClient);
  private readonly auth = inject(AuthService);
  private readonly invoices = inject(InvoiceService);
  readonly id = input.required<string>();

  readonly detail = signal<InvoiceDetail | null>(null);
  readonly draft = signal<Draft | null>(null);
  readonly errors = signal<Record<string, string>>({});
  readonly error = signal<string | null>(null);
  readonly stale = signal(false);
  readonly message = signal<string | null>(null);
  readonly restored = signal(false);
  readonly busy = signal(false);
  readonly dialog = signal<DialogKind>(null);
  readonly dialogError = signal<string | null>(null);
  readonly reason = signal('');
  readonly zoom = signal(1);
  readonly categories = signal<Category[]>([]);
  private categoriesLoaded = false;

  readonly lineTypes = LINE_TYPES;
  readonly info = statusInfo;
  readonly money = formatCents;
  readonly decimal = formatDecimalNl;
  readonly date = formatIsoDate;
  readonly euro = centsToEuroInput;
  readonly badge = badge;
  readonly conversion = conversionText;

  readonly pdf = viewChild<ElementRef<HTMLIFrameElement>>('pdf');
  readonly first = viewChild<ElementRef<HTMLElement>>('first');

  readonly editable = computed(() => this.detail()?.status === 'needs_review');
  readonly isOwner = computed(() => this.auth.session()?.role === 'R1');
  readonly fileUrl = computed(() => { const d = this.detail(); return d ? safeFileUrl(d.file.url) : null; });
  readonly isPdf = computed(() => this.detail()?.file.mime === 'application/pdf');
  /** PA6: los e-factuur-XML heeft geen beeld; de viewer toont kop en regels als tabel (AC153). */
  readonly isXml = computed(() => this.detail()?.file.mime === 'application/xml');
  readonly dmy = (iso: string | null | undefined) => { const m = iso?.match(/^(\d{4})-(\d{2})-(\d{2})/); return m ? `${m[3]}-${m[2]}-${m[1]}` : '—'; };
  readonly sum = computed(() => { const d = this.draft(); return d ? sumState(d) : { state: 'unknown' as const, diffCents: 0 }; });
  readonly problems = computed(() => { const d = this.draft(); return d ? blockers(d) : []; });
  readonly canBook = computed(() => this.editable() && !this.busy() && this.problems().length === 0 && Object.keys(this.errors()).length === 0);

  constructor() {
    effect(() => void this.load(this.id()));
    // iframe-src niet via een binding (dat vraagt bypassSecurityTrust, TH11); wel na controle op https (safeFileUrl)
    effect(() => {
      const frame = this.pdf()?.nativeElement;
      const url = this.fileUrl();
      if (frame && url && frame.getAttribute('src') !== url) frame.setAttribute('src', url);
    });
    effect(() => {
      if (this.dialog()) queueMicrotask(() => this.first()?.nativeElement.focus());
    });
  }

  shown(v: string | null): string {
    return v === null ? '' : formatDecimal(v.includes('.') ? v.replace(/0+$/, '').replace(/\.$/, '') : v);
  }
  typeLabel(t: string): string {
    return LINE_TYPES.find((x) => x[0] === t)?.[1] ?? t;
  }
  unitOf(l: DraftLine): string {
    return l.product?.stockUnit || l.newProduct?.stockUnit || '';
  }
  fieldError(k: string): string | null {
    return this.errors()[k] ?? null;
  }
  val(e: Event): string {
    return (e.target as HTMLInputElement | HTMLTextAreaElement | HTMLSelectElement).value;
  }
  setZoom(z: number): void {
    this.zoom.set(Math.min(3, Math.max(0.5, Math.round(z * 100) / 100)));
  }

  async load(id: string): Promise<void> {
    try {
      const d = await firstValueFrom(this.http.get<InvoiceDetail>(`/api/invoices/${id}`));
      this.show(d, true);
      this.error.set(null);
      this.stale.set(false);
    } catch (e) {
      this.error.set(e instanceof HttpErrorResponse ? errorMessage(e) : 'Factuur laden mislukt');
    }
  }

  reload(): void {
    clearDraft(this.id());
    void this.load(this.id());
  }

  private show(d: InvoiceDetail, restore: boolean): void {
    this.detail.set(d);
    const dr = fromDetail(d);
    this.restored.set(false);
    if (restore && d.status === 'needs_review') {
      const edits = loadDraft(d.id, d.version) as DraftEdit[] | null;
      if (edits?.length) {
        applyEdits(dr, edits);
        this.restored.set(true);
      }
    }
    this.errors.set({});
    this.draft.set(dr);
  }

  /** Wijzig een regel en bewaar het concept lokaal (sessie kan verlopen tijdens controleren). */
  private change(l: DraftLine, fn: (x: DraftLine) => void): void {
    const d = this.draft();
    const det = this.detail();
    if (!d || !det) return;
    const next: Draft = { ...d, lines: d.lines.map((x) => (x.lineNo === l.lineNo && x.added === l.added ? structuredClone(x) : x)) };
    const target = next.lines.find((x) => x.lineNo === l.lineNo && x.added === l.added);
    if (!target) return;
    fn(target);
    this.draft.set(next);
    saveDraft(det.id, det.version, draftEdits(next, det));
    this.message.set(null);
  }

  private setError(k: string, msg: string | null): void {
    const e = { ...this.errors() };
    if (msg) e[k] = msg;
    else delete e[k];
    this.errors.set(e);
  }

  setQty(l: DraftLine, e: Event): void {
    const r = parseDecimal(this.val(e), { allowNegative: this.detail()?.isCreditNote ?? false });
    this.setError(`qty-${l.lineNo}`, r.ok ? null : r.error);
    if (r.ok) this.change(l, (x) => (x.quantity = r.value ?? '0'));
  }

  setUpp(l: DraftLine, e: Event): void {
    const r = parseDecimal(this.val(e));
    this.setError(`upp-${l.lineNo}`, r.ok ? null : r.error);
    if (r.ok) this.change(l, (x) => (x.unitsPerPack = r.value));
  }

  setCents(l: DraftLine, field: 'unitPriceCents' | 'lineTotalCents', e: Event): void {
    const key = `${field === 'unitPriceCents' ? 'price' : 'total'}-${l.lineNo}`;
    const r = eurosToCents(this.val(e), { allowNegative: true });
    this.setError(key, r.ok ? null : r.error);
    if (r.ok) this.change(l, (x) => (x[field] = r.value));
  }

  setType(l: DraftLine, e: Event): void {
    const t = this.val(e);
    this.change(l, (x) => (x.lineType = t));
  }

  setIgnored(l: DraftLine, e: Event): void {
    const on = (e.target as HTMLInputElement).checked;
    this.change(l, (x) => (x.ignored = on));
  }

  pick(l: DraftLine, v: PickerValue): void {
    if (v.kind === 'product') {
      this.change(l, (x) => { x.product = v.product; x.newProduct = null; x.matchStatus = 'confirmed'; });
    } else {
      this.change(l, (x) => { x.newProduct = { name: v.name, categoryId: null, stockUnit: 'stuk' }; x.product = null; });
      void this.loadCategories();
    }
  }

  setNew(l: DraftLine, field: 'name' | 'categoryId' | 'stockUnit', e: Event): void {
    const v = this.val(e).trim();
    this.change(l, (x) => {
      if (x.newProduct) x.newProduct = { ...x.newProduct, [field]: field === 'categoryId' ? v || null : v };
    });
  }

  private async loadCategories(): Promise<void> {
    if (this.categoriesLoaded) return;
    this.categoriesLoaded = true;
    try {
      this.categories.set(await firstValueFrom(this.http.get<Category[]>('/api/categories')));
    } catch {
      this.categoriesLoaded = false;
    }
  }

  book(): void {
    if (!this.canBook()) return;
    if (this.sum().state === 'mismatch') this.openDialog('mismatch');
    else void this.doBook(false);
  }

  confirmMismatch(): void {
    this.closeDialog();
    void this.doBook(true);
  }

  /** Eerst wijzigingen opslaan (A4, met versie), dan boeken (A5). */
  private async doBook(confirmMismatch: boolean): Promise<void> {
    const d = this.draft();
    let det = this.detail();
    if (!d || !det) return;
    this.busy.set(true);
    this.error.set(null);
    this.stale.set(false);
    try {
      const update = toUpdate(d, det);
      if (update.lines.length) {
        det = await firstValueFrom(this.http.put<InvoiceDetail>(`/api/invoices/${det.id}/lines`, update));
        this.show(det, false);
        clearDraft(det.id);
      }
      const booked = await firstValueFrom(this.http.post<InvoiceDetail>(`/api/invoices/${det.id}/book`, { confirmMismatch }));
      clearDraft(det.id);
      this.show(booked, false);
      this.message.set('Geboekt. De voorraad is bijgewerkt.');
      void this.invoices.refreshReviewCount().catch(() => undefined);
    } catch (e) {
      this.fail(e);
    } finally {
      this.busy.set(false);
    }
  }

  private fail(e: unknown): void {
    if (e instanceof HttpErrorResponse) {
      this.error.set(errorMessage(e));
      this.stale.set(e.status === 409);
    } else {
      this.error.set('Er ging iets mis. Probeer het opnieuw.');
    }
  }

  openDialog(kind: DialogKind): void {
    this.reason.set('');
    this.dialogError.set(null);
    this.dialog.set(kind);
  }

  closeDialog(): void {
    this.dialog.set(null);
  }

  private validReason(): string | null {
    const r = this.reason().trim();
    if (!r) { this.dialogError.set('Vul een reden in'); return null; }
    if (r.length > MAX_REASON) { this.dialogError.set(`Maximaal ${MAX_REASON} tekens`); return null; }
    return r;
  }

  async reject(): Promise<void> { await this.statusAction('reject', 'Afgewezen.'); }
  async reverse(): Promise<void> { await this.statusAction('reverse', 'Teruggedraaid. De voorraadbewegingen zijn tegengeboekt.'); }

  private async statusAction(action: 'reject' | 'reverse', done: string): Promise<void> {
    const reason = this.validReason();
    const det = this.detail();
    if (!reason || !det) return;
    this.busy.set(true);
    try {
      const d = await firstValueFrom(this.http.post<InvoiceDetail>(`/api/invoices/${det.id}/${action}`, { reason }));
      clearDraft(det.id);
      this.closeDialog();
      this.show(d, false);
      this.message.set(done);
      void this.invoices.refreshReviewCount().catch(() => undefined);
    } catch (e) {
      this.dialogError.set(e instanceof HttpErrorResponse ? errorMessage(e) : 'Er ging iets mis. Probeer het opnieuw.');
    } finally {
      this.busy.set(false);
    }
  }
}
