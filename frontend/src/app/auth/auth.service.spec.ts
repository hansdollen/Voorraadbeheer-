// implements: [A22, AC14, TH12, T20] — sessie, CSRF-token verversen na login/logout (stack trap frontend-kant)
import { TestBed } from '@angular/core/testing';
import { provideHttpClient, withXsrfConfiguration, HttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { AuthService } from './auth.service';
import { XSRF } from '../app.config';

describe('AuthService', () => {
  let auth: AuthService;
  let http: HttpTestingController;

  beforeEach(() => {
    TestBed.configureTestingModule({
      providers: [provideHttpClient(withXsrfConfiguration(XSRF)), provideHttpClientTesting()],
    });
    auth = TestBed.inject(AuthService);
    http = TestBed.inject(HttpTestingController);
  });

  afterEach(() => http.verify());

  const session = { userId: 'u1', practiceId: 'p1', role: 'R2', mfaPending: false };

  it('load(): 200 -> sessie bekend; 401 -> anoniem (null), geen fout', async () => {
    const first = auth.load();
    http.expectOne('/api/auth/session').flush(session);
    await first;
    expect(auth.session()).toEqual(session);

    const second = auth.load();
    http.expectOne('/api/auth/session').flush({ status: 401, code: 'niet_ingelogd', message: 'Niet ingelogd' }, { status: 401, statusText: 'x' });
    await second;
    expect(auth.session()).toBeNull();
  });

  it('login zonder MFA: haalt eerst CSRF-cookie, post, ververst CSRF (nieuwe sessie) en sessie -> stap "klaar"', async () => {
    const p = auth.login('a@b.nl', 'geheim-wachtwoord');
    http.expectOne({ method: 'GET', url: '/api/auth/csrf' }).flush({ headerName: 'X-XSRF-TOKEN' });
    await Promise.resolve();
    const req = http.expectOne({ method: 'POST', url: '/api/auth/login' });
    expect(req.request.body).toEqual({ email: 'a@b.nl', password: 'geheim-wachtwoord' });
    req.flush({ mfaRequired: false, mfaSetupRequired: false });
    await Promise.resolve();
    http.expectOne({ method: 'GET', url: '/api/auth/csrf' }).flush({ headerName: 'X-XSRF-TOKEN' });
    await Promise.resolve();
    http.expectOne('/api/auth/session').flush(session);
    expect(await p).toBe('klaar');
    expect(auth.session()?.userId).toBe('u1');
  });

  it('login met MFA-instellen vereist -> stap "mfa-instellen"; met MFA -> "mfa"', async () => {
    for (const [resp, step] of [[{ mfaRequired: true, mfaSetupRequired: true }, 'mfa-instellen'], [{ mfaRequired: true, mfaSetupRequired: false }, 'mfa']] as const) {
      const p = auth.login('a@b.nl', 'x');
      http.expectOne('/api/auth/csrf').flush({});
      await Promise.resolve();
      http.expectOne('/api/auth/login').flush(resp);
      await Promise.resolve();
      http.expectOne('/api/auth/csrf').flush({});
      await Promise.resolve();
      http.expectOne('/api/auth/session').flush({ ...session, mfaPending: true });
      expect(await p).toBe(step);
    }
  });

  it('logout: post, sessie leeg, CSRF opnieuw opgehaald', async () => {
    auth.session.set(session);
    const p = auth.logout();
    http.expectOne({ method: 'POST', url: '/api/auth/logout' }).flush(null, { status: 204, statusText: 'No Content' });
    await Promise.resolve();
    http.expectOne('/api/auth/csrf').flush({});
    await p;
    expect(auth.session()).toBeNull();
  });

  it('CSRF: muterende request krijgt header X-XSRF-TOKEN uit cookie XSRF-TOKEN; GET niet', () => {
    document.cookie = 'XSRF-TOKEN=tok123; path=/';
    const client = TestBed.inject(HttpClient);
    client.post('/api/auth/logout', {}).subscribe();
    expect(http.expectOne('/api/auth/logout').request.headers.get('X-XSRF-TOKEN')).toBe('tok123');
    client.get('/api/auth/session').subscribe();
    expect(http.expectOne('/api/auth/session').request.headers.has('X-XSRF-TOKEN')).toBe(false);
    document.cookie = 'XSRF-TOKEN=; expires=Thu, 01 Jan 1970 00:00:00 GMT; path=/';
  });

  it('wachtwoord-reset aanvragen: altijd dezelfde melding (geen account-enumeratie)', async () => {
    const p = auth.requestReset('onbekend@b.nl');
    http.expectOne('/api/auth/csrf').flush({});
    await Promise.resolve();
    http.expectOne({ method: 'POST', url: '/api/auth/reset-request' }).flush({ message: 'Als dit adres bij ons bekend is, ontvang je een mail' }, { status: 202, statusText: 'Accepted' });
    expect(await p).toBe('Als dit adres bij ons bekend is, ontvang je een mail');
  });
});
