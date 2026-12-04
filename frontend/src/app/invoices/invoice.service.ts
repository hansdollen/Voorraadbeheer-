// implements: [A1, A2, AC23, AC24, T21] — facturen-API: lijst, teller te controleren, upload met voortgang
import { HttpClient, HttpErrorResponse, HttpEventType, HttpParams } from '@angular/common/http';
import { Injectable, inject, signal } from '@angular/core';
import { Observable, catchError, filter, firstValueFrom, map, of } from 'rxjs';
import type { components } from '../api/schema';
import { errorMessage, isApiError } from '../api/http-errors';

export type InvoicePage = components['schemas']['InvoicePage'];
export type InvoiceSummary = components['schemas']['InvoiceSummary'];
export type UploadResult = components['schemas']['UploadResult'];
export type UploadState = { kind: 'bezig'; percent: number } | { kind: 'klaar'; id: string } | { kind: 'fout'; message: string; link?: string };

@Injectable({ providedIn: 'root' })
export class InvoiceService {
  private readonly http = inject(HttpClient);
  readonly reviewCount = signal(0);

  list(q: { page: number; status?: string }): Promise<InvoicePage> {
    let params = new HttpParams().set('page', q.page);
    if (q.status) params = params.set('status', q.status);
    return firstValueFrom(this.http.get<InvoicePage>('/api/invoices', { params }));
  }

  async refreshReviewCount(): Promise<void> {
    const p = await this.list({ page: 0, status: 'needs_review' });
    this.reviewCount.set(p.total);
  }

  upload(file: File): Observable<UploadState> {
    const body = new FormData();
    body.append('file', file, file.name);
    return this.http.post<UploadResult>('/api/invoices', body, { reportProgress: true, observe: 'events' }).pipe(
      filter((e) => e.type === HttpEventType.UploadProgress || e.type === HttpEventType.Response),
      map((e): UploadState =>
        e.type === HttpEventType.UploadProgress
          ? { kind: 'bezig', percent: e.total ? Math.round((100 * e.loaded) / e.total) : 0 }
          : { kind: 'klaar', id: (e as { body: UploadResult }).body.id },
      ),
      catchError((e: HttpErrorResponse) => {
        const ref = isApiError(e.error) ? e.error.ref : undefined;
        const id = ref?.match(/^\/api\/invoices\/([0-9a-zA-Z-]+)$/)?.[1];
        return of<UploadState>(id ? { kind: 'fout', message: errorMessage(e), link: `/facturen/${id}` } : { kind: 'fout', message: errorMessage(e) });
      }),
    );
  }
}
