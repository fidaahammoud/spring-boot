// Login page (/login): username + password form, sends them to the gateway (POST /auth/login),
// then opens the page the user wanted.

import { ChangeDetectionStrategy, Component, inject, input, signal } from '@angular/core';
import { NonNullableFormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { MatButton, MatIconButton } from '@angular/material/button';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatIcon } from '@angular/material/icon';
import { MatInput } from '@angular/material/input';
import { MatProgressSpinner } from '@angular/material/progress-spinner';
import { Router } from '@angular/router';
import { AuthService } from '../../core/auth/auth.service';
import { ApiError } from '../../core/http/api-error';

/** Sign-in screen. The gateway checks the credentials and starts the session. */
@Component({
  selector: 'app-login-page',
  imports: [
    ReactiveFormsModule,
    MatFormFieldModule,
    MatInput,
    MatButton,
    MatIconButton,
    MatIcon,
    MatProgressSpinner,
  ],
  changeDetection: ChangeDetectionStrategy.OnPush,
  host: { class: 'login-screen' },
  template: `
    <main class="login-card" aria-labelledby="login-title">
      <div class="mb-8 flex items-center gap-3">
        <span class="login-mark" aria-hidden="true"><mat-icon>hub</mat-icon></span>
        <span class="leading-tight">
          <span class="block text-base font-semibold text-slate-900">Commerce Console</span>
          <span class="block text-xs text-slate-500">Microservices back office</span>
        </span>
      </div>

      <h1 id="login-title" class="text-2xl font-semibold text-slate-900">Sign in</h1>
      <p class="mt-1 mb-6 text-sm text-slate-500">
        Use the account configured for this installation.
      </p>

      @if (error(); as message) {
        <div class="notice badge-danger mb-5" role="alert" data-testid="login-error">
          <mat-icon aria-hidden="true">error_outline</mat-icon>
          <span>{{ message }}</span>
        </div>
      }

      <form [formGroup]="form" (ngSubmit)="submit()" novalidate class="flex flex-col gap-4">
        <mat-form-field>
          <mat-label>Username</mat-label>
          <input matInput formControlName="username" autocomplete="username" required />
          @if (form.controls.username.hasError('required')) {
            <mat-error>Enter your username.</mat-error>
          }
        </mat-form-field>

        <mat-form-field>
          <mat-label>Password</mat-label>
          <input
            matInput
            formControlName="password"
            [type]="showPassword() ? 'text' : 'password'"
            autocomplete="current-password"
            required
          />
          <button
            mat-icon-button
            matSuffix
            type="button"
            (click)="showPassword.set(!showPassword())"
            [attr.aria-label]="showPassword() ? 'Hide password' : 'Show password'"
            [attr.aria-pressed]="showPassword()"
          >
            <mat-icon>{{ showPassword() ? 'visibility_off' : 'visibility' }}</mat-icon>
          </button>
          @if (form.controls.password.hasError('required')) {
            <mat-error>Enter your password.</mat-error>
          }
        </mat-form-field>

        <button mat-flat-button type="submit" class="mt-2 h-11" [disabled]="busy()">
          @if (busy()) {
            <mat-progress-spinner mode="indeterminate" diameter="18" class="mr-2 inline-block" />
            Signing in…
          } @else {
            Sign in
          }
        </button>
      </form>

      <p class="mt-8 text-xs text-slate-400">
        Credentials are checked by the API gateway. The session ends after 30 minutes of inactivity.
      </p>
    </main>
  `,
  styles: `
    :host {
      display: grid;
      min-height: 100%;
      place-items: center;
      padding: 1.5rem;
      background:
        radial-gradient(circle at 15% 15%, rgb(67 56 202 / 0.12), transparent 45%),
        radial-gradient(circle at 85% 85%, rgb(124 58 237 / 0.1), transparent 45%), #f8fafc;
    }
    .login-card {
      width: 100%;
      max-width: 26rem;
      padding: 2.5rem 2rem;
      border: 1px solid rgb(226 232 240);
      border-radius: 1rem;
      background: #fff;
      box-shadow: 0 20px 45px -20px rgb(15 23 42 / 0.25);
    }
    .login-mark {
      display: grid;
      width: 2.5rem;
      height: 2.5rem;
      place-items: center;
      border-radius: 0.75rem;
      background: linear-gradient(135deg, #4338ca, #7c3aed);
      color: #fff;
    }
  `,
})
export class LoginPage {
  private readonly auth = inject(AuthService);
  private readonly router = inject(Router);

  /** Page to open after signing in (set by the guard, `?returnUrl=`). */
  readonly returnUrl = input<string>();

  protected readonly form = inject(NonNullableFormBuilder).group({
    username: ['', Validators.required],
    password: ['', Validators.required],
  });
  protected readonly busy = signal(false);
  protected readonly error = signal<string | null>(null);
  protected readonly showPassword = signal(false);

  protected submit(): void {
    if (this.form.invalid) {
      this.form.markAllAsTouched();
      return;
    }
    const { username, password } = this.form.getRawValue();
    this.busy.set(true);
    this.error.set(null);
    this.auth.login(username.trim(), password).subscribe({
      next: () => void this.router.navigateByUrl(this.safeReturnUrl()),
      error: (error: unknown) => {
        this.busy.set(false);
        this.form.controls.password.reset();
        this.error.set(
          error instanceof ApiError && error.status === 401
            ? error.detail
            : `Sign-in failed. ${error instanceof ApiError ? error.detail : ''}`.trim(),
        );
      },
    });
  }

  /** Only same-app paths: never navigate to a URL given by someone else's link. */
  private safeReturnUrl(): string {
    const url = this.returnUrl();
    return url && url.startsWith('/') && !url.startsWith('//') && !url.startsWith('/login')
      ? url
      : '/dashboard';
  }
}
