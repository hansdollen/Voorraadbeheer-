// implements: [A1, A2, AC23, AC24, AC25, T21] — facturen-API vanuit de frontend
import { TestBed } from '@angular/core/testing';
import { provideHttpClient } from '@angular/common/http';
import { HttpEventType } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { InvoiceService, UploadState } from './invoice.service';

describe('InvoiceService', () => {
  let svc: InvoiceService;
  let http: HttpTestingController;
  beforeEach(() => {
    TestBed.configureTestingModule({ providers: [provideHttpClient(), provideHttpClientTesting()] });
    svc = TestBed.inject(InvoiceService);
    http = TestBed.inject(HttpTestingController);
  });
  afterEach(() => http.verify());

  it('lijst: page en status als query; zonder status geen status-param', async () => {
    const p = svc.list({ page: 2, status: 'needs_review' });
    const r = http.expectOne((q) => q.url === '/api/invoices');
    expect(r.request.params.get('page')).toBe('2');
    expect(r.request.params.get('status')).toBe('needs_review');
    r.flush({ items: [], page: 2, size: 25, total: 0 });
    await p;
    const p2 = svc.list({ page: 0 });
    const r2 = http.expectOne((q) => q.url === '/api/invoices');
    expect(r2.request.params.has('status')).toBe(false);
    r2.flush({ items: [], page: 0, size: 25, total: 0 });
    await p2;
  });

  it('teller te controleren = total van status=needs_review; zet signal', async () => {
    const p = svc.refreshReviewCount();
    const r = http.expectOne((q) => q.url === '/api/invoices' && q.params.get('status') === 'needs_review');
    r.flush({ items: [], page: 0, size: 25, total: 3 });
    await p;
    expect(svc.reviewCount()).toBe(3);
  });

  it('upload: multipart veld "file", voortgang en resultaat', () => {
    const states: UploadState[] = [];
    const f = new File(['%PDF-1.7'], 'a.pdf', { type: 'application/pdf' });
    svc.upload(f).subscribe((s) => states.push(s));
    const r = http.expectOne({ method: 'POST', url: '/api/invoices' });
    expect((r.request.body as FormData).get('file')).toBeInstanceOf(File);
    expect(r.request.reportProgress).toBe(true);
    r.event({ type: HttpEventType.UploadProgress, loaded: 50, total: 100 });
    r.flush({ id: 'i1', status: 'uploaded' }, { status: 202, statusText: 'Accepted' });
    expect(states).toEqual([
      { kind: 'bezig', percent: 50 },
      { kind: 'klaar', id: 'i1' },
    ]);
  });

  it('upload 409 duplicaat -> melding + link naar eerdere factuur', () => {
    const states: UploadState[] = [];
    svc.upload(new File(['x'], 'a.pdf')).subscribe((s) => states.push(s));
    http.expectOne('/api/invoices').flush(
      { status: 409, code: 'conflict', message: 'Deze factuur is al geüpload op 3-11-2026', ref: '/api/invoices/abc' },
      { status: 409, statusText: 'Conflict' },
    );
    expect(states.at(-1)).toEqual({ kind: 'fout', message: 'Deze factuur is al geüpload op 3-11-2026', link: '/facturen/abc' });
  });

  it('upload 429 -> melding met wachttijd; 415 -> reden van de backend', () => {
    const states: UploadState[] = [];
    svc.upload(new File(['x'], 'a.pdf')).subscribe((s) => states.push(s));
    http.expectOne('/api/invoices').flush({ status: 429, code: 'te_veel', message: 'Te veel uploads' }, { status: 429, statusText: 'x', headers: { 'Retry-After': '600' } });
    expect(states.at(-1)).toEqual({ kind: 'fout', message: 'Te veel uploads. Probeer het over 10 minuten opnieuw.' });
    svc.upload(new File(['x'], 'b.pdf')).subscribe((s) => states.push(s));
    http.expectOne('/api/invoices').flush({ status: 415, code: 'bestandstype', message: 'PDF heeft meer dan 10 pagina\'s' }, { status: 415, statusText: 'x' });
    expect(states.at(-1)).toEqual({ kind: 'fout', message: "PDF heeft meer dan 10 pagina's" });
  });
});
