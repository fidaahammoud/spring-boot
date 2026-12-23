// Money formatting: the | money pipe and formatMoney(), e.g. 50000 -> "$50,000".

import { Pipe, PipeTransform } from '@angular/core';
import { environment } from '../../../environments/environment';

const FORMAT = new Intl.NumberFormat(environment.locale, {
  style: 'currency',
  currency: environment.currencyCode,
  maximumFractionDigits: 0,
  minimumFractionDigits: 0,
});

/** Currency symbol used as form-field prefix, e.g. "$". */
export const CURRENCY_SYMBOL =
  FORMAT.formatToParts(0).find((part) => part.type === 'currency')?.value ?? '';

/** Formats an integer amount from the backend, e.g. 50000 -> "$50,000". */
export function formatMoney(value: number | null | undefined): string {
  return value === null || value === undefined || Number.isNaN(value) ? '—' : FORMAT.format(value);
}

@Pipe({ name: 'money' })
export class MoneyPipe implements PipeTransform {
  transform(value: number | null | undefined): string {
    return formatMoney(value);
  }
}
