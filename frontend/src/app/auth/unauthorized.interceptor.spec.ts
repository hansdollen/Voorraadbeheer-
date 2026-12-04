// implements: [ux.error_ux.anon, T22] — 401 tijdens werken -> sessie leeg en naar inloggen met terug-url
import { TestBed } from '@angular/core/testing';
import { HttpClient, provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { provideRouter, Router } from '@angular/router';
import { unauthorizedInterceptor } from './unauthorized.interceptor';
import { AuthService } from './auth.service';

describe('unauthorizedInterceptor', () => {
  let http: HttpTestingController;
  let client: HttpClient;
  let nav: ReturnType<typeof vi.spyOn>;
  beforeEach(() => {
    TestBed.configureTestingModule({ providers: [provideRouter([]), provideHttpClient(withInterceptors([unauthorizedInterceptor])), provideHttpClientTesting()] });
    http = TestBed.inject(HttpTestingController);
    client = TestBed.inject(HttpClient);
    const router = TestBed.inject(Router);
    vi.spyOn(router, 'url', 'get').mockReturnValue('/facturen/i1');
    nav = vi.spyOn(router, 'navigateByUrl').mockResolvedValue(true);
    TestBed.inject(AuthService).session.set({ userId: 'u', practiceId: 'p', role: 'R2', mfaPending: false });
  });

  it('401 op een API-call -> sessie null, naar /inloggen?terug=huidige url, fout gaat door naar de aanroeper', () => {
    let failed = false;
    client.put('/api/invoices/i1/lines', {}).subscribe({ error: () => (failed = true) });
    http.expectOne('/api/invoices/i1/lines').flush({ status: 401, code: 'niet_ingelogd', message: 'Niet ingelogd' }, { status: 401, statusText: 'x' });
    expect(failed).toBe(true);
    expect(TestBed.inject(AuthService).session()).toBeNull();
    expect(nav).toHaveBeenCalledWith('/inloggen?terug=%2Ffacturen%2Fi1');
  });

  it('401 op /api/auth/* (login, sessie-check, MFA) -> geen redirect', () => {
    for (const url of ['/api/auth/login', '/api/auth/session', '/api/auth/mfa/verify']) {
      client.post(url, {}).subscribe({ error: () => undefined });
      http.expectOne(url).flush({}, { status: 401, statusText: 'x' });
    }
    expect(nav).not.toHaveBeenCalled();
  });

  it('andere fouten (403, 500) -> geen redirect', () => {
    client.get('/api/x').subscribe({ error: () => undefined });
    http.expectOne('/api/x').flush({}, { status: 403, statusText: 'x' });
    expect(nav).not.toHaveBeenCalled();
  });
});
