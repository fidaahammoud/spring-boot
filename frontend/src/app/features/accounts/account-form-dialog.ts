// Pop-up form to create or edit an account (number, owner customer, balance).

import { ChangeDetectionStrategy, Component, inject, signal } from '@angular/core';
import { rxResource } from '@angular/core/rxjs-interop';
import { NonNullableFormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { MatButton } from '@angular/material/button';
import { MAT_DIALOG_DATA, MatDialogModule, MatDialogRef } from '@angular/material/dialog';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInput } from '@angular/material/input';
import { MatProgressBar } from '@angular/material/progress-bar';
import { MatOption, MatSelect } from '@angular/material/select';
import { Observable } from 'rxjs';
import { AccountApi } from '../../core/api/account-api';
import { CustomerApi } from '../../core/api/customer-api';
import { ApiError } from '../../core/http/api-error';
import { Account } from '../../core/models/account';
import { controlError } from '../../shared/components/form-errors';
import { CURRENCY_SYMBOL } from '../../shared/pipes/money.pipe';
import { MAX_INT, applyServerErrors, integer, notBlank } from '../../shared/utils/validators';

export interface AccountFormData {
  /** Edit this account. */
  account?: Account;
  /** New account: owner chosen in advance (customer page). */
  customerId?: number;
}

/**
 * Opens (POST) or updates (PUT) an account. account-service does not check that the customer
 * exists, so the owner is picked from the real customer list instead of typed in.
 */
@Component({
  selector: 'app-account-form-dialog',
  imports: [
    ReactiveFormsModule,
    MatDialogModule,
    MatFormFieldModule,
    MatInput,
    MatSelect,
    MatOption,
    MatButton,
    MatProgressBar,
  ],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    @if (saving() || customers.isLoading()) {
      <mat-progress-bar mode="indeterminate" class="!absolute left-0 top-0" />
    }
    <h2 mat-dialog-title>{{ account ? 'Edit account ' + account.number : 'Open account' }}</h2>
    <form [formGroup]="form" (ngSubmit)="save()" novalidate>
      <mat-dialog-content class="!flex flex-col gap-4 !pt-2">
        <mat-form-field>
          <mat-label>Account number</mat-label>
          <input
            matInput
            formControlName="number"
            maxlength="255"
            autocomplete="off"
            cdkFocusInitial
          />
          <mat-hint>Must be unique</mat-hint>
          @if (form.controls.number.invalid) {
            <mat-error>{{ error('number', 'Account number') }}</mat-error>
          }
        </mat-form-field>
        <mat-form-field>
          <mat-label>{{ account ? 'Balance' : 'Opening balance' }}</mat-label>
          <span matTextPrefix>{{ currency }}&nbsp;</span>
          <input
            matInput
            type="number"
            inputmode="numeric"
            min="0"
            step="1"
            formControlName="balance"
          />
          @if (account) {
            <mat-hint>Back-office correction: replaces the stored balance</mat-hint>
          }
          @if (form.controls.balance.invalid) {
            <mat-error>{{ error('balance', 'Balance') }}</mat-error>
          }
        </mat-form-field>
        <mat-form-field>
          <mat-label>Owner</mat-label>
          <mat-select formControlName="customerId">
            @if (customers.hasValue()) {
              @for (customer of customers.value(); track customer.id) {
                <mat-option [value]="customer.id"
                  >{{ customer.name }} (#{{ customer.id }})</mat-option
                >
              }
            }
          </mat-select>
          @if (customers.error()) {
            <mat-hint class="!text-rose-600">Customers could not be loaded</mat-hint>
          }
          @if (form.controls.customerId.invalid) {
            <mat-error>{{ error('customerId', 'Owner') }}</mat-error>
          }
        </mat-form-field>
        @if (formError()) {
          <p class="notice badge-danger" role="alert">{{ formError() }}</p>
        }
      </mat-dialog-content>
      <mat-dialog-actions align="end">
        <button mat-button type="button" mat-dialog-close [disabled]="saving()">Cancel</button>
        <button mat-flat-button type="submit" [disabled]="saving()">
          {{ account ? 'Save changes' : 'Open account' }}
        </button>
      </mat-dialog-actions>
    </form>
  `,
})
export class AccountFormDialog {
  private readonly api = inject(AccountApi);
  private readonly customerApi = inject(CustomerApi);
  private readonly dialogRef = inject<MatDialogRef<AccountFormDialog, Account>>(MatDialogRef);
  private readonly data = inject<AccountFormData | null>(MAT_DIALOG_DATA, { optional: true }) ?? {};
  protected readonly account = this.data.account;

  protected readonly currency = CURRENCY_SYMBOL;
  protected readonly saving = signal(false);
  protected readonly formError = signal<string | null>(null);
  protected readonly customers = rxResource({ stream: () => this.customerApi.list() });

  protected readonly form = inject(NonNullableFormBuilder).group({
    number: [
      this.account?.number ?? '',
      [Validators.required, Validators.maxLength(255), notBlank],
    ],
    balance: [
      this.account?.balance ?? 0,
      [Validators.required, Validators.min(0), Validators.max(MAX_INT), integer],
    ],
    customerId: [
      (this.account?.customerId ?? this.data.customerId ?? null) as number | null,
      Validators.required,
    ],
  });

  protected error(name: 'number' | 'balance' | 'customerId', label: string): string {
    return controlError(this.form.controls[name], label);
  }

  protected save(): void {
    if (this.form.invalid || this.saving()) {
      this.form.markAllAsTouched();
      return;
    }
    const raw = this.form.getRawValue();
    const payload = {
      number: raw.number.trim(),
      balance: Number(raw.balance),
      customerId: raw.customerId as number,
    };
    const request: Observable<Account> = this.account
      ? this.api.update({ ...payload, id: this.account.id })
      : this.api.create(payload);
    this.saving.set(true);
    this.formError.set(null);
    request.subscribe({
      next: (saved) => this.dialogRef.close(saved),
      error: (error: unknown) => {
        this.saving.set(false);
        const apiError = ApiError.from(error);
        if (apiError.isConflict && /number/i.test(apiError.detail)) {
          this.form.controls.number.setErrors({ server: apiError.detail });
          return;
        }
        if (!applyServerErrors(this.form, error)) this.formError.set(apiError.summary);
      },
    });
  }
}
