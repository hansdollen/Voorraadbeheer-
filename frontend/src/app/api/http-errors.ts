// implements: [errors.status_map, T20] — HttpErrorResponse -> Nederlandse melding
import { HttpErrorResponse } from '@angular/common/http';

export interface ApiError { status: number; code: string; message: string; field?: string | null; correlationId?: string | null; ref?: string }

export function errorMessage(_e: HttpErrorResponse): string {
  return 'TODO';
}
