// Dashboard page (/dashboard): counts and charts computed from the customer, account, product
// and order lists, plus gateway status. Template: dashboard-page.html.

import { ChangeDetectionStrategy, Component, computed, inject } from '@angular/core';
import { rxResource } from '@angular/core/rxjs-interop';
import { MatButton } from '@angular/material/button';
import { MatIcon } from '@angular/material/icon';
import { MatTooltip } from '@angular/material/tooltip';
import { RouterLink } from '@angular/router';
import { AccountApi } from '../../core/api/account-api';
import { CustomerApi } from '../../core/api/customer-api';
import { OrderApi } from '../../core/api/order-api';
import { ProductApi } from '../../core/api/product-api';
import { ORDER_STATUSES, OrderStatus } from '../../core/models/order';
import { EmptyState } from '../../shared/components/empty-state';
import { ErrorState } from '../../shared/components/error-state';
import { OrderStatusBadge } from '../../shared/components/order-status-badge';
import { PageHeader } from '../../shared/components/page-header';
import { Skeleton } from '../../shared/components/skeleton';
import { StatCard } from '../../shared/components/stat-card';
import { MoneyPipe, formatMoney } from '../../shared/pipes/money.pipe';
import { byId } from '../../shared/utils/order-lines';
import { orderStatusPresentation } from '../../shared/utils/order-status';
import { IfAdmin } from '../../core/auth/if-admin.directive';

/**
 * Overview computed in the browser from the four list endpoints (the backend has no aggregate
 * endpoint). Each resource is independent: one service down only blanks its own figures.
 */
@Component({
  selector: 'app-dashboard-page',
  imports: [
    IfAdmin,
    RouterLink,
    MatButton,
    MatIcon,
    MatTooltip,
    PageHeader,
    StatCard,
    OrderStatusBadge,
    EmptyState,
    ErrorState,
    Skeleton,
    MoneyPipe,
  ],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './dashboard-page.html',
  styleUrl: './dashboard-page.scss',
})
export class DashboardPage {
  private readonly customerApi = inject(CustomerApi);
  private readonly accountApi = inject(AccountApi);
  private readonly productApi = inject(ProductApi);
  private readonly orderApi = inject(OrderApi);

  protected readonly customers = rxResource({ stream: () => this.customerApi.list() });
  protected readonly accounts = rxResource({ stream: () => this.accountApi.list() });
  protected readonly products = rxResource({ stream: () => this.productApi.list() });
  protected readonly orders = rxResource({ stream: () => this.orderApi.list() });

  protected readonly customerStats = computed(() => {
    if (!this.customers.hasValue()) return null;
    const list = this.customers.value();
    return { count: list.length, vip: list.filter((c) => c.type === 'VIP').length };
  });

  protected readonly accountStats = computed(() => {
    if (!this.accounts.hasValue()) return null;
    const list = this.accounts.value();
    return {
      count: list.length,
      balance: formatMoney(list.reduce((sum, a) => sum + a.balance, 0)),
    };
  });

  protected readonly productStats = computed(() => {
    if (!this.products.hasValue()) return null;
    const list = this.products.value();
    const average = list.length
      ? Math.round(list.reduce((sum, p) => sum + p.price, 0) / list.length)
      : 0;
    return { count: list.length, average: formatMoney(average) };
  });

  protected readonly orderStats = computed(() => {
    if (!this.orders.hasValue()) return null;
    const list = this.orders.value();
    const byStatus = (status: OrderStatus) => list.filter((o) => o.status === status);
    const done = byStatus('DONE');
    const accepted = byStatus('ACCEPTED');
    const rejected = byStatus('REJECTED');
    const decided = list.length;
    return {
      count: list.length,
      revenue: formatMoney(done.reduce((sum, o) => sum + o.price, 0)),
      doneCount: done.length,
      awaitingCount: accepted.length,
      awaitingValue: formatMoney(accepted.reduce((sum, o) => sum + o.price, 0)),
      processingCount: byStatus('PROCESSING').length,
      rejectionRate: decided ? Math.round((rejected.length / decided) * 100) : 0,
      averageOrder: done.length
        ? formatMoney(Math.round(done.reduce((s, o) => s + o.price, 0) / done.length))
        : '—',
    };
  });

  /** Status distribution: one segment per status that has orders, in lifecycle order. */
  protected readonly distribution = computed(() => {
    if (!this.orders.hasValue()) return [];
    const list = this.orders.value();
    const total = list.length || 1;
    return ORDER_STATUSES.map((status) => {
      const count = list.filter((o) => o.status === status).length;
      return {
        status,
        count,
        percent: Math.round((count / total) * 1000) / 10,
        ...orderStatusPresentation(status),
      };
    });
  });

  protected readonly recentOrders = computed(() => {
    if (!this.orders.hasValue()) return [];
    const customers = byId(this.customers.hasValue() ? this.customers.value() : []);
    return this.orders
      .value()
      .slice(0, 6)
      .map((order) => ({
        ...order,
        customerName: customers.get(order.customerId)?.name ?? `Customer #${order.customerId}`,
      }));
  });

  /** Customers ranked by amount paid (DONE orders). */
  protected readonly topCustomers = computed(() => {
    if (!this.orders.hasValue()) return [];
    const customers = byId(this.customers.hasValue() ? this.customers.value() : []);
    const totals = new Map<number, { paid: number; orders: number }>();
    for (const order of this.orders.value()) {
      if (order.status !== 'DONE') continue;
      const entry = totals.get(order.customerId) ?? { paid: 0, orders: 0 };
      entry.paid += order.price;
      entry.orders++;
      totals.set(order.customerId, entry);
    }
    const max = Math.max(1, ...[...totals.values()].map((t) => t.paid));
    return [...totals]
      .sort((a, b) => b[1].paid - a[1].paid)
      .slice(0, 5)
      .map(([id, t]) => ({
        id,
        name: customers.get(id)?.name ?? `Customer #${id}`,
        paid: t.paid,
        orders: t.orders,
        share: Math.max(2, Math.round((t.paid / max) * 100)),
      }));
  });

  protected reloadAll(): void {
    this.customers.reload();
    this.accounts.reload();
    this.products.reload();
    this.orders.reload();
  }
}
