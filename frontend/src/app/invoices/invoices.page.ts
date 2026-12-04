import { Component, InjectionToken } from '@angular/core';
export const REFRESH_SCHEDULER = new InjectionToken<(ms: number, fn: () => void) => () => void>('refresh');
export const HEIC_CONVERTER = new InjectionToken<(b: Blob) => Promise<Blob>>('heic');
@Component({ selector: 'app-invoices', template: '' })
export class InvoicesPage {}
