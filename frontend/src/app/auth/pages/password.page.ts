// implements: [S8, A22, TH13, T20] — uitnodiging accepteren en wachtwoord herstellen; token uit #fragment (niet in server-logs of Referer)
import { Component, Directive, OnInit, inject, signal } from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { AuthService } from '../auth.service';
import { errorMessage } from '../../api/http-errors';

export const MIN_PASSWORD = 12;

@Directive()
abstract class PasswordForm implements OnInit {
  protected readonly auth = inject(AuthService);
  private readonly router = inject(Router);
  private readonly route = inject(ActivatedRoute);
  readonly password = signal('');
  readonly password2 = signal('');
  readonly error = signal<string | null>(null);
  readonly busy = signal(false);
  token: string | null = null;
  abstract readonly done: string;
  protected abstract send(token: string, password: string): Promise<void>;

  ngOnInit(): void {
    const frag = this.route.snapshot.fragment;
    this.token = frag ? new URLSearchParams(frag).get('token') : null;
    // token niet in de adresbalk/geschiedenis laten staan
    if (this.token && typeof history !== 'undefined') history.replaceState(history.state, '', location.pathname);
  }

  value(e: Event): string {
    return (e.target as HTMLInputElement).value;
  }

  async submit(): Promise<void> {
    if (!this.token || this.busy()) return;
    if (this.password().length < MIN_PASSWORD) return this.error.set(`Minimaal ${MIN_PASSWORD} tekens`);
    if (this.password() !== this.password2()) return this.error.set('Wachtwoorden zijn niet gelijk');
    this.busy.set(true);
    this.error.set(null);
    try {
      await this.send(this.token, this.password());
      await this.router.navigateByUrl(`/inloggen?klaar=${this.done}`);
    } catch (e) {
      this.error.set(e instanceof HttpErrorResponse ? errorMessage(e) : 'Er ging iets mis. Probeer het opnieuw.');
    } finally {
      this.busy.set(false);
    }
  }
}

const TEMPLATE = `
  <main class="auth-card">
    <h1>{{ title }}</h1>
    @if (!token) {
      <p role="alert" class="error">Link ongeldig of al gebruikt.</p>
      <p><a routerLink="/wachtwoord-vergeten">Nieuwe link aanvragen</a></p>
    } @else {
      <form (submit)="$event.preventDefault(); submit()" novalidate>
        <label for="password">Nieuw wachtwoord (minimaal 12 tekens)</label>
        <input id="password" type="password" autocomplete="new-password" required minlength="12" maxlength="200"
               [value]="password()" (input)="password.set(value($event))" aria-describedby="pw-error" />
        <label for="password2">Herhaal wachtwoord</label>
        <input id="password2" type="password" autocomplete="new-password" required maxlength="200"
               [value]="password2()" (input)="password2.set(value($event))" aria-describedby="pw-error" />
        <div id="pw-error" aria-live="assertive">
          @if (error()) {
            <p role="alert" class="error">{{ error() }}</p>
            <p><a routerLink="/wachtwoord-vergeten">Nieuwe link aanvragen</a></p>
          }
        </div>
        <button type="submit" [disabled]="busy()">Wachtwoord instellen</button>
      </form>
    }
  </main>
`;

@Component({ selector: 'app-invite', imports: [RouterLink], template: TEMPLATE })
export class InvitePage extends PasswordForm {
  readonly title = 'Uitnodiging accepteren';
  readonly done = 'uitnodiging';
  protected send(token: string, password: string) { return this.auth.acceptInvite(token, password); }
}

@Component({ selector: 'app-reset', imports: [RouterLink], template: TEMPLATE })
export class ResetPage extends PasswordForm {
  readonly title = 'Nieuw wachtwoord instellen';
  readonly done = 'reset';
  protected send(token: string, password: string) { return this.auth.resetPassword(token, password); }
}
