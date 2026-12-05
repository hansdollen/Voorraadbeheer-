// implements: [S2, A1, A2, AC25, ux.a11y, DV18, T21] — facturen: slepen/kiezen/foto maken, resultaat per bestand, lijst met statuschips, verversen tijdens lezen
import { Component, InjectionToken, OnDestroy, OnInit, inject, signal } from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { RouterLink } from '@angular/router';
import { firstValueFrom, last } from 'rxjs';
import { InvoiceService, InvoiceSummary } from './invoice.service';
import { READING, STATUS, statusInfo } from './invoice-status';
import { Converter, canvasHeicToJpeg, prepareFile } from '../shared/upload-prep';
import { formatCents, formatIsoDate } from '../shared/money';
import { errorMessage } from '../api/http-errors';

export type Scheduler = (ms: number, fn: () => void) => () => void;
export const REFRESH_SCHEDULER = new InjectionToken<Scheduler>('refresh-scheduler', {
  providedIn: 'root',
  factory: () => (ms, fn) => { const t = setTimeout(fn, ms); return () => clearTimeout(t); },
});
export const HEIC_CONVERTER = new InjectionToken<Converter>('heic-converter', { providedIn: 'root', factory: () => canvasHeicToJpeg });
export const REFRESH_MS = 5000;

interface UploadRow { name: string; state: 'bezig' | 'klaar' | 'fout'; percent: number; message: string; link?: string }

@Component({
  selector: 'app-invoices',
  imports: [RouterLink],
  template: `
    <main>
      <h1>Facturen</h1>
      <section class="dropzone" [class.over]="over()" aria-labelledby="upload-title"
               (dragover)="$event.preventDefault(); over.set(true)" (dragleave)="over.set(false)" (drop)="onDrop($event)">
        <h2 id="upload-title">Factuur toevoegen</h2>
        <p>Sleep PDF's of foto's hierheen (max. 20 MB per bestand), of:</p>
        <div class="actions">
          <label for="bestand" class="button">Bestand kiezen</label>
          <input id="bestand" class="visually-hidden" type="file" multiple accept="application/pdf,image/jpeg,image/png,image/heic,image/heif,.heic,.heif,.xml,application/xml,text/xml" (change)="onPick($event)" />
          <label for="camera" class="button secondary">📷 Foto maken</label>
          <input id="camera" class="visually-hidden" type="file" accept="image/*" capture="environment" (change)="onPick($event)" />
        </div>
      </section>

      <div class="uploads" aria-live="polite">
        @for (u of uploads(); track $index) {
          <p class="upload" [class.error]="u.state === 'fout'" [class.notice]="u.state === 'klaar'">
            <strong>{{ u.name }}</strong>:
            @switch (u.state) {
              @case ('bezig') { <progress max="100" [value]="u.percent" [attr.aria-label]="'Uploaden ' + u.name"></progress> }
              @case ('klaar') { Geüpload, wordt gelezen }
              @case ('fout') { {{ u.message }} @if (u.link) { <a [routerLink]="u.link">Bekijk eerdere factuur</a> } }
            }
          </p>
        }
      </div>

      <div class="filters" role="group" aria-label="Filter op status">
        <button type="button" [attr.aria-pressed]="!status()" (click)="setStatus(undefined)">Alle</button>
        @for (s of filters; track s.status) {
          <button type="button" [attr.aria-pressed]="status() === s.filter" (click)="setStatus(s.filter)"><span aria-hidden="true">{{ s.icon }}</span> {{ s.label }}</button>
        }
      </div>

      @if (error()) { <p role="alert" class="error">{{ error() }}</p> }

      @if (items().length === 0 && loaded()) {
        <p>Nog geen facturen{{ status() ? ' met deze status' : '' }}. Sleep een factuur hierboven om te beginnen.</p>
      } @else {
        <table>
          <caption class="visually-hidden">Facturen, nieuwste factuurdatum eerst</caption>
          <thead><tr><th scope="col">Datum</th><th scope="col">Leverancier</th><th scope="col">Nummer</th><th scope="col" class="num">Totaal</th><th scope="col">Status</th></tr></thead>
          <tbody>
            @for (i of items(); track i.id) {
              <tr>
                <td>{{ date(i.invoiceDate) }}</td>
                <td>{{ i.supplierName ?? '—' }}</td>
                <td><a [routerLink]="['/facturen', i.id]">{{ i.invoiceNumber ?? 'Zonder nummer' }}</a>@if (i.isCreditNote) { <span class="tag">Creditnota</span> }</td>
                <td class="num">{{ money(i.totalInclCents) }}</td>
                <td><span class="chip" [attr.data-tone]="info(i.status).tone"><span aria-hidden="true">{{ info(i.status).icon }}</span> {{ info(i.status).label }}</span></td>
              </tr>
            }
          </tbody>
        </table>
        <nav class="pager" aria-label="Paginering">
          <button type="button" [disabled]="page() === 0" (click)="goto(page() - 1)">Vorige</button>
          <span>Pagina {{ page() + 1 }} van {{ pages() }}</span>
          <button type="button" [disabled]="page() + 1 >= pages()" (click)="goto(page() + 1)">Volgende</button>
        </nav>
      }
    </main>
  `,
})
export class InvoicesPage implements OnInit, OnDestroy {
  private readonly api = inject(InvoiceService);
  private readonly schedule = inject(REFRESH_SCHEDULER);
  private readonly convert = inject(HEIC_CONVERTER);
  readonly filters = STATUS.filter((s) => s.filter);
  readonly items = signal<InvoiceSummary[]>([]);
  readonly loaded = signal(false);
  readonly page = signal(0);
  readonly pages = signal(1);
  readonly status = signal<string | undefined>(undefined);
  readonly uploads = signal<UploadRow[]>([]);
  readonly over = signal(false);
  readonly error = signal<string | null>(null);
  private cancel: (() => void) | null = null;
  private destroyed = false;

