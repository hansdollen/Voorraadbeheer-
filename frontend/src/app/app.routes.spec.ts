// implements: [S5, S6, S9, T20, AC128, T35] — routes wijzen naar de echte schermen en de navigatie noemt ze
import { TestBed } from '@angular/core/testing';
import { provideRouter } from '@angular/router';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { routes } from './app.routes';
import { App } from './app';
import { AuthService } from './auth/auth.service';
import { AlertsPage } from './alerts/alerts.page';
import { CountPage } from './stock/count.page';
import { OrderListPage } from './stock/order-list.page';
import { DashboardPage } from './stock/dashboard.page';

const load = async (path: string) => {
  const r = routes.find((x) => x.path === path)!;
  return (await (r.loadComponent as () => Promise<unknown>)()) as unknown;
};

describe('AC128 routes en navigatie', () => {
  it('meldingen, tellen, bestellijst en voorraad laden hun eigen scherm (geen tijdelijke pagina)', async () => {
    expect(await load('meldingen')).toBe(AlertsPage);
    expect(await load('tellen')).toBe(CountPage);
    expect(await load('bestellijst')).toBe(OrderListPage);
    expect(await load('voorraad')).toBe(DashboardPage);
  });

  it('de navigatie bevat Voorraad, Meldingen, Bestellijst en Tellen met links, alleen met sessie', async () => {
    TestBed.configureTestingModule({ providers: [provideRouter([]), provideHttpClient(), provideHttpClientTesting()] });
    const http = TestBed.inject(HttpTestingController);
    const f = TestBed.createComponent(App);
    TestBed.inject(AuthService).session.set({ mfaPending: false, practiceId: 'x', role: 'R2', userId: 'u' });
    f.detectChanges();
    await f.whenStable();
    http.match(() => true).forEach((r) => r.flush([]));
    f.detectChanges();
    const links = [...(f.nativeElement as HTMLElement).querySelectorAll('nav[aria-label="Hoofdmenu"] a')].map((a) => [a.textContent!.replace(/\s+/g, ' ').trim().replace(/\s\d+$/, ''), a.getAttribute('href')]);
    expect(links).toEqual([['Voorraad', '/voorraad'], ['Meldingen', '/meldingen'], ['Bestellijst', '/bestellijst'], ['Tellen', '/tellen'], ['Facturen', '/facturen'], ['Producten', '/producten'], ['Instellingen', '/instellingen']]);
  });
});
