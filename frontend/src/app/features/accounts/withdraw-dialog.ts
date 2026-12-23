// Pop-up to withdraw money from an account (amount checked against the balance, then confirmed).

import { ChangeDetectionStrategy, Component, computed, inject, signal } from '@angular/core';
import { toSignal } from '@angular/core/rxjs-interop';
import { FormControl, ReactiveFormsModule, Validators } from '@angular/forms';
import { MatButton } from '@angular/material/button';
import { MAT_DIALOG_DATA, MatDialogModule, MatDialogRef } from '@angular/material/dialog';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatIcon } from '@angular/material/icon';
import { MatInput } from '@angular/material/input';
import { MatProgressBar } from '@angular/material/progress-bar';
import { filter, startWith, switchMap, tap } from 'rxjs';
import { AccountApi } from '../../core/api/account-api';
import { ApiError } from '../../core/http/api-error';
import { Account } from '../../core/models/account';
import { ConfirmService } from '../../shared/components/confirm-dialog';
import { controlError } from '../../shared/components/form-errors';
import { CURRENCY_SYMBOL, MoneyPipe, formatMoney } from '../../shared/pipes/money.pipe';
import { integer } from '../../shared/utils/validators';

/**
 * Withdrawal: a positive whole amount, never more than the displayed balance, confirmed before
 * PUT /account/withdraw/{id}/{amount}. account-service re-checks both rules (400 / 409).
 * Closes with the updated account.
 */
@Component({
  selector: 'app-withdraw-dialog',
  imports: [
    ReactiveFormsModule,
    MatDialogModule,
    MatFormFieldModule,
    MatInput,
    MatButton,
    MatIcon,
    MatProgressBar,
    MoneyPipe,
  ],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    @if (saving()) {
      <mat-progress-bar mode="indeterminate" class="!absolute left-0 top-0" />
    }
    <h2 mat-dialog-title>Withdraw money</h2>
    <form (submit)="$event.preventDefault(); submit()" novalidate>
      <mat-dialog-content class="!flex flex-col gap-4 !pt-2">
        <div class="flex items-center justify-between rounded-lg bg-slate-50 px-4 py-3">
          <div>
            <p class="text-xs font-medium uppercase tracking-wide text-slate-500">
              Available balance
            </p>
            <p
              class="text-xl font-semibold tabular-nums text-slate-900"
              data-testid="available-balance"
            >
              {{ account.balance | money }}
            </p>
          </div>
          <div class="text-right text-sm text-slate-500">
            <p>{{ account.number }}</p>
            <p>Account #{{ account.id }}</p>
          </div>
        </div>
        <mat-form-field>
          <mat-label>Amount</mat-label>
          <span matTextPrefix>{{ currency }}&nbsp;</span>
          <input
            matInput
            type="number"
            inputmode="numeric"
            min="1"
            step="1"
            [max]="account.balance"
            [formControl]="amount"
            cdkFocusInitial
          />
          <mat-hint>Whole amount between 1 and {{ account.balance | money }}</mat-hint>
          @if (amount.invalid) {
            <mat-error>{{ amountError() }}</mat-error>
          }
        </mat-form-field>
        @if (amount.valid) {
          <p class="text-sm text-slate-600">
            Balance after withdrawal:
            <strong class="tabular-nums">{{ remaining() | money }}</strong>
          </p>
        }
        @if (formError()) {
          <p class="notice badge-danger" role="alert">
            <mat-icon aria-hidden="true">error_outline</mat-icon>{{ formError() }}
          </p>
        }
      </mat-dialog-content>
      <mat-dialog-actions align="end">
        <button mat-button type="button" mat-dialog-close [disabled]="saving()">Cancel</button>
        <button mat-flat-button type="submit" [disabled]="saving() || account.balance < 1">
          Withdraw
        </button>
      </mat-dialog-actions>
    </form>
  `,
})
export class WithdrawDialog {
  private readonly api = inject(AccountApi);
  private readonly confirm = inject(ConfirmService);
  private readonly dialogRef = inject<MatDialogRef<WithdrawDialog, Account>>(MatDialogRef);
  protected readonly account = inject<Account>(MAT_DIALOG_DATA);

  protected readonly currency = CURRENCY_SYMBOL;
  protected readonly saving = signal(false);
  protected readonly formError = signal<string | null>(null);

  protected readonly amount = new FormControl<number | null>(null, [
    Validators.required,
    Validators.min(1),
    Validators.max(this.account.balance),
    integer,
  ]);

  private readonly amountValue = toSignal(
    this.amount.valueChanges.pipe(startWith(this.amount.value)),
    {
      initialValue: null,
    },
  );
  protected readonly remaining = computed(
    () => this.account.balance - Number(this.amountValue() ?? 0),
  );

  protected amountError(): string {
    if (this.amount.hasError('max'))
      return `Not enough funds: the balance is ${formatMoney(this.account.balance)}`;
    return controlError(this.amount, 'Amount');
  }

  protected submit(): void {
    if (this.amount.invalid || this.saving()) {
      this.amount.markAsTouched();
      return;
    }
    const amount = Number(this.amount.value);
    this.formError.set(null);
    this.confirm
      .confirm({
        title: 'Confirm withdrawal',
        message: `Withdraw this amount from account ${this.account.number}? This cannot be undone.`,
        highlight: formatMoney(amount),
        confirmLabel: 'Withdraw',
        danger: true,
        icon: 'payments',
      })
      .pipe(
        filter(Boolean),
        tap(() => this.saving.set(true)),
        switchMap(() => this.api.withdraw(this.account.id, amount)),
      )
      .subscribe({
        next: (updated) => this.dialogRef.close(updated),
        error: (error: unknown) => {
          this.saving.set(false);
          const apiError = ApiError.from(error);
          this.formError.set(
            apiError.isConflict
              ? `Insufficient balance: the account no longer holds ${formatMoney(amount)}. Close and refresh to see the current balance.`
              : apiError.summary,
          );
        },
      });
  }
}
