// implements: [S5, A28, W11, AC147, ux.error_ux, ux.a11y, T42] — S5 Importeren uit bestand: voorbeeld per regel, foute regels rood, Importeren pas als alles goed is, voorbeeldbestand
import { Component, ElementRef, computed, inject, output, signal } from '@angular/core';
import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { firstValueFrom } from 'rxjs';
import { errorMessage } from '../api/http-errors';
import { formatDecimalNl } from '../shared/money';
import { EXAMPLE_CSV, ImportPreview, importSummary } from './import-model';

const msg = (e: unknown) => (e instanceof HttpErrorResponse ? errorMessage(e) : 'Er ging iets mis. Probeer het opnieuw.');
const dmy = (iso: string | null | undefined) => { const m = iso?.match(/^(\d{4})-(\d{2})-(\d{2})/); return m ? `${m[3]}-${m[2]}-${m[1]}` : '—'; };
const URL_IMPORT = '/api/stock-counts/import';

@Component({
  selector: 'app-count-import',
  template: `
    <section class="count-import" aria-labelledby="h-import">
      <h2 id="h-import">Importeren uit bestand</h2>
      <p class="hint">CSV met kopregel <code>product;aantal;datum</code> (product = naam of artikelnummer; datum leeg = vandaag). Maximaal 1.000 regels.</p>
      <div class="actions">
        <label for="import-file" class="button">Importeren uit bestand</label>
        <input id="import-file" type="file" accept=".csv,text/csv" class="visually-hidden" (change)="choose($event)" />
        <button type="button" class="secondary" (click)="example()">Voorbeeldbestand downloaden</button>
      </div>
      @if (done()) { <p role="status" class="toast">{{ done() }}</p> }
      @if (error()) { <p role="alert" class="error">{{ error() }}</p> }
      @if (preview(); as p) {
        <p>{{ summary() }}</p>
        <table class="import-preview">
          <caption class="visually-hidden">Voorbeeld van de import</caption>
          <thead><tr><th scope="col">Regel</th><th scope="col">Product</th><th scope="col">Aantal</th><th scope="col">Datum</th><th scope="col">Verwacht nu</th><th scope="col">Opmerking</th></tr></thead>
          <tbody>
            @for (l of p.lines; track l.line) {
              <tr [class.row-error]="!!l.error" [class.row-warning]="!l.error && !!l.warning">
                <td>{{ l.line }}</td>
                <td>{{ l.productName ?? '—' }} @if (l.foundVia) { <span class="hint">(via {{ l.foundVia }})</span> }</td>
                <td>{{ qty(l.qty) }}</td>
                <td>{{ date(l.countedOn) }}</td>
                <td>{{ qty(l.expectedNow) }}</td>
                <td>@if (l.error) { <span class="error">Fout: {{ l.error }}</span> } @else if (l.warning) { <span class="warning">Let op: {{ l.warning }}</span> } @else { OK }</td>
              </tr>
            }
          </tbody>
        </table>
        <div class="actions">
          <button type="button" class="primary" [disabled]="!p.valid || busy()" (click)="run()">Importeren</button>
          <button type="button" (click)="reset()">Annuleren</button>
        </div>
      }
    </section>
  `,
})
export class CountImportSection {
  private readonly http = inject(HttpClient);
  private readonly host = inject<ElementRef<HTMLElement>>(ElementRef);
  readonly imported = output<number>();
  readonly preview = signal<ImportPreview | null>(null);
  readonly summary = computed(() => { const p = this.preview(); return p ? importSummary(p) : ''; });
  readonly error = signal('');
  readonly done = signal('');
  readonly busy = signal(false);
  private file: File | null = null;

  readonly qty = (v: string | null | undefined) => (v == null ? '—' : formatDecimalNl(v));
  readonly date = dmy;

  example(): void {
    const href = URL.createObjectURL(new Blob([EXAMPLE_CSV], { type: 'text/csv;charset=utf-8' }));
    const a = document.createElement('a');
    a.href = href;
    a.download = 'voorbeeld-telling.csv';
    a.click();
    URL.revokeObjectURL(href);
  }

  reset(): void {
    this.preview.set(null);
    this.file = null;
    const input = this.host.nativeElement.querySelector<HTMLInputElement>('#import-file');
    // zelfde bestand opnieuw kiezen moet weer een change geven
    if (input) try { input.value = ''; } catch { /* jsdom */ }
  }

  async choose(ev: Event): Promise<void> {
    const f = (ev.target as HTMLInputElement).files?.[0];
    if (!f || this.busy()) return;
    this.error.set(''); this.done.set(''); this.preview.set(null);
    this.file = f;
    const form = new FormData();
    form.append('file', f);
    this.busy.set(true);
    try {
      this.preview.set(await firstValueFrom(this.http.post<ImportPreview>(URL_IMPORT, form, { params: { dry_run: 'true' } })));
    } catch (e) {
      this.error.set(msg(e));
      this.reset();
    } finally { this.busy.set(false); }
  }

  async run(): Promise<void> {
    const p = this.preview();
    if (!p?.valid || !p.importToken || !this.file || this.busy()) return;
    const form = new FormData();
    form.append('file', this.file);
    form.append('import_token', p.importToken);
    this.busy.set(true);
    this.error.set('');
    try {
      const r = await firstValueFrom(this.http.post<{ imported: number }>(URL_IMPORT, form));
      this.reset();
      this.done.set(`${r.imported} ${r.imported === 1 ? 'telling' : 'tellingen'} geïmporteerd`);
      this.imported.emit(r.imported);
    } catch (e) {
      this.error.set(msg(e));
      this.reset();
    } finally { this.busy.set(false); }
  }
}
