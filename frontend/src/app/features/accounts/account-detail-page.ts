// Account detail page (/accounts/:id): balance, owner, orders paid with it; withdraw, edit,
// delete. Template: account-detail-page.html.

import {
  ChangeDetectionStrategy,
  Component,
  computed,
  inject,
  input,
  numberAttribute,
  signal,
} from '@angular/core';
import { rxResource } from '@angular/core/rxjs-interop';
import { MatButton } from '@angular/material/button';
import { MatDialog } from '@angular/material/dialog';
import { MatIcon } from '@angular/material/icon';
import { MatProgressBar } from '@angular/material/progress-bar';
import { Router, RouterLink } from '@angular/router';
import { catchError, filter, map, of, switchMap } from 'rxjs';
import { AccountApi } from '../../core/api/account-api';
import { CustomerApi } from '../../core/api/customer-api';
import { OrderApi } from '../../core/api/order-api';
import { Account } from '../../core/models/account';
import { Customer } from '../../core/models/customer';
import { NotificationService } from '../../core/notify/notification.service';
import { ConfirmService } from '../../shared/components/confirm-dialog';
import { CustomerTypeBadge } from '../../shared/components/customer-type-badge';
import { EmptyState } from '../../shared/components/empty-state';
import { ErrorState } from '../../shared/components/error-state';
import { OrderStatusBadge } from '../../shared/components/order-status-badge';
import { PageHeader } from '../../shared/components/page-header';
import { Skeleton } from '../../shared/components/skeleton';
import { MoneyPipe, formatMoney } from '../../shared/pipes/money.pipe';
import { AccountFormData, AccountFormDialog } from './account-form-dialog';
import { WithdrawDialog } from './withdraw-dialog';
import { IfAdmin } from '../../core/auth/if-admin.directive';

@Component({
  selector: 'app-account-detail-page',
  imports: [
    IfAdmin,
    RouterLink,
    MatButton,
    MatIcon,
    MatProgressBar,
    PageHeader,
    CustomerTypeBadge,
    OrderStatusBadge,
    EmptyState,
    ErrorState,
    Skeleton,
    MoneyPipe,
  ],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './account-detail-page.html',
})
export class AccountDetailPage {
  private readonly accountApi = inject(AccountApi);
  private readonly customerApi = inject(CustomerApi);
  private readonly orderApi = inject(OrderApi);
  private readonly dialog = inject(MatDialog);
  private readonly confirm = inject(ConfirmService);
  private readonly notify = inject(NotificationService);
  private readonly router = inject(Router);

  readonly id = input.required({ transform: numberAttribute });
  protected readonly busy = signal(false);

  protected readonly account = rxResource({
    params: () => this.id(),
    stream: ({ params: id }) => this.accountApi.get(id),
  });

  /** The owner; null when customer-service cannot provide it (the account is still shown). */
  protected readonly owner = rxResource<Customer | null, number | undefined>({
    params: () => (this.account.hasValue() ? this.account.value().customerId : undefined),
    stream: ({ params: customerId }) =>
      customerId === undefined
        ? of(null)
        : this.customerApi.get(customerId).pipe(catchError(() => of(null))),
  });

  /** Orders this account paid or is designated to pay. */
  protected readonly orders = rxResource({
    params: () => this.id(),
    stream: ({ params: id }) =>
      this.orderApi.list().pipe(map((orders) => orders.filter((o) => o.accountId === id))),
  });

  protected readonly paidTotal = computed(() =>
    this.orders.hasValue()
      ? this.orders
          .value()
          .filter((order) => order.status === 'DONE')
          .reduce((sum, order) => sum + order.price, 0)
      : null,
  );

  protected readonly pendingTotal = computed(() =>
    this.orders.hasValue()
      ? this.orders
          .value()
          .filter((order) => order.status === 'ACCEPTED')
          .reduce((sum, order) => sum + order.price, 0)
      : null,
  );

  protected withdraw(account: Account): void {
    this.dialog
      .open(WithdrawDialog, { width: '460px', maxWidth: '95vw', data: account })
      .afterClosed()
      .pipe(filter((updated): updated is Account => !!updated))
      .subscribe((updated) => {
        this.notify.success(`Withdrawal done. New balance: ${formatMoney(updated.balance)}`);
        // Re-read from the server rather than trusting the dialog's copy.
        this.account.reload();
      });
  }

  protected edit(account: Account): void {
    const data: AccountFormData = { account };
    this.dialog
      .open(AccountFormDialog, { width: '480px', maxWidth: '95vw', data })
      .afterClosed()
      .pipe(filter((saved): saved is Account => !!saved))
      .subscribe((saved) => {
        this.notify.success(`Account ${saved.number} updated`);
        this.account.reload();
      });
  }

  protected remove(account: Account): void {
    this.confirm
      .confirm({
        title: 'Delete account?',
        message: `Account ${account.number} and its balance of ${formatMoney(account.balance)} will be deleted. Orders waiting for payment on this account can then no longer be paid.`,
        confirmLabel: 'Delete',
        danger: true,
      })
      .pipe(
        filter(Boolean),
        switchMap(() => {
          this.busy.set(true);
          return this.accountApi.delete(account.id);
        }),
      )
      .subscribe({
        next: () => {
          this.notify.success(`Account ${account.number} deleted`);
          this.router.navigate(['/accounts']);
        },
        error: (error: unknown) => {
          this.busy.set(false);
          this.notify.error(error);
        },
      });
  }
}
