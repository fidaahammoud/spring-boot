// Accounts list page (/accounts): searchable table, create, edit and delete accounts.
// Template: account-list-page.html.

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
import { Router, RouterLink } from '@angular/router';
import { catchError, filter, forkJoin, map, of, switchMap } from 'rxjs';
import { AccountApi } from '../../core/api/account-api';
import { CustomerApi } from '../../core/api/customer-api';
import { Account } from '../../core/models/account';
import { Customer } from '../../core/models/customer';
import { NotificationService } from '../../core/notify/notification.service';
import { ConfirmService } from '../../shared/components/confirm-dialog';
import { EmptyState } from '../../shared/components/empty-state';
import { ErrorState } from '../../shared/components/error-state';
import { PageHeader } from '../../shared/components/page-header';
import { Skeleton } from '../../shared/components/skeleton';
import { StatCard } from '../../shared/components/stat-card';
import { MoneyPipe, formatMoney } from '../../shared/pipes/money.pipe';
import { byId } from '../../shared/utils/order-lines';
import { PAGE_SIZES, signalTableSource } from '../../shared/utils/table';
import { matches } from '../../shared/utils/text';
import { AccountFormDialog, AccountFormData } from './account-form-dialog';
import { WithdrawDialog } from './withdraw-dialog';
import { IfAdmin } from '../../core/auth/if-admin.directive';

interface AccountRow extends Account {
  customerName: string;
}

@Component({
  selector: 'app-account-list-page',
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
    MatIconButton,
    MatIcon,
    MatMenuModule,
    MatProgressBar,
    PageHeader,
    StatCard,
    EmptyState,
    ErrorState,
    Skeleton,
    MoneyPipe,
  ],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './account-list-page.html',
})
export class AccountListPage {
  private readonly accountApi = inject(AccountApi);
  private readonly customerApi = inject(CustomerApi);
  private readonly dialog = inject(MatDialog);
  private readonly confirm = inject(ConfirmService);
  private readonly notify = inject(NotificationService);
  private readonly router = inject(Router);

  protected readonly pageSizes = PAGE_SIZES;
  protected readonly columns = ['number', 'customerName', 'balance', 'actions'];
  protected readonly search = signal('');
  protected readonly ownerFilter = signal<number | 'ALL'>('ALL');
  protected readonly busy = signal(false);

  protected readonly data = rxResource({
    stream: () =>
      forkJoin({
        accounts: this.accountApi.list(),
        customers: this.customerApi.list().pipe(catchError(() => of<Customer[]>([]))),
      }),
  });

  protected readonly customers = computed(() =>
    this.data.hasValue() ? this.data.value().customers : [],
  );

  private readonly rows = computed<AccountRow[]>(() => {
    if (!this.data.hasValue()) return [];
    const customers = byId(this.data.value().customers);
    return this.data.value().accounts.map((account) => ({
      ...account,
      customerName: customers.get(account.customerId)?.name ?? `Customer #${account.customerId}`,
    }));
  });

  protected readonly filteredRows = computed(() =>
    this.rows().filter(
      (row) =>
        (this.ownerFilter() === 'ALL' || row.customerId === this.ownerFilter()) &&
        matches(this.search(), row.number, row.customerName, row.id),
    ),
  );

  protected readonly totals = computed(() => {
    const rows = this.rows();
    const total = rows.reduce((sum, row) => sum + row.balance, 0);
    return {
      count: rows.length,
      total: formatMoney(total),
      average: rows.length ? formatMoney(Math.round(total / rows.length)) : formatMoney(0),
      empty: rows.filter((row) => row.balance === 0).length,
    };
  });

  private readonly sort = viewChild(MatSort);
  private readonly paginator = viewChild(MatPaginator);
  protected readonly dataSource = signalTableSource(
    this.filteredRows,
    this.sort,
    this.paginator,
    (row, column) => {
      switch (column) {
        case 'number':
          return row.number;
        case 'customerName':
          return row.customerName.toLowerCase();
        case 'balance':
          return row.balance;
        default:
          return row.id;
      }
    },
  );

  protected open(row: Account): void {
    this.router.navigate(['/accounts', row.id]);
  }

  protected create(): void {
    const data: AccountFormData = {};
    this.dialog
      .open(AccountFormDialog, { width: '480px', maxWidth: '95vw', data })
      .afterClosed()
      .pipe(filter((saved): saved is Account => !!saved))
      .subscribe((saved) => {
        this.notify.success(`Account ${saved.number} opened`);
        this.data.reload();
      });
  }

  protected edit(row: Account): void {
    const data: AccountFormData = { account: row };
    this.dialog
      .open(AccountFormDialog, { width: '480px', maxWidth: '95vw', data })
      .afterClosed()
      .pipe(filter((saved): saved is Account => !!saved))
      .subscribe((saved) => {
        this.notify.success(`Account ${saved.number} updated`);
        this.data.reload();
      });
  }

  protected withdraw(row: Account): void {
    this.dialog
      .open(WithdrawDialog, { width: '460px', maxWidth: '95vw', data: row })
      .afterClosed()
      .pipe(filter((updated): updated is Account => !!updated))
      .subscribe((updated) => {
        this.notify.success(
          `Withdrawal done. New balance of ${updated.number}: ${formatMoney(updated.balance)}`,
        );
        this.data.reload();
      });
  }

  protected remove(row: AccountRow): void {
    this.confirm
      .confirm({
        title: 'Delete account?',
        message: `Account ${row.number} of ${row.customerName} and its balance of ${formatMoney(row.balance)} will be deleted. Orders already priced on this account can then no longer be paid.`,
        confirmLabel: 'Delete',
        danger: true,
      })
      .pipe(
        filter(Boolean),
        switchMap(() => {
          this.busy.set(true);
          return this.accountApi.delete(row.id).pipe(map(() => true));
        }),
      )
      .subscribe({
        next: () => {
          this.busy.set(false);
          this.notify.success(`Account ${row.number} deleted`);
          this.data.reload();
        },
        error: (error: unknown) => {
          this.busy.set(false);
          this.notify.error(error);
          this.data.reload();
        },
      });
  }
}
