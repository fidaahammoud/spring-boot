// HTTP interceptor (runs on every request): converts every failed response into an ApiError
// so pages can show a clear message.

import { HttpErrorResponse, HttpInterceptorFn } from '@angular/common/http';
import { catchError, throwError } from 'rxjs';
import { ApiError } from './api-error';

/**
 * Converts every HTTP failure into an {@link ApiError}: RFC 9457 problem bodies from the
 * services, the gateway's own error format, Nginx's "gateway down" answer and network errors
 * all reach the components in the same shape, with a readable message per status.
 */
export const apiErrorInterceptor: HttpInterceptorFn = (req, next) =>
  next(req).pipe(
    catchError((error: unknown) =>
      throwError(() => (error instanceof HttpErrorResponse ? ApiError.from(error) : error)),
    ),
  );
