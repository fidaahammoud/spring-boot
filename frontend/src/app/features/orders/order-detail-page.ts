// Order detail page (/orders/:id): status timeline, products, customer, paying account, price;
// accept (pay). Template: order-detail-page.html.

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
import { MatIcon } from '@angular/material/icon';
import { MatProgressBar } from '@angular/material/progress-bar';
import { RouterLink } from '@angular/router';
import { catchError, of } from 'rxjs';
import { AccountApi } from '../../core/api/account-api';
import { CustomerApi } from '../../core/api/customer-api';
import { OrderApi } from '../../core/api/order-api';
import { ProductApi } from '../../core/api/product-api';
import { Account } from '../../core/models/account';
import { Customer } from '../../core/models/customer';
import { OrderStatus } from '../../core/models/order';
import { Product } from '../../core/models/product';
import { CustomerTypeBadge } from '../../shared/components/customer-type-badge';
import { ErrorState } from '../../shared/components/error-state';
import { OrderStatusBadge } from '../../shared/components/order-status-badge';
import { PageHeader } from '../../shared/components/page-header';
import { Skeleton } from '../../shared/components/skeleton';
import { MoneyPipe } from '../../shared/pipes/money.pipe';
import { byId, toOrderLines } from '../../shared/utils/order-lines';
import { orderStatusPresentation } from '../../shared/utils/order-status';
import { OrderAcceptService } from './order-accept.service';
import { AuthService } from '../../core/auth/auth.service';

interface TimelineStep {
  label: string;
  state: 'done' | 'current' | 'upcoming' | 'failed';
}

@Component({
  selector: 'app-order-detail-page',
  imports: [
    RouterLink,
    MatButton,
    MatIcon,
    MatProgressBar,
    PageHeader,
    OrderStatusBadge,
    CustomerTypeBadge,
    ErrorState,
    Skeleton,
    MoneyPipe,
  ],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './order-detail-page.html',
  styleUrl: './order-detail-page.scss',
})
export class OrderDetailPage {
  /** Read-only users (role VIEWER) are not offered the payment or reorder actions. */
  protected readonly canWrite = inject(AuthService).isAdmin;
  private readonly orderApi = inject(OrderApi);
  private readonly customerApi = inject(CustomerApi);
  private readonly accountApi = inject(AccountApi);
  private readonly productApi = inject(ProductApi);
  private readonly acceptService = inject(OrderAcceptService);

  readonly id = input.required({ transform: numberAttribute });
  protected readonly accepting = signal(false);

  protected readonly order = rxResource({
    params: () => this.id(),
    stream: ({ params: id }) => this.orderApi.get(id),
  });

  /** Related data: each part is optional (a deleted customer/account/product must not hide the order). */
  protected readonly customer = rxResource<Customer | null, number | undefined>({
    params: () => (this.order.hasValue() ? this.order.value().customerId : undefined),
    stream: ({ params: id }) =>
      id === undefined ? of(null) : this.customerApi.get(id).pipe(catchError(() => of(null))),
  });

  protected readonly account = rxResource<Account | null, number | null | undefined>({
    params: () => (this.order.hasValue() ? this.order.value().accountId : undefined),
    stream: ({ params: id }) =>
      id == null ? of(null) : this.accountApi.get(id).pipe(catchError(() => of(null))),
  });

  protected readonly products = rxResource({
    stream: () => this.productApi.list().pipe(catchError(() => of<Product[] | null>(null))),
  });

  protected readonly lines = computed(() => {
    if (!this.order.hasValue()) return [];
    const products = this.products.hasValue() ? this.products.value() : null;
    return toOrderLines(this.order.value().productIds, byId(products ?? []));
  });

  /** Sum of the CURRENT catalog prices; undefined if a product is unknown (deleted) or not loaded. */
  protected readonly catalogTotal = computed(() => {
    const lines = this.lines();
    if (!lines.length || lines.some((line) => line.lineTotal === undefined)) return undefined;
    return lines.reduce((sum, line) => sum + (line.lineTotal ?? 0), 0);
  });

  /** Difference between catalog value and charged price: only meaningful if prices did not change since. */
  protected readonly discount = computed(() => {
    const total = this.catalogTotal();
    if (!this.order.hasValue() || total === undefined || total === 0) return undefined;
    const order = this.order.value();
    if (order.status === 'REJECTED' || order.price > total) return undefined;
    return {
      amount: total - order.price,
      percent: Math.round(((total - order.price) / total) * 100),
    };
  });

  protected readonly presentation = computed(() =>
    this.order.hasValue() ? orderStatusPresentation(this.order.value().status) : null,
  );

  protected readonly timeline = computed<TimelineStep[]>(() => {
    if (!this.order.hasValue()) return [];
    return timelineFor(this.order.value().status);
  });

  protected readonly totalUnits = computed(() =>
    this.lines().reduce((sum, line) => sum + line.quantity, 0),
  );

  protected accept(): void {
    if (!this.order.hasValue() || this.accepting()) return;
    const order = this.order.value();
    const account = this.account.hasValue() ? this.account.value() : null;
    const label = account
      ? `account ${account.number} (#${account.id})`
      : `account #${order.accountId}`;
    this.accepting.set(true);
    this.acceptService.accept(order, label).subscribe((outcome) => {
      this.accepting.set(false);
      if (outcome.kind === 'cancelled') return;
      // Always re-read the order (and balance) from the server, success or failure.
      this.order.reload();
      this.account.reload();
    });
  }
}

function timelineFor(status: OrderStatus): TimelineStep[] {
  if (status === 'REJECTED') {
    return [
      { label: 'Created', state: 'done' },
      { label: 'Rejected', state: 'failed' },
    ];
  }
  const order: OrderStatus[] = ['ACCEPTED', 'PROCESSING', 'DONE'];
  const index = order.indexOf(status);
  const labels = ['Awaiting payment', 'Payment processing', 'Completed'];
  return [
    { label: 'Created', state: 'done' },
    ...labels.map((label, i): TimelineStep => ({
      label,
      state:
        i < index ? 'done' : i === index ? (status === 'DONE' ? 'done' : 'current') : 'upcoming',
    })),
  ];
}
