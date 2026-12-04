// implements: [T20] — app-shell: navigatie alleen met sessie, uitloggen
import { Component, effect, inject } from '@angular/core';
import { NavigationEnd, Router, RouterLink, RouterLinkActive, RouterOutlet } from '@angular/router';
import { filter } from 'rxjs';
import { InvoiceService } from './invoices/invoice.service';
import { AuthService } from './auth/auth.service';

@Component({
  selector: 'app-root',
  imports: [RouterOutlet, RouterLink, RouterLinkActive],
  template: `
    <a class="skip" href="#inhoud">Naar inhoud</a>
    @if (auth.session(); as s) {
      @if (!s.mfaPending) {
        <header class="top">
          <a routerLink="/" class="brand">Voorraad</a>
          <nav aria-label="Hoofdmenu">
            <a routerLink="/voorraad" routerLinkActive="active" ariaCurrentWhenActive="page">Voorraad</a>
            <a routerLink="/meldingen" routerLinkActive="active" ariaCurrentWhenActive="page">Meldingen</a>
            <a routerLink="/bestellijst" routerLinkActive="active" ariaCurrentWhenActive="page">Bestellijst</a>
            <a routerLink="/tellen" routerLinkActive="active" ariaCurrentWhenActive="page">Tellen</a>
            <a routerLink="/facturen" routerLinkActive="active" ariaCurrentWhenActive="page">Facturen
              @if (invoices.reviewCount() > 0) { <span class="badge" [attr.aria-label]="invoices.reviewCount() + ' te controleren'">{{ invoices.reviewCount() }}</span> }
            </a>
            <a routerLink="/producten" routerLinkActive="active" ariaCurrentWhenActive="page">Producten</a>
            <a routerLink="/instellingen" routerLinkActive="active" ariaCurrentWhenActive="page">Instellingen</a>
          </nav>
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
  readonly invoices = inject(InvoiceService);

  constructor() {
    // teller 'te controleren' in de navigatie (S2): bij inloggen en bij elke navigatie verversen
    effect(() => {
      const s = this.auth.session();
      if (s && !s.mfaPending) void this.invoices.refreshReviewCount().catch(() => undefined);
    });
    this.router.events.pipe(filter((e) => e instanceof NavigationEnd)).subscribe(() => {
      const s = this.auth.session();
      if (s && !s.mfaPending) void this.invoices.refreshReviewCount().catch(() => undefined);
    });
  }

  async logout(): Promise<void> {
    await this.auth.logout();
    await this.router.navigateByUrl('/inloggen');
  }
}
