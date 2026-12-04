// implements: [ux.error_ux.anon, ux.error_ux.P2, T20] — anoniem -> inloggen (met terug-url), MFA open -> /mfa, P1-schermen alleen voor R1
import { inject } from '@angular/core';
import { ActivatedRouteSnapshot, CanActivateFn, Router, RouterStateSnapshot, UrlTree } from '@angular/router';
import { AuthService } from './auth.service';

async function ensureLoaded(auth: AuthService) {
  if (!auth.loaded) await auth.load();
}

export const authGuard = (async (_route: ActivatedRouteSnapshot, state: RouterStateSnapshot): Promise<true | UrlTree> => {
  const auth = inject(AuthService);
  const router = inject(Router);
  await ensureLoaded(auth);
  const s = auth.session();
  if (!s) return router.createUrlTree(['/inloggen'], { queryParams: { terug: state.url } });
  if (s.mfaPending) return router.createUrlTree(['/mfa']);
  return true;
}) satisfies CanActivateFn;

export const ownerGuard = (async (route: ActivatedRouteSnapshot, state: RouterStateSnapshot): Promise<true | UrlTree> => {
  // inject() alleen vóór de eerste await: daarna is de injectiecontext weg
  const auth = inject(AuthService);
  const router = inject(Router);
  const base = await authGuard(route, state);
  if (base !== true) return base;
  return auth.session()?.role === 'R1' ? true : router.createUrlTree(['/']);
}) satisfies CanActivateFn;

/** MFA-scherm alleen met een sessie die MFA nog moet afronden. */
export const mfaGuard: CanActivateFn = async () => {
  const auth = inject(AuthService);
  const router = inject(Router);
  await ensureLoaded(auth);
  const s = auth.session();
  if (!s) return router.createUrlTree(['/inloggen']);
  return s.mfaPending ? true : router.createUrlTree(['/']);
};

/** Interne terug-url: alleen eigen paden, geen "//host" of "/\host" (open redirect). */
export function safeReturnUrl(url: string | null): string {
  if (!url || !url.startsWith('/') || url.startsWith('//') || url.startsWith('/\\')) return '/';
  return url;
}
