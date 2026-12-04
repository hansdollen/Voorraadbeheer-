// implements: [S8, A22, T20] — wachtwoord vergeten; altijd dezelfde bevestiging (geen account-enumeratie)
import { Component, inject, signal } from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { RouterLink } from '@angular/router';
import { AuthService } from '../auth.service';
import { errorMessage } from '../../api/http-errors';

@Component({
  selector: 'app-reset-request',
  imports: [RouterLink],
  template: `
    <main class="auth-card">
      <h1>Wachtwoord vergeten</h1>
      @if (sent(); as msg) {
        <p role="status" class="notice">{{ msg }}</p>
      } @else {
        <form (submit)="$event.preventDefault(); submit()" novalidate>
          <label for="email">E-mailadres</label>
          <input id="email" type="email" autocomplete="username" required maxlength="254"
                 [value]="email()" (input)="email.set(value($event))" aria-describedby="rr-error" />
          <div id="rr-error" aria-live="assertive">
            @if (error()) { <p role="alert" class="error">{{ error() }}</p> }
          </div>
          <button type="submit" [disabled]="busy()">Stuur herstellink</button>
        </form>
      }
      <p><a routerLink="/inloggen">Terug naar inloggen</a></p>
    </main>
  `,
})
export class ResetRequestPage {
  private readonly auth = inject(AuthService);
  readonly email = signal('');
  readonly sent = signal<string | null>(null);
  readonly error = signal<string | null>(null);
  readonly busy = signal(false);

  value(e: Event): string {
    return (e.target as HTMLInputElement).value;
  }

  async submit(): Promise<void> {
    if (!this.email().trim()) return this.error.set('Vul je e-mailadres in');
    this.busy.set(true);
    this.error.set(null);
    try {
      this.sent.set(await this.auth.requestReset(this.email().trim()));
    } catch (e) {
      this.error.set(e instanceof HttpErrorResponse ? errorMessage(e) : 'Er ging iets mis. Probeer het opnieuw.');
    } finally {
      this.busy.set(false);
    }
  }
}
