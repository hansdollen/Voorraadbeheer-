import { Injectable, signal } from '@angular/core';
import { Observable, EMPTY } from 'rxjs';
export type UploadState = { kind: 'bezig'; percent: number } | { kind: 'klaar'; id: string } | { kind: 'fout'; message: string; link?: string };
@Injectable({ providedIn: 'root' })
export class InvoiceService {
  readonly reviewCount = signal(0);
  async list(_q: { page: number; status?: string }): Promise<unknown> { return null; }
  async refreshReviewCount(): Promise<void> {}
  upload(_f: File): Observable<UploadState> { return EMPTY; }
}
