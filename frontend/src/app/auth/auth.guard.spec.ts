// implements: [ux.error_ux.anon, A22, T20] — elke route behalve S8 -> login; MFA nog open -> MFA-scherm
import { TestBed } from '@angular/core/testing';
import { provideRouter, Router, UrlTree } from '@angular/router';
import { signal } from '@angular/core';
import { authGuard, ownerGuard } from './auth.guard';
import { AuthService, Session } from './auth.service';

class FakeAuth {
  session = signal<Session | null>(null);
  loaded = true;
  async load() { this.loaded = true; }
}

describe('authGuard', () => {
  let fake: FakeAuth;
  beforeEach(() => {
    fake = new FakeAuth();
    TestBed.configureTestingModule({ providers: [provideRouter([]), { provide: AuthService, useValue: fake }] });
  });

  const run = (guard: typeof authGuard, url = '/facturen') =>
    TestBed.runInInjectionContext(() => guard({} as never, { url } as never)) as Promise<boolean | UrlTree>;

  it('anoniem -> /inloggen met terug-url', async () => {
    const r = await run(authGuard);
    expect(TestBed.inject(Router).serializeUrl(r as UrlTree)).toBe('/inloggen?terug=%2Ffacturen');
  });

  it('MFA nog niet afgerond -> /mfa', async () => {
    fake.session.set({ userId: 'u', practiceId: 'p', role: 'R1', mfaPending: true });
    const r = await run(authGuard);
    expect(TestBed.inject(Router).serializeUrl(r as UrlTree)).toBe('/mfa');
  });

  it('ingelogd -> doorlaten', async () => {
    fake.session.set({ userId: 'u', practiceId: 'p', role: 'R2', mfaPending: false });
    expect(await run(authGuard)).toBe(true);
  });

  it('ownerGuard: R2 -> startpagina (knoppen/schermen voor P1 niet zichtbaar), R1 -> doorlaten', async () => {
    fake.session.set({ userId: 'u', practiceId: 'p', role: 'R2', mfaPending: false });
    expect(TestBed.inject(Router).serializeUrl((await run(ownerGuard)) as UrlTree)).toBe('/');
    fake.session.set({ userId: 'u', practiceId: 'p', role: 'R1', mfaPending: false });
    expect(await run(ownerGuard)).toBe(true);
  });
});
