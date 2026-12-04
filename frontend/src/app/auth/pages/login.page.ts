// implements: [S8, A22, T20] — inloggen
import { Component, inject, signal } from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { AuthService } from '../auth.service';
import { safeReturnUrl } from '../auth.guard';
import { errorMessage } from '../../api/http-errors';

const NOTICES: Record<string, string> = {
  uitnodiging: 'Je wachtwoord is ingesteld. Log nu in.',
  reset: 'Je nieuwe wachtwoord is ingesteld. Log nu in.',
};

@Component({
  selector: 'app-login',
  imports: [RouterLink],
  template: `
    <main class="auth-card">
      <h1>Inloggen</h1>
      @if (notice) { <p role="status" class="notice">{{ notice }}</p> }
      <form (submit)="$event.preventDefault(); submit()" novalidate>
        <label for="email">E-mailadres</label>
        <input id="email" type="email" autocomplete="username" required maxlength="254"
               [value]="email()" (input)="email.set(value($event))" [attr.aria-invalid]="!!error()" aria-describedby="login-error" />
        <label for="password">Wachtwoord</label>
        <input id="password" type="password" autocomplete="current-password" required maxlength="128"
               [value]="password()" (input)="password.set(value($event))" [attr.aria-invalid]="!!error()" aria-describedby="login-error" />
        <div id="login-error" aria-live="assertive">
          @if (error()) { <p role="alert" class="error">{{ error() }}</p> }
        </div>
        <button type="submit" [disabled]="busy()">{{ busy() ? 'Bezig…' : 'Inloggen' }}</button>
      </form>
      <p><a routerLink="/wachtwoord-vergeten">Wachtwoord vergeten?</a></p>
    </main>
  `,
})
export class LoginPage {
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);
  private readonly route = inject(ActivatedRoute);
  readonly email = signal('');
  readonly password = signal('');
  readonly error = signal<string | null>(null);
  readonly busy = signal(false);
  readonly notice = NOTICES[this.route.snapshot.queryParamMap.get('klaar') ?? ''] ?? null;

  value(e: Event): string {
    return (e.target as HTMLInputElement).value;
  }

  async submit(): Promise<void> {
    if (this.busy()) return;
    if (!this.email().trim() || !this.password()) {
      this.error.set('Vul je e-mailadres en wachtwoord in');
      return;
    }
    this.busy.set(true);
    this.error.set(null);
    try {
      const step = await this.auth.login(this.email().trim(), this.password());
      await this.router.navigateByUrl(step === 'klaar' ? safeReturnUrl(this.route.snapshot.queryParamMap.get('terug')) : '/mfa');
    } catch (e) {
      this.error.set(e instanceof HttpErrorResponse ? errorMessage(e) : 'Er ging iets mis. Probeer het opnieuw.');
      this.password.set('');
    } finally {
      this.busy.set(false);
    }
  }
}
