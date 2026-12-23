// Route guards: authGuard (must be logged in), adminGuard (write pages for ADMIN only),
// guestGuard (skip the login page when already logged in).

import { inject } from '@angular/core';
import { CanActivateFn, Router } from '@angular/router';
import { map } from 'rxjs';
import { AuthService } from './auth.service';

/** Every console page needs a session; otherwise go to the login page and come back after. */
export const authGuard: CanActivateFn = (_route, state) => {
  const router = inject(Router);
  return inject(AuthService)
    .session()
    .pipe(
      map((user) =>
        user ? true : router.createUrlTree(['/login'], { queryParams: { returnUrl: state.url } }),
      ),
    );
};

/** Pages that only change data (e.g. "New order") are not offered to read-only users. */
export const adminGuard: CanActivateFn = () =>
  inject(AuthService).isAdmin() ? true : inject(Router).createUrlTree(['/dashboard']);

/** The login page is skipped when a session already exists. */
export const guestGuard: CanActivateFn = () => {
  const router = inject(Router);
  return inject(AuthService)
    .session()
    .pipe(map((user) => (user ? router.createUrlTree(['/dashboard']) : true)));
};
