// Helper: returns the validation message to show under a form field.

import { AbstractControl } from '@angular/forms';

/** First validation message of a control, for `<mat-error>`. */
export function controlError(control: AbstractControl, label: string): string {
  const errors = control.errors;
  if (!errors) return '';
  if (errors['required']) return `${label} is required`;
  if (errors['maxlength'])
    return `${label} must be at most ${errors['maxlength'].requiredLength} characters`;
  if (errors['min']) return `${label} must be at least ${errors['min'].min}`;
  if (errors['max']) return `${label} must be at most ${errors['max'].max}`;
  if (errors['integer']) return `${label} must be a whole number`;
  if (errors['whitespace']) return `${label} must not be blank`;
  if (errors['server']) return String(errors['server']);
  return `${label} is invalid`;
}
