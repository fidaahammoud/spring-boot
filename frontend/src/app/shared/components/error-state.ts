// Reusable component <app-error-state>: shows why data could not load, with a Retry button.

import { ChangeDetectionStrategy, Component, computed, input, output } from '@angular/core';
import { MatButton } from '@angular/material/button';
import { MatIcon } from '@angular/material/icon';
import { ApiError } from '../../core/http/api-error';

/** Explains why data could not be loaded and offers a retry. */
@Component({
  selector: 'app-error-state',
  imports: [MatButton, MatIcon],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="flex flex-col items-center justify-center px-6 py-12 text-center" role="alert">
      <div
        class="mb-4 flex h-12 w-12 items-center justify-center rounded-full bg-rose-50 text-rose-600"
      >
        <mat-icon aria-hidden="true">{{
          apiError().isUnavailable ? 'cloud_off' : 'error_outline'
        }}</mat-icon>
      </div>
      <h2 class="text-base font-semibold text-slate-900">{{ apiError().title }}</h2>
      <p class="mt-1 max-w-md text-sm text-slate-500">{{ apiError().detail }}</p>
      @if (retryable()) {
        <button mat-stroked-button class="mt-4" type="button" (click)="retry.emit()">
          <mat-icon>refresh</mat-icon> Try again
        </button>
      }
    </div>
  `,
})
export class ErrorState {
  readonly error = input.required<unknown>();
  readonly retryable = input(true);
  readonly retry = output<void>();
  protected readonly apiError = computed(() => ApiError.from(this.error()));
}
