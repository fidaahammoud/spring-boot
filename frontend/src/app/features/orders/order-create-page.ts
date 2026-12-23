// New order page (/orders/new): pick a customer and products with quantities, then send the
// order. Template: order-create-page.html.

import {
  ChangeDetectionStrategy,
  Component,
  computed,
  effect,
  inject,
  input,
  numberAttribute,
  signal,
} from '@angular/core';
import { rxResource, toSignal } from '@angular/core/rxjs-interop';
import { FormArray, FormControl, FormGroup, ReactiveFormsModule, Validators } from '@angular/forms';
import { MatButton, MatIconButton } from '@angular/material/button';
import { MatFormFieldModule } from '@angular/material/form-field';
import { MatIcon } from '@angular/material/icon';
import { MatInput } from '@angular/material/input';
import { MatProgressBar } from '@angular/material/progress-bar';
import { MatOption, MatSelect } from '@angular/material/select';
import { MatTooltip } from '@angular/material/tooltip';
import { Router, RouterLink } from '@angular/router';
import { catchError, map, of, startWith } from 'rxjs';
import { AccountApi } from '../../core/api/account-api';
import { CustomerApi } from '../../core/api/customer-api';
import { OrderApi } from '../../core/api/order-api';
import { ProductApi } from '../../core/api/product-api';
import { ApiError } from '../../core/http/api-error';
import { Account } from '../../core/models/account';
import { Order } from '../../core/models/order';
import { NotificationService } from '../../core/notify/notification.service';
import { CustomerTypeBadge } from '../../shared/components/customer-type-badge';
import { ErrorState } from '../../shared/components/error-state';
import { controlError } from '../../shared/components/form-errors';
import { PageHeader } from '../../shared/components/page-header';
import { Skeleton } from '../../shared/components/skeleton';
import { MoneyPipe, formatMoney } from '../../shared/pipes/money.pipe';
import { byId, toProductIds } from '../../shared/utils/order-lines';
import { integer } from '../../shared/utils/validators';

/** Type part of the discount, as documented for order-service's DiscountPolicy (display only). */
const TYPE_DISCOUNT: Record<string, number> = { NEW: 0, REGULAR: 5, VIP: 10 };
export const MAX_QUANTITY = 100;

type LineForm = FormGroup<{
  productId: FormControl<number | null>;
  quantity: FormControl<number | null>;
}>;

/**
 * New order. The client only chooses the customer and the products (an id repeated once per
 * unit); order-service computes the price and discounts, picks the paying account and answers
 * ACCEPTED or REJECTED. The figures shown before submitting are indicative.
 */
@Component({
  selector: 'app-order-create-page',
  imports: [
    ReactiveFormsModule,
    RouterLink,
    MatFormFieldModule,
    MatInput,
    MatSelect,
    MatOption,
    MatButton,
    MatIconButton,
    MatIcon,
    MatTooltip,
    MatProgressBar,
    PageHeader,
    CustomerTypeBadge,
    ErrorState,
    Skeleton,
    MoneyPipe,
  ],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './order-create-page.html',
})
export class OrderCreatePage {
  private readonly customerApi = inject(CustomerApi);
  private readonly productApi = inject(ProductApi);
  private readonly accountApi = inject(AccountApi);
  private readonly orderApi = inject(OrderApi);
  private readonly notify = inject(NotificationService);
  private readonly router = inject(Router);

  /** Optional `?customerId=` prefill (from a customer page or a rejected order). */
  readonly customerId = input(undefined, {
    transform: (value: unknown) => (value == null ? undefined : numberAttribute(value)),
  });

  protected readonly maxQuantity = MAX_QUANTITY;
  protected readonly submitting = signal(false);
  protected readonly submitError = signal<ApiError | null>(null);

  protected readonly customers = rxResource({ stream: () => this.customerApi.list() });
  protected readonly products = rxResource({ stream: () => this.productApi.list() });

  protected readonly form = new FormGroup({
    customerId: new FormControl<number | null>(null, Validators.required),
    lines: new FormArray<LineForm>([this.newLine()], Validators.required),
  });

  private readonly formValue = toSignal(this.form.valueChanges.pipe(startWith(this.form.value)), {
    requireSync: true,
  });

  protected readonly selectedCustomerId = computed(() => this.formValue().customerId ?? null);

  protected readonly selectedCustomer = computed(() => {
    const id = this.selectedCustomerId();
    return id !== null && this.customers.hasValue()
      ? (this.customers.value().find((c) => c.id === id) ?? null)
      : null;
  });

  /** The selected customer's accounts, to show what can pay (order-service decides). */
  protected readonly accounts = rxResource<Account[] | null, number | null>({
    params: () => this.selectedCustomerId(),
    stream: ({ params: id }) => (id === null ? of(null) : this.accountApi.listByCustomer(id)),
  });

