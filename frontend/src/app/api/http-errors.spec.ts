// implements: [errors.status_map, T20] — één foutformaat van de backend -> Nederlandse melding in de UI
import { HttpErrorResponse, HttpHeaders } from '@angular/common/http';
import { errorMessage } from './http-errors';

const err = (status: number, error: unknown, headers?: Record<string, string>) =>
  new HttpErrorResponse({ status, error, headers: headers ? new HttpHeaders(headers) : undefined });

describe('errorMessage', () => {
  it('neemt de Nederlandse melding van de backend over', () => {
    expect(errorMessage(err(422, { status: 422, code: 'bedrijfsregel', message: 'Vul aantal per verpakking in' }))).toBe('Vul aantal per verpakking in');
  });

  it('geen verbinding (status 0)', () => {
    expect(errorMessage(err(0, new ProgressEvent('error')))).toBe('Geen verbinding met de server. Controleer je internet en probeer opnieuw.');
  });

  it('5xx zonder foutformaat -> algemene melding met correlatie-id als die er is', () => {
    expect(errorMessage(err(502, '<html>bad gateway</html>'))).toBe('Er ging iets mis aan onze kant. Probeer het later opnieuw.');
    expect(errorMessage(err(500, { status: 500, code: 'intern', message: 'Er ging iets mis', correlationId: 'abc123' }))).toBe('Er ging iets mis (code abc123)');
  });

  it('429 noemt de wachttijd uit Retry-After', () => {
    expect(errorMessage(err(429, { status: 429, code: 'te_veel', message: 'Te veel pogingen' }, { 'Retry-After': '120' }))).toBe('Te veel pogingen. Probeer het over 2 minuten opnieuw.');
    expect(errorMessage(err(429, { status: 429, code: 'te_veel', message: 'Te veel pogingen' }, { 'Retry-After': '30' }))).toBe('Te veel pogingen. Probeer het over 30 seconden opnieuw.');
  });

  it('toont nooit ruwe HTML of stacktraces', () => {
    expect(errorMessage(err(400, '<script>alert(1)</script>'))).toBe('Het verzoek klopt niet. Controleer de invoer.');
  });
});