  readonly info = statusInfo;
  readonly money = formatCents;
  readonly date = formatIsoDate;

  ngOnInit(): void {
    void this.load();
  }

  ngOnDestroy(): void {
    this.destroyed = true;
    this.cancel?.();
    this.cancel = null;
  }

  setStatus(s: string | undefined): void {
    this.status.set(s);
    this.page.set(0);
    void this.load();
  }

  goto(p: number): void {
    this.page.set(p);
    void this.load();
  }

  async load(): Promise<void> {
    try {
      const r = await this.api.list({ page: this.page(), status: this.status() });
      this.items.set(r.items);
      this.pages.set(Math.max(1, Math.ceil(r.total / r.size)));
      this.error.set(null);
    } catch (e) {
      this.error.set(e instanceof HttpErrorResponse ? errorMessage(e) : 'Facturen laden mislukt');
    }
    this.loaded.set(true);
    this.planRefresh();
  }

  /** Zolang een factuur gelezen wordt elke 5 s verversen; daarna stoppen. */
  private planRefresh(): void {
    this.cancel?.();
    this.cancel = null;
    if (this.destroyed || !this.items().some((i) => READING.has(i.status))) return;
    this.cancel = this.schedule(REFRESH_MS, () => {
      this.cancel = null;
      void this.load().then(() => this.api.refreshReviewCount().catch(() => undefined));
    });
  }

  onDrop(e: Event): void {
    e.preventDefault();
    this.over.set(false);
    const files = (e as DragEvent).dataTransfer?.files;
    if (files?.length) void this.uploadAll(Array.from(files));
  }

  onPick(e: Event): void {
    const input = e.target as HTMLInputElement;
    const files = input.files ? Array.from(input.files) : [];
    if (files.length) void this.uploadAll(files);
    try { input.value = ''; } catch { /* sommige browsers/jsdom */ }
  }

  private update(idx: number, patch: Partial<UploadRow>): void {
    this.uploads.update((list) => list.map((u, i) => (i === idx ? { ...u, ...patch } : u)));
  }

  /** Na elkaar, zodat de limiet per uur en de duplicaatcontrole per bestand een duidelijk antwoord geven. */
  async uploadAll(files: File[]): Promise<void> {
    const start = this.uploads().length;
    this.uploads.update((l) => [...l, ...files.map((f) => ({ name: f.name, state: 'bezig' as const, percent: 0, message: '' }))]);
    let any = false;
    for (const [n, f] of files.entries()) {
      const idx = start + n;
      const prep = await prepareFile(f, this.convert);
      if (!prep.ok) {
        this.update(idx, { state: 'fout', message: prep.error });
        continue;
      }
      this.update(idx, { name: prep.file.name });
      const end = await firstValueFrom(this.api.upload(prep.file).pipe(last()));
      if (end.kind === 'klaar') {
        any = true;
        this.update(idx, { state: 'klaar', percent: 100 });
      } else if (end.kind === 'fout') {
        this.update(idx, { state: 'fout', message: end.message, link: end.link });
      }
    }
    if (any) await Promise.all([this.api.refreshReviewCount().catch(() => undefined), this.load()]);
  }
}
