// implements: [T20] — app-shell: navigatie alleen met sessie, uitloggen
import { Component, inject } from '@angular/core';
import { Router, RouterLink, RouterOutlet } from '@angular/router';
import { AuthService } from './auth/auth.service';

@Component({
  selector: 'app-root',
  imports: [RouterOutlet, RouterLink],
  template: `
    <a class="skip" href="#inhoud">Naar inhoud</a>
    @if (auth.session(); as s) {
      @if (!s.mfaPending) {
        <header class="top">
          <a routerLink="/" class="brand">Voorraad</a>
          <nav aria-label="Hoofdmenu"></nav>
          <button type="button" (click)="logout()">Uitloggen</button>
        </header>
      }
    }
    <div id="inhoud" tabindex="-1"><router-outlet /></div>
  `,
})
export class App {
  readonly auth = inject(AuthService);
  private readonly router = inject(Router);

  async logout(): Promise<void> {
    await this.auth.logout();
    await this.router.navigateByUrl('/inloggen');
  }
}
