// implements: [T20, TH12, ux.a11y] — zoneless (Angular 22-default, geen zone.js), router, HttpClient met CSRF (cookie XSRF-TOKEN -> header X-XSRF-TOKEN), nl-NL
import { ApplicationConfig, LOCALE_ID, provideBrowserGlobalErrorListeners } from '@angular/core';
import { registerLocaleData } from '@angular/common';
import localeNl from '@angular/common/locales/nl';
import { provideHttpClient, withFetch, withInterceptors, withXsrfConfiguration } from '@angular/common/http';
import { unauthorizedInterceptor } from './auth/unauthorized.interceptor';
import { provideRouter, withComponentInputBinding } from '@angular/router';
import { routes } from './app.routes';

/** Moet gelijk zijn aan Spring Security csrf.spa(): cookie XSRF-TOKEN, header X-XSRF-TOKEN (stack trap, CsrfFlowTest). */
export const XSRF = { cookieName: 'XSRF-TOKEN', headerName: 'X-XSRF-TOKEN' };

registerLocaleData(localeNl);

export const appConfig: ApplicationConfig = {
  providers: [
    provideBrowserGlobalErrorListeners(),
    provideRouter(routes, withComponentInputBinding()),
    provideHttpClient(withFetch(), withXsrfConfiguration(XSRF), withInterceptors([unauthorizedInterceptor])),
    { provide: LOCALE_ID, useValue: 'nl-NL' },
  ],
};
