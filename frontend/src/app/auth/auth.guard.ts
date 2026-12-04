// implements: [ux.error_ux.anon, T20]
import { CanActivateFn } from '@angular/router';
export const authGuard: CanActivateFn = () => true;
export const ownerGuard: CanActivateFn = () => true;
