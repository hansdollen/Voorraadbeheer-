// implements: [S8, A22, TH13, T20] — schermen inloggen, MFA, uitnodiging, wachtwoord vergeten/herstellen
import { TestBed } from '@angular/core/testing';
import { provideRouter, Router, ActivatedRoute } from '@angular/router';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { BehaviorSubject } from 'rxjs';
import { LoginPage } from './login.page';
import { MfaPage } from './mfa.page';
import { InvitePage, ResetPage } from './password.page';
import { ResetRequestPage } from './reset-request.page';
import { AuthService } from '../auth.service';

const flushAll = () => new Promise((r) => setTimeout(r, 0));

function setup(fragment: string | null = null, query: Record<string, string> = {}) {
  TestBed.configureTestingModule({
    providers: [
      provideRouter([]),
      provideHttpClient(),
      provideHttpClientTesting(),
      { provide: ActivatedRoute, useValue: { fragment: new BehaviorSubject(fragment), snapshot: { fragment, queryParamMap: { get: (k: string) => query[k] ?? null } } } },
    ],
  });
  return { http: TestBed.inject(HttpTestingController), router: TestBed.inject(Router) };
}

function type(el: HTMLElement, selector: string, value: string) {
  const input = el.querySelector(selector) as HTMLInputElement;
  input.value = value;
  input.dispatchEvent(new Event('input'));
}

describe('S8 inloggen', () => {
  it('velden hebben labels en autocomplete; fout van de backend komt in een role=alert', async () => {
    const { http } = setup();
    const f = TestBed.createComponent(LoginPage);
    await f.whenStable();
    const el = f.nativeElement as HTMLElement;
    expect(el.querySelector('label[for=email]')?.textContent).toContain('E-mailadres');
    expect(el.querySelector('#email')?.getAttribute('autocomplete')).toBe('username');
    expect(el.querySelector('#password')?.getAttribute('autocomplete')).toBe('current-password');
    type(el, '#email', 'a@b.nl');
    type(el, '#password', 'fout-wachtwoord');
    (el.querySelector('form') as HTMLFormElement).dispatchEvent(new Event('submit'));
    http.expectOne('/api/auth/csrf').flush({});
    await flushAll();
    http.expectOne('/api/auth/login').flush({ status: 401, code: 'login', message: 'E-mailadres of wachtwoord onjuist' }, { status: 401, statusText: 'x' });
    await flushAll();
    await f.whenStable();
    expect(el.querySelector('[role=alert]')?.textContent).toContain('E-mailadres of wachtwoord onjuist');
  });

  it('lege velden -> melding, geen request', async () => {
    const { http } = setup();
    const f = TestBed.createComponent(LoginPage);
    await f.whenStable();
    const el = f.nativeElement as HTMLElement;
    (el.querySelector('form') as HTMLFormElement).dispatchEvent(new Event('submit'));
    await f.whenStable();
    expect(el.querySelector('[role=alert]')?.textContent).toContain('Vul je e-mailadres en wachtwoord in');
    http.expectNone('/api/auth/login');
  });

  it('na geslaagde login naar terug-url (alleen interne paden), MFA -> /mfa', async () => {
    const { router } = setup(null, { terug: '/facturen' });
    const nav = vi.spyOn(router, 'navigateByUrl').mockResolvedValue(true);
    const auth = TestBed.inject(AuthService);
    vi.spyOn(auth, 'login').mockResolvedValueOnce('klaar').mockResolvedValueOnce('mfa');
    const f = TestBed.createComponent(LoginPage);
    await f.whenStable();
    const el = f.nativeElement as HTMLElement;
    type(el, '#email', 'a@b.nl');
    type(el, '#password', 'goed-wachtwoord');
    (el.querySelector('form') as HTMLFormElement).dispatchEvent(new Event('submit'));
    await flushAll();
    expect(nav).toHaveBeenLastCalledWith('/facturen');
    (el.querySelector('form') as HTMLFormElement).dispatchEvent(new Event('submit'));
    await flushAll();
    expect(nav).toHaveBeenLastCalledWith('/mfa');
  });

  it('open redirect geblokkeerd: externe terug-url -> /', async () => {
    const { router } = setup(null, { terug: '//evil.example/x' });
    const nav = vi.spyOn(router, 'navigateByUrl').mockResolvedValue(true);
    vi.spyOn(TestBed.inject(AuthService), 'login').mockResolvedValue('klaar');
    const f = TestBed.createComponent(LoginPage);
    await f.whenStable();
    const el = f.nativeElement as HTMLElement;
    type(el, '#email', 'a@b.nl');
    type(el, '#password', 'x');
    (el.querySelector('form') as HTMLFormElement).dispatchEvent(new Event('submit'));
    await flushAll();
    expect(nav).toHaveBeenLastCalledWith('/');
  });
});

