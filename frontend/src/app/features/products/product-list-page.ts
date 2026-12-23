// Products list page (/products): searchable table, create, edit and delete products.
// Template: product-list-page.html.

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
import { MatSort, MatSortModule } from '@angular/material/sort';
import { MatTableModule } from '@angular/material/table';
import { Router } from '@angular/router';
import { filter, switchMap, tap } from 'rxjs';
import { ProductApi } from '../../core/api/product-api';
import { Product } from '../../core/models/product';
import { NotificationService } from '../../core/notify/notification.service';
import { ConfirmService } from '../../shared/components/confirm-dialog';
import { EmptyState } from '../../shared/components/empty-state';
import { ErrorState } from '../../shared/components/error-state';
import { PageHeader } from '../../shared/components/page-header';
import { Skeleton } from '../../shared/components/skeleton';
import { MoneyPipe } from '../../shared/pipes/money.pipe';
import { PAGE_SIZES, signalTableSource } from '../../shared/utils/table';
import { matches } from '../../shared/utils/text';
import { ProductFormDialog } from './product-form-dialog';
import { IfAdmin } from '../../core/auth/if-admin.directive';

@Component({
  selector: 'app-product-list-page',
  imports: [
    IfAdmin,
    FormsModule,
    MatTableModule,
    MatSortModule,
    MatPaginator,
    MatFormFieldModule,
    MatInput,
    MatButton,
    MatIconButton,
    MatIcon,
    MatMenuModule,
    MatProgressBar,
    PageHeader,
    EmptyState,
    ErrorState,
    Skeleton,
    MoneyPipe,
  ],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './product-list-page.html',
})
export class ProductListPage {
  private readonly api = inject(ProductApi);
  private readonly dialog = inject(MatDialog);
  private readonly confirm = inject(ConfirmService);
  private readonly notify = inject(NotificationService);
  private readonly router = inject(Router);

  protected readonly pageSizes = PAGE_SIZES;
  protected readonly columns = ['id', 'name', 'price', 'actions'];
  protected readonly search = signal('');
  protected readonly busy = signal(false);

  protected readonly products = rxResource({ stream: () => this.api.list() });

  protected readonly filteredRows = computed(() =>
    this.products.hasValue()
      ? this.products.value().filter((p) => matches(this.search(), p.name, p.id))
      : [],
  );

  private readonly sort = viewChild(MatSort);
  private readonly paginator = viewChild(MatPaginator);
  protected readonly dataSource = signalTableSource(
    this.filteredRows,
    this.sort,
    this.paginator,
    (row, column) =>
      column === 'name' ? row.name.toLowerCase() : column === 'price' ? row.price : row.id,
  );

  protected open(product: Product): void {
    this.router.navigate(['/products', product.id]);
  }

  protected create(): void {
    this.dialog
      .open(ProductFormDialog, { width: '480px', maxWidth: '95vw' })
      .afterClosed()
      .pipe(filter((saved): saved is Product => !!saved))
      .subscribe((saved) => {
        this.notify.success(`Product “${saved.name}” created`);
        this.products.reload();
      });
  }

  protected edit(product: Product): void {
    this.dialog
      .open(ProductFormDialog, { width: '480px', maxWidth: '95vw', data: product })
      .afterClosed()
      .pipe(filter((saved): saved is Product => !!saved))
      .subscribe((saved) => {
        this.notify.success(`Product “${saved.name}” updated`);
        this.products.reload();
      });
  }

  protected remove(product: Product): void {
    this.confirm
      .confirm({
        title: 'Delete product?',
        message: `“${product.name}” will be removed from the catalog. Existing orders keep their charged price but will show it as an unknown product.`,
        confirmLabel: 'Delete',
        danger: true,
      })
      .pipe(
        filter(Boolean),
        tap(() => this.busy.set(true)),
        switchMap(() => this.api.delete(product.id)),
      )
      .subscribe({
        next: () => {
          this.busy.set(false);
          this.notify.success(`Product “${product.name}” deleted`);
          this.products.reload();
        },
        error: (error: unknown) => {
          this.busy.set(false);
          this.notify.error(error);
          this.products.reload();
        },
      });
  }
}