  /** Completed orders of the customer: the loyalty part of the discount (capped by the server). */
  protected readonly completedOrders = rxResource<number | null, number | null>({
    params: () => this.selectedCustomerId(),
    stream: ({ params: id }) =>
      id === null
        ? of(null)
        : this.orderApi.list().pipe(
            map(
              (orders) => orders.filter((o) => o.customerId === id && o.status === 'DONE').length,
            ),
            catchError(() => of(null)),
          ),
  });

  protected readonly productById = computed(() =>
    byId(this.products.hasValue() ? this.products.value() : []),
  );

  protected readonly summaryLines = computed(() => {
    const products = this.productById();
    return (this.formValue().lines ?? [])
      .filter((line) => line.productId != null && isValidQuantity(line.quantity))
      .map((line) => {
        const product = products.get(line.productId as number);
        const quantity = Number(line.quantity);
        return { product, quantity, total: product ? product.price * quantity : 0 };
      })
      .filter((line) => line.product !== undefined);
  });

  protected readonly subtotal = computed(() =>
    this.summaryLines().reduce((sum, line) => sum + line.total, 0),
  );
  protected readonly unitCount = computed(() =>
    this.summaryLines().reduce((sum, line) => sum + line.quantity, 0),
  );

  protected readonly typeDiscount = computed(() => {
    const customer = this.selectedCustomer();
    return customer ? (TYPE_DISCOUNT[customer.type] ?? 0) : null;
  });

  protected readonly largestBalance = computed(() => {
    const accounts = this.accounts.hasValue() ? this.accounts.value() : null;
    return accounts && accounts.length ? Math.max(...accounts.map((a) => a.balance)) : null;
  });

  protected readonly noAccount = computed(
    () =>
      this.accounts.hasValue() &&
      this.accounts.value() !== null &&
      this.accounts.value()?.length === 0,
  );

  constructor() {
    // Prefill the customer from ?customerId= once the customer list confirms it exists.
    effect(() => {
      const id = this.customerId();
      if (id === undefined || !this.customers.hasValue()) return;
      const control = this.form.controls.customerId;
      if (control.value === null && this.customers.value().some((c) => c.id === id))
        control.setValue(id);
    });
  }

  protected get lines(): FormArray<LineForm> {
    return this.form.controls.lines;
  }

  protected addLine(): void {
    this.lines.push(this.newLine());
  }

  protected removeLine(index: number): void {
    if (this.lines.length > 1) this.lines.removeAt(index);
  }

  /** A product already chosen on another line is disabled (raise its quantity instead). */
  protected isTaken(productId: number, index: number): boolean {
    return this.lines.controls.some(
      (line, i) => i !== index && line.controls.productId.value === productId,
    );
  }

  protected lineTotal(index: number): number | null {
    const line = this.lines.at(index).getRawValue();
    const product = line.productId != null ? this.productById().get(line.productId) : undefined;
    return product && isValidQuantity(line.quantity) ? product.price * Number(line.quantity) : null;
  }

  protected unitPrice(index: number): number | null {
    const productId = this.lines.at(index).controls.productId.value;
    return productId != null ? (this.productById().get(productId)?.price ?? null) : null;
  }

  protected quantityError(index: number): string {
    return controlError(this.lines.at(index).controls.quantity, 'Quantity');
  }

  protected submit(): void {
    if (this.form.invalid || this.submitting()) {
      this.form.markAllAsTouched();
      return;
    }
    const value = this.form.getRawValue();
    const productIds = toProductIds(
      value.lines.map((line) => ({
        productId: line.productId as number,
        quantity: Number(line.quantity),
      })),
    );
    this.submitting.set(true);
    this.submitError.set(null);
    this.orderApi.create({ customerId: value.customerId as number, productIds }).subscribe({
      next: (order) => this.created(order),
      error: (error: unknown) => {
        this.submitting.set(false);
        this.submitError.set(ApiError.from(error));
      },
    });
  }

  private created(order: Order): void {
    if (order.status === 'REJECTED') {
      this.notify.info(`Order #${order.id} was rejected: no account of the customer can pay it`);
    } else {
      this.notify.success(
        `Order #${order.id} created: ${formatMoney(order.price)} awaiting payment`,
      );
    }
    this.router.navigate(['/orders', order.id]);
  }

  private newLine(): LineForm {
    return new FormGroup({
      productId: new FormControl<number | null>(null, Validators.required),
      quantity: new FormControl<number | null>(1, [
        Validators.required,
        Validators.min(1),
        Validators.max(MAX_QUANTITY),
        integer,
      ]),
    });
  }
}

function isValidQuantity(quantity: number | null | undefined): boolean {
  const n = Number(quantity);
  return Number.isInteger(n) && n >= 1 && n <= MAX_QUANTITY;
}
