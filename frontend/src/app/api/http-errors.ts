// implements: [errors.status_map, T20] — HttpErrorResponse -> Nederlandse melding (nooit ruwe HTML of stacktrace)
import { HttpErrorResponse } from '@angular/common/http';

export interface ApiError { status: number; code: string; message: string; field?: string | null; correlationId?: string | null; ref?: string }

export function isApiError(body: unknown): body is ApiError {
  return typeof body === 'object' && body !== null && typeof (body as ApiError).message === 'string' && typeof (body as ApiError).code === 'string';
}

function wait(seconds: number): string {
  if (seconds >= 60) {
    const m = Math.ceil(seconds / 60);
    return `${m} ${m === 1 ? 'minuut' : 'minuten'}`;
  }
  return `${seconds} ${seconds === 1 ? 'seconde' : 'seconden'}`;
}

export function errorMessage(e: HttpErrorResponse): string {
  if (e.status === 0) return 'Geen verbinding met de server. Controleer je internet en probeer opnieuw.';
  const body = e.error;
  if (isApiError(body)) {
    if (e.status === 429) {
      const retry = Number(e.headers?.get('Retry-After'));
      return Number.isFinite(retry) && retry > 0 ? `${body.message.replace(/\.$/, '')}. Probeer het over ${wait(retry)} opnieuw.` : body.message;
    }
    if (e.status >= 500 && body.correlationId) return `${body.message} (code ${body.correlationId})`;
    return body.message;
  }
  if (e.status >= 500) return 'Er ging iets mis aan onze kant. Probeer het later opnieuw.';
  if (e.status === 401) return 'Je bent niet (meer) ingelogd.';
  if (e.status === 403) return 'Je hebt geen toegang tot deze actie.';
  if (e.status === 404) return 'Niet gevonden.';
  return 'Het verzoek klopt niet. Controleer de invoer.';
}
