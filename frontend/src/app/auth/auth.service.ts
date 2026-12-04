// implements: [A22, AC14, TH12, T20] — sessie-state en auth-aanroepen (S8); CSRF-cookie ophalen vóór muterende auth-stappen en opnieuw na sessiewissel
import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { Injectable, inject, signal } from '@angular/core';
import { firstValueFrom } from 'rxjs';
import type { LoginRequest, LoginResponse, MfaSetupResponse, MfaVerifyRequest, ResetRequest, SessionInfo, TokenPasswordRequest } from '../api/api-types';

export type Session = SessionInfo;
export type LoginStep = 'klaar' | 'mfa' | 'mfa-instellen';
export type MfaSetup = MfaSetupResponse;

@Injectable({ providedIn: 'root' })
export class AuthService {
  private readonly http = inject(HttpClient);
  readonly session = signal<Session | null>(null);
  /** Alleen bekend direct na login; na herladen biedt het MFA-scherm een knop om alsnog in te stellen. */
  readonly mfaSetupRequired = signal(false);
  loaded = false;

  readonly isOwner = () => this.session()?.role === 'R1';

  /**
   * Spring zet de cookie XSRF-TOKEN pas als het token gelezen wordt; na login of MFA krijgt de sessie een nieuw id
   * en is het oude token ongeldig. Daarom vóór de eerste muterende stap en na elke sessiewissel opnieuw ophalen.
   */
  private csrf(): Promise<unknown> {
    return firstValueFrom(this.http.get('/api/auth/csrf'));
  }

  async load(): Promise<void> {
    try {
      this.session.set(await firstValueFrom(this.http.get<Session>('/api/auth/session')));
    } catch (e) {
      if (!(e instanceof HttpErrorResponse) || e.status !== 401) throw e;
      this.session.set(null);
    }
    this.loaded = true;
  }

  async login(email: string, password: string): Promise<LoginStep> {
    await this.csrf();
    const r = await firstValueFrom(this.http.post<LoginResponse>('/api/auth/login', { email, password } satisfies LoginRequest));
    await this.csrf();
    await this.load();
    this.mfaSetupRequired.set(r.mfaSetupRequired);
    return r.mfaSetupRequired ? 'mfa-instellen' : r.mfaRequired ? 'mfa' : 'klaar';
  }

  async mfaSetup(): Promise<MfaSetup> {
    await this.csrf();
    return firstValueFrom(this.http.post<MfaSetup>('/api/auth/mfa/setup', {}));
  }

  async mfaVerify(code: string): Promise<void> {
    await this.csrf();
    await firstValueFrom(this.http.post('/api/auth/mfa/verify', { code } satisfies MfaVerifyRequest));
    await this.csrf();
    await this.load();
    this.mfaSetupRequired.set(false);
  }

  async logout(): Promise<void> {
    try {
      await firstValueFrom(this.http.post('/api/auth/logout', {}));
    } finally {
      this.session.set(null);
      await this.csrf().catch(() => undefined);
    }
  }

  async requestReset(email: string): Promise<string> {
    await this.csrf();
    const r = await firstValueFrom(this.http.post<{ message: string }>('/api/auth/reset-request', { email } satisfies ResetRequest));
    return r.message;
  }

  async acceptInvite(token: string, password: string): Promise<void> {
    await this.csrf();
    await firstValueFrom(this.http.post('/api/auth/accept-invite', { token, password } satisfies TokenPasswordRequest));
  }

  async resetPassword(token: string, password: string): Promise<void> {
    await this.csrf();
    await firstValueFrom(this.http.post('/api/auth/reset', { token, password } satisfies TokenPasswordRequest));
  }
}
