// implements: [S8, A22, AC15, AC16, TH8, T20] — MFA instellen (geheim als tekst, geen externe QR-dienst) en code controleren
import { Component, OnInit, inject, signal } from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { Router } from '@angular/router';
import { AuthService } from '../auth.service';
import { errorMessage } from '../../api/http-errors';

@Component({
  selector: 'app-mfa',
  template: `
    <main class="auth-card">
      <h1>Tweestapsverificatie</h1>
      @if (secret(); as s) {
        <ol>
          <li>Open je authenticator-app (bijvoorbeeld Microsoft Authenticator of Google Authenticator).</li>
          <li>Kies "account toevoegen" en "sleutel invoeren". Naam: Voorraad. Sleutel:
            <code class="secret" aria-label="Sleutel">{{ grouped(s) }}</code></li>
          <li>Vul hieronder de 6 cijfers in die de app toont.</li>
        </ol>
      } @else if (!auth.mfaSetupRequired()) {
        <p>Vul de 6 cijfers in uit je authenticator-app.</p>
        <p><button type="button" class="link" (click)="setup()">Nog geen app ingesteld? Stel tweestapsverificatie in</button></p>
      }
      <form (submit)="$event.preventDefault(); verify()" novalidate>
        <label for="code">Code</label>
        <input id="code" inputmode="numeric" autocomplete="one-time-code" maxlength="9" required
               [value]="code()" (input)="code.set(value($event))" aria-describedby="mfa-error" />
        <div id="mfa-error" aria-live="assertive">
          @if (error()) { <p role="alert" class="error">{{ error() }}</p> }
        </div>
        <button type="submit" [disabled]="busy()">Bevestigen</button>
      </form>
    </main>
  `,
})
export class MfaPage implements OnInit {
  readonly auth = inject(AuthService);
  private readonly router = inject(Router);
  readonly code = signal('');
  readonly secret = signal<string | null>(null);
  readonly error = signal<string | null>(null);
  readonly busy = signal(false);

  ngOnInit(): void {
    if (this.auth.mfaSetupRequired()) void this.setup();
  }

  value(e: Event): string {
    return (e.target as HTMLInputElement).value;
  }

  grouped(s: string): string {
    return s.replace(/(.{4})(?=.)/g, '$1 ');
  }

  async setup(): Promise<void> {
    this.error.set(null);
    try {
      this.secret.set((await this.auth.mfaSetup()).secret);
    } catch (e) {
      this.error.set(e instanceof HttpErrorResponse ? errorMessage(e) : 'Er ging iets mis. Probeer het opnieuw.');
    }
  }

  async verify(): Promise<void> {
    const code = this.code().replace(/\s/g, '');
    if (!/^[0-9]{6}$/.test(code)) {
      this.error.set('Vul de 6 cijfers uit je app in');
      return;
    }
    this.busy.set(true);
    this.error.set(null);
    try {
      await this.auth.mfaVerify(code);
      await this.router.navigateByUrl('/');
    } catch (e) {
      this.error.set(e instanceof HttpErrorResponse ? errorMessage(e) : 'Er ging iets mis. Probeer het opnieuw.');
      this.code.set('');
    } finally {
      this.busy.set(false);
    }
  }
}
