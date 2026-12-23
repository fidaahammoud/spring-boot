// Reusable "Are you sure?" pop-up (ConfirmDialog) and ConfirmService to open it.

import { ChangeDetectionStrategy, Component, Injectable, inject } from '@angular/core';
import { MatButton } from '@angular/material/button';
import { MAT_DIALOG_DATA, MatDialog, MatDialogModule } from '@angular/material/dialog';
import { MatIcon } from '@angular/material/icon';
import { Observable, map } from 'rxjs';

export interface ConfirmOptions {
  title: string;
  message: string;
  /** Extra emphasised line, e.g. the amount of a withdrawal. */
  highlight?: string;
  confirmLabel?: string;
  cancelLabel?: string;
  /** Red confirm button for destructive or financial actions. */
  danger?: boolean;
  icon?: string;
}

@Component({
  selector: 'app-confirm-dialog',
  imports: [MatDialogModule, MatButton, MatIcon],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <h2 mat-dialog-title class="!flex items-center gap-2">
      <mat-icon [class]="data.danger ? 'text-rose-600' : 'text-indigo-600'" aria-hidden="true">
        {{ data.icon ?? (data.danger ? 'warning' : 'help_outline') }}
      </mat-icon>
      {{ data.title }}
    </h2>
    <mat-dialog-content>
      <p class="text-slate-600">{{ data.message }}</p>
      @if (data.highlight) {
        <p
          class="mt-3 rounded-lg bg-slate-50 px-4 py-3 text-lg font-semibold tabular-nums text-slate-900"
        >
          {{ data.highlight }}
        </p>
      }
    </mat-dialog-content>
    <mat-dialog-actions align="end">
      <button mat-button type="button" [mat-dialog-close]="false">
        {{ data.cancelLabel ?? 'Cancel' }}
      </button>
      <button
        mat-flat-button
        type="button"
        cdkFocusInitial
        [class.danger-button]="data.danger"
        [mat-dialog-close]="true"
      >
        {{ data.confirmLabel ?? 'Confirm' }}
      </button>
    </mat-dialog-actions>
  `,
})
export class ConfirmDialog {
  protected readonly data = inject<ConfirmOptions>(MAT_DIALOG_DATA);
}

/** Opens {@link ConfirmDialog}; emits true only when the user confirms. */
@Injectable({ providedIn: 'root' })
export class ConfirmService {
  private readonly dialog = inject(MatDialog);

  confirm(options: ConfirmOptions): Observable<boolean> {
    return this.dialog
      .open<ConfirmDialog, ConfirmOptions, boolean>(ConfirmDialog, {
        data: options,
        width: '440px',
        maxWidth: '95vw',
        autoFocus: 'dialog',
        role: 'alertdialog',
      })
      .afterClosed()
      .pipe(map((result) => result === true));
  }
}
