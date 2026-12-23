// Pop-up form to create or edit a customer (name, type).

import { ChangeDetectionStrategy, Component, inject, signal } from '@angular/core';
import { NonNullableFormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { MatButton } from '@angular/material/button';
import { MAT_DIALOG_DATA, MatDialogModule, MatDialogRef } from '@angular/material/dialog';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInput } from '@angular/material/input';
import { MatProgressBar } from '@angular/material/progress-bar';
import { MatSelect, MatOption } from '@angular/material/select';
import { Observable } from 'rxjs';
import { CustomerApi } from '../../core/api/customer-api';
import { ApiError } from '../../core/http/api-error';
import { CUSTOMER_TYPES, Customer, CustomerType } from '../../core/models/customer';
import { controlError } from '../../shared/components/form-errors';
import { applyServerErrors, notBlank } from '../../shared/utils/validators';

/** Create (no data) or edit (a customer) dialog. Closes with the saved customer. */
@Component({
  selector: 'app-customer-form-dialog',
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
    @if (saving()) {
      <mat-progress-bar mode="indeterminate" class="!absolute left-0 top-0" />
    }
    <h2 mat-dialog-title>{{ customer ? 'Edit customer' : 'New customer' }}</h2>
    <form [formGroup]="form" (ngSubmit)="save()" novalidate>
      <mat-dialog-content class="!flex flex-col gap-4 !pt-2">
        <mat-form-field>
          <mat-label>Full name</mat-label>
          <input
            matInput
            formControlName="name"
            maxlength="255"
            autocomplete="off"
            cdkFocusInitial
          />
          @if (form.controls.name.invalid) {
            <mat-error>{{ error('name', 'Name') }}</mat-error>
          }
        </mat-form-field>
        <mat-form-field>
          <mat-label>Customer type</mat-label>
          <mat-select formControlName="type">
            @for (type of types; track type) {
              <mat-option [value]="type">{{ type }}</mat-option>
            }
          </mat-select>
          <mat-hint>Type discount on orders: NEW 0 %, REGULAR 5 %, VIP 10 %</mat-hint>
          @if (form.controls.type.invalid) {
            <mat-error>{{ error('type', 'Type') }}</mat-error>
          }
        </mat-form-field>
        @if (formError()) {
          <p class="notice badge-danger" role="alert">{{ formError() }}</p>
        }
      </mat-dialog-content>
      <mat-dialog-actions align="end">
        <button mat-button type="button" mat-dialog-close [disabled]="saving()">Cancel</button>
        <button mat-flat-button type="submit" [disabled]="saving()">
          {{ customer ? 'Save changes' : 'Create customer' }}
        </button>
      </mat-dialog-actions>
    </form>
  `,
})
export class CustomerFormDialog {
  private readonly api = inject(CustomerApi);
  private readonly dialogRef = inject<MatDialogRef<CustomerFormDialog, Customer>>(MatDialogRef);
  protected readonly customer = inject<Customer | null>(MAT_DIALOG_DATA, { optional: true });

  protected readonly types = CUSTOMER_TYPES;
  protected readonly saving = signal(false);
  protected readonly formError = signal<string | null>(null);

  protected readonly form = inject(NonNullableFormBuilder).group({
    name: [this.customer?.name ?? '', [Validators.required, Validators.maxLength(255), notBlank]],
    type: [this.customer?.type ?? ('NEW' as CustomerType), Validators.required],
  });

  protected error(name: 'name' | 'type', label: string): string {
    return controlError(this.form.controls[name], label);
  }

  protected save(): void {
    if (this.form.invalid || this.saving()) {
      this.form.markAllAsTouched();
      return;
    }
    const value = { name: this.form.getRawValue().name.trim(), type: this.form.getRawValue().type };
    const request: Observable<Customer> = this.customer
      ? this.api.update({ ...value, id: this.customer.id })
      : this.api.create(value);
    this.saving.set(true);
    this.formError.set(null);
    request.subscribe({
      next: (saved) => this.dialogRef.close(saved),
      error: (error: unknown) => {
        this.saving.set(false);
        if (!applyServerErrors(this.form, error)) this.formError.set(ApiError.from(error).summary);
      },
    });
  }
}
