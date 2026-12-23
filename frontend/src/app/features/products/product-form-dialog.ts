// Pop-up form to create or edit a product (name, price).

import { ChangeDetectionStrategy, Component, inject, signal } from '@angular/core';
import { NonNullableFormBuilder, ReactiveFormsModule, Validators } from '@angular/forms';
import { MatButton } from '@angular/material/button';
import { MAT_DIALOG_DATA, MatDialogModule, MatDialogRef } from '@angular/material/dialog';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatInput } from '@angular/material/input';
import { MatProgressBar } from '@angular/material/progress-bar';
import { Observable } from 'rxjs';
import { ProductApi } from '../../core/api/product-api';
import { ApiError } from '../../core/http/api-error';
import { Product } from '../../core/models/product';
import { controlError } from '../../shared/components/form-errors';
import { CURRENCY_SYMBOL } from '../../shared/pipes/money.pipe';
import { MAX_INT, applyServerErrors, integer, notBlank } from '../../shared/utils/validators';

/** Create (no data) or edit (a product). Mirrors product-service validation: name 1-255, price >= 0, integer. */
@Component({
  selector: 'app-product-form-dialog',
  imports: [
    ReactiveFormsModule,
    MatDialogModule,
    MatFormFieldModule,
    MatInput,
    MatButton,
    MatProgressBar,
  ],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    @if (saving()) {
      <mat-progress-bar mode="indeterminate" class="!absolute left-0 top-0" />
    }
    <h2 mat-dialog-title>{{ product ? 'Edit product' : 'New product' }}</h2>
    <form [formGroup]="form" (ngSubmit)="save()" novalidate>
      <mat-dialog-content class="!flex flex-col gap-4 !pt-2">
        <mat-form-field>
          <mat-label>Name</mat-label>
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
          <mat-label>Price</mat-label>
          <span matTextPrefix>{{ currency }}&nbsp;</span>
          <input
            matInput
            type="number"
            inputmode="numeric"
            min="0"
            step="1"
            formControlName="price"
          />
          @if (product) {
            <mat-hint
              >Applies to new orders only: existing orders keep the price they were
              charged</mat-hint
            >
          }
          @if (form.controls.price.invalid) {
            <mat-error>{{ error('price', 'Price') }}</mat-error>
          }
        </mat-form-field>
        @if (formError()) {
          <p class="notice badge-danger" role="alert">{{ formError() }}</p>
        }
      </mat-dialog-content>
      <mat-dialog-actions align="end">
        <button mat-button type="button" mat-dialog-close [disabled]="saving()">Cancel</button>
        <button mat-flat-button type="submit" [disabled]="saving()">
          {{ product ? 'Save changes' : 'Create product' }}
        </button>
      </mat-dialog-actions>
    </form>
  `,
})
export class ProductFormDialog {
  private readonly api = inject(ProductApi);
  private readonly dialogRef = inject<MatDialogRef<ProductFormDialog, Product>>(MatDialogRef);
  protected readonly product = inject<Product | null>(MAT_DIALOG_DATA, { optional: true });
  protected readonly currency = CURRENCY_SYMBOL;

  protected readonly saving = signal(false);
  protected readonly formError = signal<string | null>(null);

  protected readonly form = inject(NonNullableFormBuilder).group({
    name: [this.product?.name ?? '', [Validators.required, Validators.maxLength(255), notBlank]],
    price: [
      (this.product?.price ?? null) as number | null,
      [Validators.required, Validators.min(0), Validators.max(MAX_INT), integer],
    ],
  });

  protected error(name: 'name' | 'price', label: string): string {
    return controlError(this.form.controls[name], label);
  }

  protected save(): void {
    if (this.form.invalid || this.saving()) {
      this.form.markAllAsTouched();
      return;
    }
    const raw = this.form.getRawValue();
    const payload = { name: raw.name.trim(), price: Number(raw.price) };
    const request: Observable<Product> = this.product
      ? this.api.update({ ...payload, id: this.product.id })
      : this.api.create(payload);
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