describe('S8 MFA', () => {
  it('instellen: toont geheim als tekst (geen externe QR-dienst), code invoeren -> verify -> sessie verversen', async () => {
    const { http, router } = setup();
    const nav = vi.spyOn(router, 'navigateByUrl').mockResolvedValue(true);
    const auth = TestBed.inject(AuthService);
    auth.session.set({ userId: 'u', practiceId: 'p', role: 'R1', mfaPending: true });
    auth.mfaSetupRequired.set(true);
    const f = TestBed.createComponent(MfaPage);
    await f.whenStable();
    http.expectOne('/api/auth/csrf').flush({});
    await flushAll();
    http.expectOne({ method: 'POST', url: '/api/auth/mfa/setup' }).flush({ secret: 'JBSWY3DPEHPK3PXP', otpauthUri: 'otpauth://totp/Voorraad?secret=JBSWY3DPEHPK3PXP' });
    await flushAll();
    await f.whenStable();
    const el = f.nativeElement as HTMLElement;
    expect(el.textContent).toContain('JBSW Y3DP EHPK 3PXP');
    expect(el.querySelector('img[src^=http]')).toBeNull();
    type(el, '#code', '123 456');
    (el.querySelector('form') as HTMLFormElement).dispatchEvent(new Event('submit'));
    http.expectOne('/api/auth/csrf').flush({});
    await flushAll();
    const req = http.expectOne({ method: 'POST', url: '/api/auth/mfa/verify' });
    expect(req.request.body).toEqual({ code: '123456' });
    req.flush({ ok: true });
    await flushAll();
    http.expectOne('/api/auth/csrf').flush({});
    await flushAll();
    http.expectOne('/api/auth/session').flush({ userId: 'u', practiceId: 'p', role: 'R1', mfaPending: false });
    await flushAll();
    expect(nav).toHaveBeenLastCalledWith('/');
  });

  it('code onjuist -> melding in role=alert, veld leeg', async () => {
    const { http } = setup();
    const auth = TestBed.inject(AuthService);
    auth.session.set({ userId: 'u', practiceId: 'p', role: 'R2', mfaPending: true });
    const f = TestBed.createComponent(MfaPage);
    await f.whenStable();
    const el = f.nativeElement as HTMLElement;
    type(el, '#code', '000000');
    (el.querySelector('form') as HTMLFormElement).dispatchEvent(new Event('submit'));
    http.expectOne('/api/auth/csrf').flush({});
    await flushAll();
    http.expectOne('/api/auth/mfa/verify').flush({ status: 401, code: 'mfa_onjuist', message: 'Code onjuist of verlopen' }, { status: 401, statusText: 'x' });
    await flushAll();
    await f.whenStable();
    expect(el.querySelector('[role=alert]')?.textContent).toContain('Code onjuist of verlopen');
    expect((el.querySelector('#code') as HTMLInputElement).value).toBe('');
  });
});

