// implements: [ux.error_ux.anon, T22] — 401 tijdens werken: sessie leeg, naar inloggen met terug-url (concept staat in sessionStorage)
import { HttpErrorResponse, HttpInterceptorFn } from '@angular/common/http';
import { inject } from '@angular/core';
import { Router } from '@angular/router';
import { catchError, throwError } from 'rxjs';
import { AuthService } from './auth.service';

export const unauthorizedInterceptor: HttpInterceptorFn = (req, next) => {
  const auth = inject(AuthService);
  const router = inject(Router);
  return next(req).pipe(
    catchError((e: unknown) => {
      if (e instanceof HttpErrorResponse && e.status === 401 && !req.url.startsWith('/api/auth/')) {
        auth.session.set(null);
        void router.navigateByUrl(`/inloggen?terug=${encodeURIComponent(router.url)}`);
      }
      return throwError(() => e);
    }),
  );
};
