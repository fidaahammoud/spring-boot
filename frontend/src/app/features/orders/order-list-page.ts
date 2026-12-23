// Orders list page (/orders): table with status filter and search; accept (pay) an order.
// Template: order-list-page.html.

import {
  ChangeDetectionStrategy,
  Component,
  computed,
  inject,
  input,
  linkedSignal,
  signal,
  viewChild,
} from '@angular/core';
import { BreakpointObserver } from '@angular/cdk/layout';
import { rxResource, toSignal } from '@angular/core/rxjs-interop';
import { FormsModule } from '@angular/forms';
import { MatButton } from '@angular/material/button';
import { MatButtonToggle, MatButtonToggleGroup } from '@angular/material/button-toggle';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatIcon } from '@angular/material/icon';
import { MatInput } from '@angular/material/input';
import { MatPaginator } from '@angular/material/paginator';
import { MatProgressBar } from '@angular/material/progress-bar';
import { MatOption, MatSelect } from '@angular/material/select';
import { MatSort, MatSortModule } from '@angular/material/sort';
import { MatTableModule } from '@angular/material/table';
import { Router, RouterLink } from '@angular/router';
import { catchError, forkJoin, map, of } from 'rxjs';
import { CustomerApi } from '../../core/api/customer-api';
import { OrderApi } from '../../core/api/order-api';
import { ProductApi } from '../../core/api/product-api';
import { Customer } from '../../core/models/customer';
import { ORDER_STATUSES, Order, OrderStatus } from '../../core/models/order';
import { Product } from '../../core/models/product';
import { EmptyState } from '../../shared/components/empty-state';
import { ErrorState } from '../../shared/components/error-state';
import { OrderStatusBadge } from '../../shared/components/order-status-badge';
import { PageHeader } from '../../shared/components/page-header';
import { Skeleton } from '../../shared/components/skeleton';
import { MoneyPipe } from '../../shared/pipes/money.pipe';
import { byId } from '../../shared/utils/order-lines';
import { orderStatusPresentation } from '../../shared/utils/order-status';
import { PAGE_SIZES, signalTableSource } from '../../shared/utils/table';
import { matches } from '../../shared/utils/text';
import { OrderAcceptService } from './order-accept.service';
import { AuthService } from '../../core/auth/auth.service';
import { IfAdmin } from '../../core/auth/if-admin.directive';

interface OrderRow extends Order {
  customerName: string;
  itemCount: number;
  summary: string;
}

@Component({
  selector: 'app-order-list-page',
  imports: [
    IfAdmin,
    FormsModule,
    RouterLink,
    MatTableModule,
    MatSortModule,
    MatPaginator,
    MatFormFieldModule,
    MatInput,
    MatSelect,
    MatOption,
    MatButton,
    MatButtonToggleGroup,
    MatButtonToggle,
    MatIcon,
    MatProgressBar,
    PageHeader,
    OrderStatusBadge,
    EmptyState,
    ErrorState,
    Skeleton,
    MoneyPipe,
  ],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './order-list-page.html',
})
export class OrderListPage {
  /** Read-only users (role VIEWER) are not offered the payment or reorder actions. */
  protected readonly canWrite = inject(AuthService).isAdmin;
  private readonly orderApi = inject(OrderApi);
  private readonly customerApi = inject(CustomerApi);
  private readonly productApi = inject(ProductApi);
  private readonly acceptService = inject(OrderAcceptService);
  private readonly router = inject(Router);

  /** Optional query parameters (`/orders?status=ACCEPTED&customerId=2`). */
  readonly status = input<string>();
  readonly customerId = input<string>();

