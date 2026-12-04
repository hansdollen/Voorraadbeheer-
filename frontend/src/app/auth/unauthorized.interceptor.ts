import { HttpInterceptorFn } from '@angular/common/http';
export const unauthorizedInterceptor: HttpInterceptorFn = (req, next) => next(req);
