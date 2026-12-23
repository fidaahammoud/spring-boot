// Unit-test setup shared by the .spec.ts files: HttpClient with a fake backend, and fakes for
// login, toasts and confirmations.

import { provideHttpClient, withInterceptors } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { EnvironmentProviders, Provider, computed, signal } from '@angular/core';
import { TestBed } from '@angular/core/testing';
import { MATERIAL_ANIMATIONS } from '@angular/material/core';
import { provideRouter } from '@angular/router';
import { Observable, of } from 'rxjs';
import { AuthService } from '../app/core/auth/auth.service';
import { apiErrorInterceptor } from '../app/core/http/api-error.interceptor';
import { CurrentUser, Role } from '../app/core/models/user';
import { NotificationService } from '../app/core/notify/notification.service';
import { ConfirmOptions, ConfirmService } from '../app/shared/components/confirm-dialog';

/** Records toasts instead of opening snack bars. */
export class FakeNotifications {
  readonly messages: { kind: 'success' | 'info' | 'error'; text: string }[] = [];
  success(text: string): void {
    this.messages.push({ kind: 'success', text });
  }
  info(text: string): void {
    this.messages.push({ kind: 'info', text });
  }
  error(error: unknown, prefix?: string): void {
    this.messages.push({
      kind: 'error',
      text: `${prefix ?? ''} ${(error as { summary?: string }).summary ?? error}`.trim(),
    });
  }
}

/** Answers every confirmation with `answer` and records the requests. */
export class FakeConfirm {
  answer = true;
  readonly asked: ConfirmOptions[] = [];
  confirm(options: ConfirmOptions): Observable<boolean> {
    this.asked.push(options);
    return of(this.answer);
  }
}

/** A signed-in user (ADMIN by default); `signInAs('VIEWER')` to test the read-only UI. */
export class FakeAuth {
  private readonly current = signal<CurrentUser | null>({ username: 'admin', roles: ['ADMIN'] });
  readonly user = this.current.asReadonly();
  readonly isAdmin = computed(() => this.current()?.roles.includes('ADMIN') ?? false);
  signInAs(role: Role): void {
    this.current.set({ username: role.toLowerCase(), roles: [role] });
  }
  session(): Observable<CurrentUser | null> {
    return of(this.current());
  }
  signedOut(): void {
    this.current.set(null);
  }
}

/** HttpClient with the real error interceptor + testing backend, router, fakes for dialogs/toasts. */
export function testProviders(): (Provider | EnvironmentProviders)[] {
  return [
    provideHttpClient(withInterceptors([apiErrorInterceptor])),
    provideHttpClientTesting(),
    provideRouter([]),
    { provide: MATERIAL_ANIMATIONS, useValue: { animationsDisabled: true } },
    { provide: NotificationService, useClass: FakeNotifications },
    { provide: ConfirmService, useClass: FakeConfirm },
    { provide: AuthService, useClass: FakeAuth },
  ];
}

export function http(): HttpTestingController {
  return TestBed.inject(HttpTestingController);
}

export function notifications(): FakeNotifications {
  return TestBed.inject(NotificationService) as unknown as FakeNotifications;
}

export function auth(): FakeAuth {
  return TestBed.inject(AuthService) as unknown as FakeAuth;
}

export function confirmations(): FakeConfirm {
  return TestBed.inject(ConfirmService) as unknown as FakeConfirm;
}

export const problem = (status: number, detail: string, extra: object = {}) => ({
  body: { title: 'x', status, detail, ...extra },
  opts: { status, statusText: 'x', headers: { 'Content-Type': 'application/problem+json' } },
});

/**
 * Runs effects/change detection without waiting for pending HTTP requests (whenStable would wait
 * for them). Call after flushing responses so resources and chained resources update.
 */
export async function settle(rounds = 3): Promise<void> {
  for (let i = 0; i < rounds; i++) {
    TestBed.tick();
    await new Promise((resolve) => setTimeout(resolve));
  }
}
