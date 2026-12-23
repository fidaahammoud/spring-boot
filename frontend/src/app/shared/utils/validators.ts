// Form validators that mirror the backend rules (whole numbers, not blank) and a helper that
// puts the server's field errors on the form.

import { AbstractControl, ValidationErrors, ValidatorFn } from '@angular/forms';
import { ApiError } from '../../core/http/api-error';
import { FormGroup } from '@angular/forms';

/** The backend stores amounts as Java `int`: whole numbers only. */
export const integer: ValidatorFn = (control: AbstractControl): ValidationErrors | null => {
  const value = control.value;
  if (value === null || value === undefined || value === '') return null;
  return Number.isInteger(Number(value)) ? null : { integer: true };
};

/** Mirrors `@NotBlank`: a value made only of spaces is refused by the backend. */
export const notBlank: ValidatorFn = (control: AbstractControl): ValidationErrors | null =>
  typeof control.value === 'string' && control.value.length > 0 && control.value.trim().length === 0
    ? { whitespace: true }
    : null;

/** Largest value of a Java `int`. */
export const MAX_INT = 2_147_483_647;

/** Puts the backend's field errors (400 `errors`) on the matching form controls. Returns true if any matched. */
export function applyServerErrors(form: FormGroup, error: unknown): boolean {
  const apiError = ApiError.from(error);
  let matched = false;
  for (const [field, message] of Object.entries(apiError.fieldErrors)) {
    const control = form.get(field);
    if (control) {
      control.setErrors({ ...(control.errors ?? {}), server: message });
      control.markAsTouched();
      matched = true;
    }
  }
  return matched;
}
