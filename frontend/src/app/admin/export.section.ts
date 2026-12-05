// implements: [S7, A29, A30, AS33, AC136, ux.error_ux, ux.a11y, T39] — blok Exporteren: 3 CSV's met periode (P1, P2), volledige ZIP alleen P1
import { Component, inject, input, signal } from '@angular/core';
import { HttpClient, HttpErrorResponse, HttpResponse } from '@angular/common/http';
import { firstValueFrom } from 'rxjs';
import { errorMessage } from '../api/http-errors';
import { CsvKind, exportUrl, fileNameFrom, validatePeriod } from './export-model';

const CSV: { kind: CsvKind; label: string; file: string }[] = [
  { kind: 'stock', label: 'Voorraad (CSV)', file: 'voorraad.csv' },
  { kind: 'movements', label: 'Bewegingen (CSV)', file: 'bewegingen' },
  { kind: 'invoice-lines', label: 'Factuurregels (CSV)', file: 'factuurregels' },
];

@Component({
  selector: 'app-export-section',
  template: `
    <section aria-labelledby="h-export">
      <h2 id="h-export">Exporteren</h2>
      <p class="muted">CSV's openen in Excel. Bewegingen en factuurregels gaan over de gekozen periode (maximaal 7 jaar). Elke export wordt vastgelegd in de activiteit.</p>
      <div class="period">
        <label for="export-from">Van</label>
        <input id="export-from" type="date" [value]="from()" (input)="from.set(val($event))" (change)="from.set(val($event))"
               [attr.aria-invalid]="!!error() && periodError()" aria-describedby="export-fout" />
        <label for="export-to">Tot en met</label>
        <input id="export-to" type="date" [value]="to()" (input)="to.set(val($event))" (change)="to.set(val($event))"
               [attr.aria-invalid]="!!error() && periodError()" aria-describedby="export-fout" />
      </div>
      <p id="export-fout" role="alert" class="error" [hidden]="!error()">{{ error() }}</p>
      <div class="actions">
        @for (c of csv; track c.kind) {
          <button type="button" class="secondary" [disabled]="busy()" (click)="downloadCsv(c.kind, c.file)">{{ c.label }}</button>
        }
      </div>
      @if (owner()) {
        <p class="muted">De volledige export bevat alle gegevens en originele facturen van de praktijk (één keer per 10 minuten).</p>
        <div class="actions"><button type="button" [disabled]="busy()" (click)="downloadZip()">Volledige export (ZIP)</button></div>
      }
    </section>
  `,
  styles: [`.period { display: flex; flex-wrap: wrap; gap: .5rem 1rem; align-items: center } .actions { display: flex; flex-wrap: wrap; gap: .5rem; margin: .5rem 0 }`],
})
export class ExportSection {
  private readonly http = inject(HttpClient);
  readonly owner = input(false);
  /** Vandaag (jjjj-mm-dd) in de tijdzone van de praktijk; standaardperiode = 1 januari t/m vandaag. */
  readonly today = input(localToday());
  readonly csv = CSV;
  readonly from = signal('');
  readonly to = signal('');
  readonly error = signal<string | null>(null);
  readonly periodError = signal(false);
  readonly busy = signal(false);

  ngOnInit(): void {
    this.from.set(`${this.today().slice(0, 4)}-01-01`);
    this.to.set(this.today());
  }

  val(e: Event): string { return (e.target as HTMLInputElement).value; }

  downloadCsv(kind: CsvKind, file: string): void {
    this.error.set(null); this.periodError.set(false);
    if (kind !== 'stock') {
      const problem = validatePeriod(this.from(), this.to());
      if (problem) { this.error.set(problem); this.periodError.set(true); return; }
    }
    const fallback = kind === 'stock' ? file : `${file}-${this.from()}-${this.to()}.csv`;
    void this.fetch(exportUrl(kind, this.from(), this.to()), fallback);
  }

  downloadZip(): void {
    this.error.set(null); this.periodError.set(false);
    void this.fetch('/api/exports/full.zip', 'voorraad-export.zip');
  }

  private async fetch(url: string, fallback: string): Promise<void> {
    if (this.busy()) return;
    this.busy.set(true);
    try {
      const res: HttpResponse<Blob> = await firstValueFrom(this.http.get(url, { responseType: 'blob', observe: 'response' }));
      const href = URL.createObjectURL(res.body!);
      const a = document.createElement('a');
      a.href = href;
      a.download = fileNameFrom(res.headers.get('Content-Disposition'), fallback);
      a.click();
      URL.revokeObjectURL(href);
    } catch (e) {
      this.error.set(await message(e));
    } finally {
      this.busy.set(false);
    }
  }
}

function localToday(): string {
  const d = new Date();
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
}

/** Foutbody komt bij responseType blob als Blob binnen: eerst als JSON lezen, dan de gewone vertaling. */
async function message(e: unknown): Promise<string> {
  if (!(e instanceof HttpErrorResponse)) return 'Er ging iets mis. Probeer het opnieuw.';
  let body: unknown = e.error;
  if (body instanceof Blob) {
    try { body = JSON.parse(await body.text()); } catch { body = null; }
  }
  return errorMessage(new HttpErrorResponse({ error: body, headers: e.headers, status: e.status, statusText: e.statusText, url: e.url ?? undefined }));
}
