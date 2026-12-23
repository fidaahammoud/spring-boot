// Accept (= pay) an order: asks for confirmation, calls PUT /order/{id}, shows the result.
// Used by the order list and detail pages.

import { Injectable, inject } from '@angular/core';
import { Observable, catchError, map, of, switchMap } from 'rxjs';
import { OrderApi } from '../../core/api/order-api';
import { ApiError } from '../../core/http/api-error';
import { Order } from '../../core/models/order';
import { NotificationService } from '../../core/notify/notification.service';
import { ConfirmService } from '../../shared/components/confirm-dialog';
import { formatMoney } from '../../shared/pipes/money.pipe';

export type AcceptOutcome =
  { kind: 'cancelled' } | { kind: 'accepted'; order: Order } | { kind: 'failed'; error: ApiError };

/**
 * Accept (= pay) an order: confirmation, `PUT /order/{id}`, toast. The server is the only judge:
 * the button is offered for ACCEPTED orders only, and any refusal (already paid, not enough
 * funds, account-service down...) is shown as returned. Completes after one emission.
 */
@Injectable({ providedIn: 'root' })
export class OrderAcceptService {
  private readonly api = inject(OrderApi);
  private readonly confirm = inject(ConfirmService);
  private readonly notify = inject(NotificationService);

  accept(order: Order, accountLabel: string): Observable<AcceptOutcome> {
    return this.confirm
      .confirm({
        title: `Accept order #${order.id}?`,
        message: `The price will be withdrawn from ${accountLabel} and the order completed. This cannot be undone.`,
        highlight: formatMoney(order.price),
        confirmLabel: 'Accept and pay',
        icon: 'payments',
      })
      .pipe(
        switchMap((confirmed): Observable<AcceptOutcome> => {
          if (!confirmed) return of({ kind: 'cancelled' });
          return this.api.accept(order.id).pipe(
            map((accepted): AcceptOutcome => {
              this.notify.success(`Order #${accepted.id} paid and completed`);
              return { kind: 'accepted', order: accepted };
            }),
            catchError((error: unknown) => {
              const apiError = ApiError.from(error);
              this.notify.error(apiError, 'Payment not completed.');
              return of<AcceptOutcome>({ kind: 'failed', error: apiError });
            }),
          );
        }),
      );
  }
}