describe('S8 uitnodiging en wachtwoord herstellen', () => {
  it('uitnodiging: token uit #fragment (gaat niet naar server-logs), wachtwoorden moeten gelijk en >= 12 tekens', async () => {
    const { http, router } = setup('token=abc_DEF-123');
    const nav = vi.spyOn(router, 'navigateByUrl').mockResolvedValue(true);
    const f = TestBed.createComponent(InvitePage);
    await f.whenStable();
    const el = f.nativeElement as HTMLElement;
    expect(el.querySelector('h1')?.textContent).toContain('Uitnodiging accepteren');
    type(el, '#password', 'kort');
    type(el, '#password2', 'kort');
    (el.querySelector('form') as HTMLFormElement).dispatchEvent(new Event('submit'));
    await f.whenStable();
    expect(el.querySelector('[role=alert]')?.textContent).toContain('Minimaal 12 tekens');
    type(el, '#password', 'lang-genoeg-wachtwoord');
    type(el, '#password2', 'ander-wachtwoord-123');
    (el.querySelector('form') as HTMLFormElement).dispatchEvent(new Event('submit'));
    await f.whenStable();
    expect(el.querySelector('[role=alert]')?.textContent).toContain('Wachtwoorden zijn niet gelijk');
    http.expectNone('/api/auth/accept-invite');
    type(el, '#password2', 'lang-genoeg-wachtwoord');
    (el.querySelector('form') as HTMLFormElement).dispatchEvent(new Event('submit'));
    http.expectOne('/api/auth/csrf').flush({});
    await flushAll();
    const req = http.expectOne({ method: 'POST', url: '/api/auth/accept-invite' });
    expect(req.request.body).toEqual({ token: 'abc_DEF-123', password: 'lang-genoeg-wachtwoord' });
    req.flush(null, { status: 204, statusText: 'No Content' });
    await flushAll();
    expect(nav).toHaveBeenLastCalledWith('/inloggen?klaar=uitnodiging');
  });

  it('reset zonder token -> melding "Link ongeldig", geen formulier', async () => {
    setup(null);
    const f = TestBed.createComponent(ResetPage);
    await f.whenStable();
    const el = f.nativeElement as HTMLElement;
    expect(el.querySelector('[role=alert]')?.textContent).toContain('Link ongeldig of al gebruikt');
    expect(el.querySelector('form')).toBeNull();
  });

  it('reset: verlopen link -> melding van backend + link naar opnieuw aanvragen', async () => {
    const { http } = setup('token=t1');
    const f = TestBed.createComponent(ResetPage);
    await f.whenStable();
    const el = f.nativeElement as HTMLElement;
    type(el, '#password', 'lang-genoeg-wachtwoord');
    type(el, '#password2', 'lang-genoeg-wachtwoord');
    (el.querySelector('form') as HTMLFormElement).dispatchEvent(new Event('submit'));
    http.expectOne('/api/auth/csrf').flush({});
    await flushAll();
    http.expectOne('/api/auth/reset').flush({ status: 400, code: 'validatie', message: 'Link verlopen, vraag een nieuwe aan', field: 'token' }, { status: 400, statusText: 'x' });
    await flushAll();
    await f.whenStable();
    expect(el.querySelector('[role=alert]')?.textContent).toContain('Link verlopen, vraag een nieuwe aan');
    expect(el.querySelector('a[href="/wachtwoord-vergeten"]')).not.toBeNull();
  });

  it('wachtwoord vergeten: na versturen altijd dezelfde bevestiging (role=status)', async () => {
    const { http } = setup();
    const f = TestBed.createComponent(ResetRequestPage);
    await f.whenStable();
    const el = f.nativeElement as HTMLElement;
    type(el, '#email', 'wie@dan.ook');
    (el.querySelector('form') as HTMLFormElement).dispatchEvent(new Event('submit'));
    http.expectOne('/api/auth/csrf').flush({});
    await flushAll();
    http.expectOne('/api/auth/reset-request').flush({ message: 'Als dit adres bij ons bekend is, ontvang je een mail' }, { status: 202, statusText: 'Accepted' });
    await flushAll();
    await f.whenStable();
    expect(el.querySelector('[role=status]')?.textContent).toContain('Als dit adres bij ons bekend is, ontvang je een mail');
  });
});
