// Product detail page (/products/:id): product info and the orders that contain it; edit, delete.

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
import { filter, switchMap, tap } from 'rxjs';
import { OrderApi } from '../../core/api/order-api';
import { ProductApi } from '../../core/api/product-api';
import { Product } from '../../core/models/product';
import { NotificationService } from '../../core/notify/notification.service';
import { ConfirmService } from '../../shared/components/confirm-dialog';
import { EmptyState } from '../../shared/components/empty-state';
import { ErrorState } from '../../shared/components/error-state';
import { OrderStatusBadge } from '../../shared/components/order-status-badge';
import { PageHeader } from '../../shared/components/page-header';
import { Skeleton } from '../../shared/components/skeleton';
import { StatCard } from '../../shared/components/stat-card';
import { MoneyPipe } from '../../shared/pipes/money.pipe';
import { ProductFormDialog } from './product-form-dialog';
import { IfAdmin } from '../../core/auth/if-admin.directive';

@Component({
  selector: 'app-product-detail-page',
  imports: [
    IfAdmin,
    RouterLink,
    MatButton,
    MatIcon,
    MatProgressBar,
    PageHeader,
    StatCard,
    OrderStatusBadge,
    EmptyState,
    ErrorState,
    Skeleton,
    MoneyPipe,
  ],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    @if (product.error(); as error) {
      <app-page-header
        title="Product"
        [breadcrumbs]="[{ label: 'Products', link: '/products' }, { label: '#' + id() }]"
      />
      <div class="card"><app-error-state [error]="error" (retry)="product.reload()" /></div>
    } @else if (!product.hasValue()) {
      <div class="skeleton mb-6 h-10 w-64"></div>
      <div class="card"><app-skeleton [rows]="3" /></div>
    } @else {
      @let p = product.value();
      <app-page-header
        [title]="p.name"
        [subtitle]="'Product #' + p.id"
        [breadcrumbs]="[{ label: 'Products', link: '/products' }, { label: p.name }]"
      >
        <button
          *appIfAdmin
          mat-stroked-button
          actions
          type="button"
          (click)="remove(p)"
          [disabled]="busy()"
        >
          <mat-icon>delete</mat-icon>Delete
        </button>
        <button *appIfAdmin mat-flat-button actions type="button" (click)="edit(p)">
          <mat-icon>edit</mat-icon>Edit
        </button>
      </app-page-header>
      @if (busy() || product.isLoading()) {
        <mat-progress-bar mode="indeterminate" class="mb-4" />
      }
      <div class="mb-6 grid gap-4 sm:grid-cols-3">
        <app-stat-card label="Catalog price" icon="sell" tone="accent" [value]="p.price | money" />
        <app-stat-card
          label="Orders containing it"
          icon="receipt_long"
          tone="info"
          [loading]="!orders.hasValue()"
          [value]="usage().orders"
        />
        <app-stat-card
          label="Units in completed orders"
          icon="task_alt"
          tone="success"
          [loading]="!orders.hasValue()"
          [value]="usage().unitsSold"
        />
      </div>
      <section class="card" aria-labelledby="product-orders-title">
        <div class="card-header">
          <h2 id="product-orders-title" class="card-title">Recent orders</h2>
        </div>
        @if (orders.error(); as error) {
          <app-error-state [error]="error" (retry)="orders.reload()" />
        } @else if (!orders.hasValue()) {
          <app-skeleton [rows]="3" />
        } @else if (usage().recent.length === 0) {
          <app-empty-state icon="receipt_long" title="Never ordered yet" />
        } @else {
          <ul class="divide-y divide-slate-100">
            @for (row of usage().recent; track row.order.id) {
              <li>
                <a
                  [routerLink]="['/orders', row.order.id]"
                  class="flex flex-wrap items-center justify-between gap-3 px-5 py-3 hover:bg-slate-50"
                >
                  <span class="font-medium text-slate-900">Order #{{ row.order.id }}</span>
                  <span class="text-sm text-slate-500">× {{ row.quantity }}</span>
                  <app-order-status-badge [status]="row.order.status" />
                </a>
              </li>
            }
          </ul>
        }
      </section>
    }
  `,
})
export class ProductDetailPage {
  private readonly productApi = inject(ProductApi);
  private readonly orderApi = inject(OrderApi);
  private readonly dialog = inject(MatDialog);
  private readonly confirm = inject(ConfirmService);
  private readonly notify = inject(NotificationService);
  private readonly router = inject(Router);

  readonly id = input.required({ transform: numberAttribute });
  protected readonly busy = signal(false);

  protected readonly product = rxResource({
    params: () => this.id(),
    stream: ({ params: id }) => this.productApi.get(id),
  });
  protected readonly orders = rxResource({ stream: () => this.orderApi.list() });

  protected readonly usage = computed(() => {
    const id = this.id();
    const orders = this.orders.hasValue() ? this.orders.value() : [];
    const containing = orders
      .map((order) => ({
        order,
        quantity: order.productIds.filter((productId) => productId === id).length,
      }))
      .filter((row) => row.quantity > 0);
    return {
      orders: containing.length,
      unitsSold: containing
        .filter((row) => row.order.status === 'DONE')
        .reduce((sum, row) => sum + row.quantity, 0),
      recent: containing.slice(0, 10),
    };
  });

  protected edit(product: Product): void {
    this.dialog
      .open(ProductFormDialog, { width: '480px', maxWidth: '95vw', data: product })
      .afterClosed()
      .pipe(filter((saved): saved is Product => !!saved))
      .subscribe((saved) => {
        this.notify.success(`Product “${saved.name}” updated`);
        this.product.reload();
      });
  }

  protected remove(product: Product): void {
    this.confirm
      .confirm({
        title: 'Delete product?',
        message: `“${product.name}” will be removed from the catalog. Existing orders keep their charged price.`,
        confirmLabel: 'Delete',
        danger: true,
      })
      .pipe(
        filter(Boolean),
        tap(() => this.busy.set(true)),
        switchMap(() => this.productApi.delete(product.id)),
      )
      .subscribe({
        next: () => {
          this.notify.success(`Product “${product.name}” deleted`);
          this.router.navigate(['/products']);
        },
        error: (error: unknown) => {
          this.busy.set(false);
          this.notify.error(error);
        },
      });
  }
}
