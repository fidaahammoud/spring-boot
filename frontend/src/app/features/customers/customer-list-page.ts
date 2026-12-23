// Customers list page (/customers): searchable table, create, edit and delete customers.
// Template: customer-list-page.html.

import {
  ChangeDetectionStrategy,
  Component,
  computed,
  inject,
  signal,
  viewChild,
} from '@angular/core';
import { rxResource } from '@angular/core/rxjs-interop';
import { FormsModule } from '@angular/forms';
import { MatButton, MatIconButton } from '@angular/material/button';
import { MatDialog } from '@angular/material/dialog';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatIcon } from '@angular/material/icon';
import { MatInput } from '@angular/material/input';
import { MatMenuModule } from '@angular/material/menu';
import { MatPaginator } from '@angular/material/paginator';
import { MatProgressBar } from '@angular/material/progress-bar';
import { MatOption, MatSelect } from '@angular/material/select';
import { MatSort, MatSortModule } from '@angular/material/sort';
import { MatTableModule } from '@angular/material/table';
import { Router } from '@angular/router';
import { catchError, filter, forkJoin, map, of, switchMap } from 'rxjs';
import { AccountApi } from '../../core/api/account-api';
import { CustomerApi } from '../../core/api/customer-api';
import { ApiError } from '../../core/http/api-error';
import { Account } from '../../core/models/account';
import { CUSTOMER_TYPES, Customer, CustomerType } from '../../core/models/customer';
import { NotificationService } from '../../core/notify/notification.service';
import { ConfirmService } from '../../shared/components/confirm-dialog';
import { CustomerTypeBadge } from '../../shared/components/customer-type-badge';
import { EmptyState } from '../../shared/components/empty-state';
import { ErrorState } from '../../shared/components/error-state';
import { PageHeader } from '../../shared/components/page-header';
import { Skeleton } from '../../shared/components/skeleton';
import { MoneyPipe } from '../../shared/pipes/money.pipe';
import { PAGE_SIZES, signalTableSource } from '../../shared/utils/table';
import { initials, matches } from '../../shared/utils/text';
import { CustomerFormDialog } from './customer-form-dialog';
import { IfAdmin } from '../../core/auth/if-admin.directive';

interface CustomerRow extends Customer {
  accountCount: number | null;
  totalBalance: number | null;
}

@Component({
  selector: 'app-customer-list-page',
  imports: [
    IfAdmin,
    FormsModule,
    MatTableModule,
    MatSortModule,
    MatPaginator,
    MatFormFieldModule,
    MatInput,
    MatSelect,
    MatOption,
    MatButton,
    MatIconButton,
    MatIcon,
    MatMenuModule,
    MatProgressBar,
    PageHeader,
    CustomerTypeBadge,
    EmptyState,
    ErrorState,
    Skeleton,
    MoneyPipe,
  ],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './customer-list-page.html',
})
export class CustomerListPage {
  private readonly customerApi = inject(CustomerApi);
  private readonly accountApi = inject(AccountApi);
  private readonly dialog = inject(MatDialog);
  private readonly confirm = inject(ConfirmService);
  private readonly notify = inject(NotificationService);
  private readonly router = inject(Router);

  protected readonly types = CUSTOMER_TYPES;
  protected readonly pageSizes = PAGE_SIZES;
  protected readonly columns = ['name', 'type', 'accountCount', 'totalBalance', 'actions'];
  protected readonly initials = initials;

  protected readonly search = signal('');
  protected readonly typeFilter = signal<CustomerType | 'ALL'>('ALL');
  protected readonly busy = signal(false);

  /** Customers + all accounts (one call each); the account figures are optional extras. */
  protected readonly data = rxResource({
    stream: () =>
      forkJoin({
        customers: this.customerApi.list(),
        accounts: this.accountApi.list().pipe(catchError(() => of<Account[] | null>(null))),
      }),
  });

  protected readonly accountsUnavailable = computed(
    () => this.data.hasValue() && this.data.value().accounts === null,
  );

  private readonly rows = computed<CustomerRow[]>(() => {
    if (!this.data.hasValue()) return [];
    const { customers, accounts } = this.data.value();
    return customers.map((customer) => {
      const own = accounts?.filter((account) => account.customerId === customer.id) ?? null;
      return {
        ...customer,
        accountCount: own ? own.length : null,
        totalBalance: own ? own.reduce((sum, account) => sum + account.balance, 0) : null,
      };
    });
  });

  protected readonly filteredRows = computed(() =>
    this.rows().filter(
      (row) =>
        (this.typeFilter() === 'ALL' || row.type === this.typeFilter()) &&
        matches(this.search(), row.name, row.id),
    ),
  );

  private readonly sort = viewChild(MatSort);
  private readonly paginator = viewChild(MatPaginator);
  protected readonly dataSource = signalTableSource(
    this.filteredRows,
    this.sort,
    this.paginator,
    (row, column) => {
      if (column === 'name') return row.name.toLowerCase();
      const value = row[column as keyof CustomerRow];
      return typeof value === 'number' || typeof value === 'string' ? value : -1;
    },
  );

  protected open(row: Customer): void {
    this.router.navigate(['/customers', row.id]);
  }

  protected create(): void {
    this.dialog
      .open(CustomerFormDialog, { width: '480px', maxWidth: '95vw' })
      .afterClosed()
      .pipe(filter((saved): saved is Customer => !!saved))
      .subscribe((saved) => {
        this.notify.success(`Customer “${saved.name}” created`);
        this.router.navigate(['/customers', saved.id]);
      });
  }

  protected edit(row: Customer): void {
    this.dialog
      .open(CustomerFormDialog, { width: '480px', maxWidth: '95vw', data: row })
      .afterClosed()
      .pipe(filter((saved): saved is Customer => !!saved))
      .subscribe((saved) => {
        this.notify.success(`Customer “${saved.name}” updated`);
        this.data.reload();
      });
  }

  protected remove(row: CustomerRow): void {
    if (row.accountCount) {
      this.notify.info(
        `${row.name} still has ${row.accountCount} account(s). Delete the accounts first.`,
      );
      return;
    }
    this.confirm
      .confirm({
        title: 'Delete customer?',
        message: `“${row.name}” will be permanently deleted. Customers who own accounts cannot be deleted.`,
        confirmLabel: 'Delete',
        danger: true,
      })
      .pipe(
        filter(Boolean),
        switchMap(() => {
          this.busy.set(true);
          return this.customerApi.delete(row.id).pipe(map(() => true));
        }),
      )
      .subscribe({
        next: () => {
          this.busy.set(false);
          this.notify.success(`Customer “${row.name}” deleted`);
          this.data.reload();
        },
        error: (error: unknown) => {
          this.busy.set(false);
          const apiError = ApiError.from(error);
          this.notify.error(apiError, apiError.isConflict ? 'Deletion refused.' : undefined);
          if (apiError.isConflict || apiError.isNotFound) this.data.reload();
        },
      });
  }
}
