// Customer detail page (/customers/:id): customer info, their accounts and orders; edit,
// add account, new order. Template: customer-detail-page.html.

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
import { MatTooltip } from '@angular/material/tooltip';
import { Router, RouterLink } from '@angular/router';
import { catchError, filter, map, of, switchMap, throwError } from 'rxjs';
import { CustomerApi } from '../../core/api/customer-api';
import { OrderApi } from '../../core/api/order-api';
import { ApiError } from '../../core/http/api-error';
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
import { MoneyPipe } from '../../shared/pipes/money.pipe';
import { initials } from '../../shared/utils/text';
import { AccountFormDialog, AccountFormData } from '../accounts/account-form-dialog';
import { CustomerFormDialog } from './customer-form-dialog';
import { IfAdmin } from '../../core/auth/if-admin.directive';

/** Type part of the order discount, as applied by order-service's DiscountPolicy. */
const TYPE_DISCOUNT: Record<string, number> = { NEW: 0, REGULAR: 5, VIP: 10 };

interface CustomerView {
  customer: Customer;
  accounts: Account[] | null;
  accountsError: ApiError | null;
}

@Component({
  selector: 'app-customer-detail-page',
  imports: [
    IfAdmin,
    RouterLink,
    MatButton,
    MatIcon,
    MatTooltip,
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
  templateUrl: './customer-detail-page.html',
})
export class CustomerDetailPage {
  private readonly customerApi = inject(CustomerApi);
  private readonly orderApi = inject(OrderApi);
  private readonly dialog = inject(MatDialog);
  private readonly confirm = inject(ConfirmService);
  private readonly notify = inject(NotificationService);
  private readonly router = inject(Router);

  /** Route parameter (withComponentInputBinding). */
  readonly id = input.required({ transform: numberAttribute });

  protected readonly initials = initials;
  protected readonly busy = signal(false);

  /**
   * GET /customer/withAccounts/{id}: customer-service joins the accounts from account-service.
   * If account-service is down (503) the customer is still shown, without accounts.
   */
  protected readonly view = rxResource<CustomerView, number>({
    params: () => this.id(),
    stream: ({ params: id }) =>
      this.customerApi.getWithAccounts(id).pipe(
        map((customer) => ({ customer, accounts: customer.accounts ?? [], accountsError: null })),
        catchError((error: unknown) => {
          const apiError = ApiError.from(error);
          if (!apiError.isUnavailable) return throwError(() => apiError);
          return this.customerApi
            .get(id)
            .pipe(map((customer) => ({ customer, accounts: null, accountsError: apiError })));
        }),
      ),
  });

  /** The customer's orders, newest first (GET /order/ filtered here: no per-customer endpoint). */
  protected readonly orders = rxResource({
    params: () => this.id(),
    stream: ({ params: id }) =>
      this.orderApi.list().pipe(map((orders) => orders.filter((order) => order.customerId === id))),
  });

  protected readonly totalBalance = computed(() => {
    const accounts = this.view.hasValue() ? this.view.value().accounts : null;
    return accounts ? accounts.reduce((sum, account) => sum + account.balance, 0) : null;
  });

  protected readonly typeDiscount = computed(() =>
    this.view.hasValue() ? (TYPE_DISCOUNT[this.view.value().customer.type] ?? 0) : 0,
  );

  protected readonly completedOrders = computed(() =>
    this.orders.hasValue()
      ? this.orders.value().filter((order) => order.status === 'DONE').length
      : null,
  );

  protected readonly spent = computed(() =>
    this.orders.hasValue()
      ? this.orders
          .value()
          .filter((order) => order.status === 'DONE')
          .reduce((sum, order) => sum + order.price, 0)
      : null,
  );

  protected edit(customer: Customer): void {
    this.dialog
      .open(CustomerFormDialog, { width: '480px', maxWidth: '95vw', data: customer })
      .afterClosed()
      .pipe(filter((saved): saved is Customer => !!saved))
      .subscribe((saved) => {
        this.notify.success(`Customer “${saved.name}” updated`);
        this.view.reload();
      });
  }

  protected addAccount(customer: Customer): void {
    const data: AccountFormData = { customerId: customer.id };
    this.dialog
      .open(AccountFormDialog, { width: '480px', maxWidth: '95vw', data })
      .afterClosed()
      .pipe(filter((saved): saved is Account => !!saved))
      .subscribe((saved) => {
        this.notify.success(`Account ${saved.number} opened`);
        this.view.reload();
      });
  }

  protected remove(view: CustomerView): void {
    const { customer, accounts } = view;
    if (accounts && accounts.length > 0) {
      this.notify.info(
        `${customer.name} still has ${accounts.length} account(s). Delete the accounts first.`,
      );
      return;
    }
    this.confirm
      .confirm({
        title: 'Delete customer?',
        message: `“${customer.name}” will be permanently deleted. Their past orders stay in the order history.`,
        confirmLabel: 'Delete',
        danger: true,
      })
      .pipe(
        filter(Boolean),
        switchMap(() => {
          this.busy.set(true);
          return this.customerApi.delete(customer.id).pipe(map(() => true));
        }),
        catchError((error: unknown) => {
          this.busy.set(false);
          const apiError = ApiError.from(error);
          this.notify.error(apiError, apiError.isConflict ? 'Deletion refused.' : undefined);
          if (apiError.isConflict) this.view.reload();
          return of(false);
        }),
      )
      .subscribe((deleted) => {
        if (!deleted) return;
        this.busy.set(false);
        this.notify.success(`Customer “${customer.name}” deleted`);
        this.router.navigate(['/customers']);
      });
  }
}
