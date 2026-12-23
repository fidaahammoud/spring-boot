// HTTP interceptor (runs on every request): when an API call answers 401 (session ended),
// sends the user to the login page and back to the current page afterwards.

import { HttpInterceptorFn } from '@angular/common/http';
import { inject } from '@angular/core';
import { Router } from '@angular/router';
import { catchError, throwError } from 'rxjs';
import { API_BASE_URL } from '../config/api-config';
import { ApiError } from '../http/api-error';
import { AuthService } from './auth.service';

/**
 * A 401 from an API call means the session ended (expired, logged out in another tab, gateway
 * restarted): go to the login page, then back to the current page. The auth endpoints
 * themselves answer 401 as a normal result, so they are left alone.
 */
export const authInterceptor: HttpInterceptorFn = (req, next) => {
  const auth = inject(AuthService);
  const router = inject(Router);
  const authPrefix = `${inject(API_BASE_URL)}/auth/`;
  return next(req).pipe(
    catchError((error: unknown) => {
      if (error instanceof ApiError && error.status === 401 && !req.url.startsWith(authPrefix)) {
        auth.signedOut(router.url);
      }
      return throwError(() => error);
    }),
  );
};
