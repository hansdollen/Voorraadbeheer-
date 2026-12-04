// implements: [S8, ux.error_ux.anon, T20] — S8 vrij toegankelijk, al het andere achter authGuard
import { Routes } from '@angular/router';
import { authGuard, mfaGuard } from './auth/auth.guard';

export const routes: Routes = [
  { path: 'inloggen', title: 'Inloggen · Voorraad', loadComponent: () => import('./auth/pages/login.page').then((m) => m.LoginPage) },
  { path: 'mfa', title: 'Tweestapsverificatie · Voorraad', canActivate: [mfaGuard], loadComponent: () => import('./auth/pages/mfa.page').then((m) => m.MfaPage) },
  { path: 'uitnodiging', title: 'Uitnodiging · Voorraad', loadComponent: () => import('./auth/pages/password.page').then((m) => m.InvitePage) },
  { path: 'reset', title: 'Nieuw wachtwoord · Voorraad', loadComponent: () => import('./auth/pages/password.page').then((m) => m.ResetPage) },
  { path: 'wachtwoord-vergeten', title: 'Wachtwoord vergeten · Voorraad', loadComponent: () => import('./auth/pages/reset-request.page').then((m) => m.ResetRequestPage) },
  { path: 'facturen', title: 'Facturen · Voorraad', canActivate: [authGuard], loadComponent: () => import('./invoices/invoices.page').then((m) => m.InvoicesPage) },
  { path: 'facturen/:id', title: 'Factuur controleren · Voorraad', canActivate: [authGuard], loadComponent: () => import('./invoices/review.page').then((m) => m.ReviewPage) },
  { path: 'producten', title: 'Producten · Voorraad', canActivate: [authGuard], loadComponent: () => import('./products/products.page').then((m) => m.ProductsPage) },
  { path: 'producten/:id', title: 'Product · Voorraad', canActivate: [authGuard], loadComponent: () => import('./products/product.page').then((m) => m.ProductPage) },
  { path: 'instellingen', title: 'Instellingen · Voorraad', canActivate: [authGuard], loadComponent: () => import('./admin/settings.page').then((m) => m.SettingsPage) },
  { path: 'voorraad', title: 'Voorraad · Voorraad', canActivate: [authGuard], loadComponent: () => import('./stock/dashboard.page').then((m) => m.DashboardPage) },
  // S9, S6, S5 volgen in T35; tot dan een tijdelijke pagina
  { path: 'bestellijst', title: 'Bestellijst · Voorraad', canActivate: [authGuard], loadComponent: () => import('./stock/soon.page').then((m) => m.SoonPage) },
  { path: 'meldingen', title: 'Meldingen · Voorraad', canActivate: [authGuard], loadComponent: () => import('./stock/soon.page').then((m) => m.SoonPage) },
  { path: 'tellen', title: 'Tellen · Voorraad', canActivate: [authGuard], loadComponent: () => import('./stock/soon.page').then((m) => m.SoonPage) },
  { path: '', pathMatch: 'full', redirectTo: 'voorraad' },
  { path: '**', redirectTo: '' },
];
