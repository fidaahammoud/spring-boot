// Shows toast messages (success / error / info) at the bottom of the screen.

import { Injectable, inject } from '@angular/core';
import { MatSnackBar } from '@angular/material/snack-bar';
import { ApiError } from '../http/api-error';

/** Toast notifications (Material snack bar), styled per kind in styles.scss. */
@Injectable({ providedIn: 'root' })
export class NotificationService {
  private readonly snackBar = inject(MatSnackBar);

  success(message: string): void {
    this.open(message, 'toast-success', 4000);
  }

  info(message: string): void {
    this.open(message, 'toast-info', 4000);
  }

  /** Shows the readable message of any API failure. */
  error(error: unknown, prefix?: string): void {
    const apiError = ApiError.from(error);
    const text = prefix ? `${prefix} ${apiError.summary}` : apiError.summary;
    this.open(text, 'toast-error', 8000);
  }

  private open(message: string, panelClass: string, duration: number): void {
    this.snackBar.open(message, 'Dismiss', {
      duration,
      panelClass,
      horizontalPosition: 'end',
      verticalPosition: 'bottom',
      politeness: panelClass === 'toast-error' ? 'assertive' : 'polite',
    });
  }
}
