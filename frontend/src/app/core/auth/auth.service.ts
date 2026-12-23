// Login state of the console: login, logout, "who am I" (GET /auth/me), current user and
// role (ADMIN / VIEWER). The session itself lives in the gateway (HttpOnly cookie).

import { HttpClient } from '@angular/common/http';
import { Injectable, computed, inject, signal } from '@angular/core';
import { Router } from '@angular/router';
import { Observable, catchError, map, of, switchMap, tap } from 'rxjs';
import { API_BASE_URL } from '../config/api-config';
import { CurrentUser } from '../models/user';

/**
 * Session of the web console. The gateway keeps the session; the browser only holds an HttpOnly
 * cookie that JavaScript cannot read, so the app asks `GET /auth/me` who is logged in.
 * CSRF: the gateway sets the `XSRF-TOKEN` cookie and Angular's HttpClient copies it into the
 * `X-XSRF-TOKEN` header of every write request (built-in, same-origin URLs only).
 */
@Injectable({ providedIn: 'root' })
export class AuthService {
  private readonly http = inject(HttpClient);
  private readonly router = inject(Router);
  private readonly base = `${inject(API_BASE_URL)}/auth`;

  /** `undefined` until the session was checked once, then the user or `null`. */
  private readonly current = signal<CurrentUser | null | undefined>(undefined);

  readonly user = this.current.asReadonly();
  readonly isAdmin = computed(() => this.current()?.roles.includes('ADMIN') ?? false);

  /** Who is logged in (cached after the first answer); `null` when nobody is. */
  session(): Observable<CurrentUser | null> {
    const known = this.current();
    return known !== undefined ? of(known) : this.refresh();
  }

  /** Asks the gateway; a 401 means "not logged in". It also gets the CSRF cookie issued. */
  refresh(): Observable<CurrentUser | null> {
    return this.http.get<CurrentUser>(`${this.base}/me`).pipe(
      catchError(() => of(null)),
      tap((user) => this.current.set(user)),
    );
  }

  login(username: string, password: string): Observable<CurrentUser> {
    // URLSearchParams encodes every reserved character (HttpParams leaves e.g. '=' as is).
    const body = new URLSearchParams({ username, password });
    // The CSRF cookie must exist before the POST: `refresh` makes sure the gateway issued it.
    return this.refresh().pipe(
      switchMap(() =>
        this.http.post<CurrentUser>(`${this.base}/login`, body.toString(), {
          headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
        }),
      ),
      tap((user) => this.current.set(user)),
    );
  }

  logout(): Observable<void> {
    return this.http.post<void>(`${this.base}/logout`, null).pipe(
      catchError(() => of(undefined)),
      map(() => undefined),
      tap(() => this.signedOut()),
    );
  }

  /** The session is gone (logout, expiry, gateway restart): back to the login page. */
  signedOut(returnUrl?: string): void {
    this.current.set(null);
    const queryParams = returnUrl && returnUrl !== '/' ? { returnUrl } : {};
    void this.router.navigate(['/login'], { queryParams });
  }
}
