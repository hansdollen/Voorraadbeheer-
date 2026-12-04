// implements: [A22, T20] — sessie-state en auth-aanroepen (S8)
import { Injectable, signal } from '@angular/core';

export interface Session { userId: string; practiceId: string; role: string; mfaPending: boolean }
export type LoginStep = 'klaar' | 'mfa' | 'mfa-instellen';

@Injectable({ providedIn: 'root' })
export class AuthService {
  readonly session = signal<Session | null>(null);
  readonly mfaSetupRequired = signal(false);
  loaded = false;
  async load(): Promise<void> {}
  async login(_email: string, _password: string): Promise<LoginStep> { return 'klaar'; }
  async logout(): Promise<void> {}
  async requestReset(_email: string): Promise<string> { return ''; }
}