  protected readonly pageSizes = PAGE_SIZES;
  protected readonly statuses = ORDER_STATUSES;
  protected readonly label = (status: OrderStatus) => orderStatusPresentation(status).label;
  /** Phones keep the essential columns; the rest is on the order page. */
  private readonly isPhone = toSignal(
    inject(BreakpointObserver)
      .observe('(max-width: 639.98px)')
      .pipe(map((state) => state.matches)),
    { initialValue: false },
  );
  protected readonly columns = computed(() =>
    this.isPhone()
      ? ['id', 'customerName', 'price', 'status']
      : ['id', 'customerName', 'items', 'price', 'accountId', 'status', 'actions'],
  );

  protected readonly search = signal('');
  /** Start from the query parameters, then follow the user's choices. */
  protected readonly statusFilter = linkedSignal<OrderStatus | 'ALL'>(() => {
    const status = this.status()?.toUpperCase();
    return status && (ORDER_STATUSES as readonly string[]).includes(status)
      ? (status as OrderStatus)
      : 'ALL';
  });
  protected readonly customerFilter = linkedSignal<number | 'ALL'>(() => {
    const customerId = Number(this.customerId());
    return Number.isInteger(customerId) && customerId > 0 ? customerId : 'ALL';
  });
  protected readonly acceptingId = signal<number | null>(null);

  /** Orders are required; customer and product names are optional extras. */
  protected readonly data = rxResource({
    stream: () =>
      forkJoin({
        orders: this.orderApi.list(),
        customers: this.customerApi.list().pipe(catchError(() => of<Customer[]>([]))),
        products: this.productApi.list().pipe(catchError(() => of<Product[]>([]))),
      }),
  });

  protected readonly customers = computed(() =>
    this.data.hasValue() ? this.data.value().customers : [],
  );

  private readonly rows = computed<OrderRow[]>(() => {
    if (!this.data.hasValue()) return [];
    const { orders, customers, products } = this.data.value();
    const customerById = byId(customers);
    const productById = byId(products);
    return orders.map((order) => {
      const names = [...new Set(order.productIds)].map(
        (id) => productById.get(id)?.name ?? `#${id}`,
      );
      return {
        ...order,
        customerName: customerById.get(order.customerId)?.name ?? `Customer #${order.customerId}`,
        itemCount: order.productIds.length,
        summary: names.slice(0, 3).join(', ') + (names.length > 3 ? ` +${names.length - 3}` : ''),
      };
    });
  });

  protected readonly counts = computed(() => {
    const counts: Record<string, number> = { ALL: 0 };
    for (const row of this.rowsForCustomer()) {
      counts['ALL']++;
      counts[row.status] = (counts[row.status] ?? 0) + 1;
    }
    return counts;
  });

  private readonly rowsForCustomer = computed(() =>
    this.rows().filter(
      (row) => this.customerFilter() === 'ALL' || row.customerId === this.customerFilter(),
    ),
  );

  protected readonly filteredRows = computed(() =>
    this.rowsForCustomer().filter(
      (row) =>
        (this.statusFilter() === 'ALL' || row.status === this.statusFilter()) &&
        matches(this.search(), row.id, `#${row.id}`, row.customerName, row.summary),
    ),
  );

  private readonly sort = viewChild(MatSort);
  private readonly paginator = viewChild(MatPaginator);
  protected readonly dataSource = signalTableSource(
    this.filteredRows,
    this.sort,
    this.paginator,
    (row, column) => {
      switch (column) {
        case 'customerName':
          return row.customerName.toLowerCase();
        case 'items':
          return row.itemCount;
        case 'price':
          return row.price;
        case 'status':
          return row.status;
        case 'accountId':
          return row.accountId ?? -1;
        default:
          return row.id;
      }
    },
  );

  protected open(row: Order): void {
    this.router.navigate(['/orders', row.id]);
  }

  protected accept(row: OrderRow, event: Event): void {
    event.stopPropagation();
    this.acceptingId.set(row.id);
    this.acceptService
      .accept(row, `account #${row.accountId} of ${row.customerName}`)
      .subscribe((outcome) => {
        this.acceptingId.set(null);
        if (outcome.kind !== 'cancelled') this.data.reload();
      });
  }
}
