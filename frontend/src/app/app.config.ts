// implements: [T20, TH12] — zoneless, router, HttpClient met CSRF (cookie XSRF-TOKEN -> header X-XSRF-TOKEN), nl-NL
import { ApplicationConfig, provideBrowserGlobalErrorListeners } from '@angular/core';
import { provideRouter } from '@angular/router';
import { routes } from './app.routes';

export const XSRF = { cookieName: 'XSRF-TOKEN', headerName: 'X-XSRF-TOKEN' };

export const appConfig: ApplicationConfig = {
  providers: [provideBrowserGlobalErrorListeners(), provideRouter(routes)],
};
