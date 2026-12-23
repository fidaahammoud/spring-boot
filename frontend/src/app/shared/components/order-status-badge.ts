// Reusable component <app-order-status-badge>: colored label for an order status.

import { ChangeDetectionStrategy, Component, computed, input } from '@angular/core';
import { MatIcon } from '@angular/material/icon';
import { MatTooltip } from '@angular/material/tooltip';
import { OrderStatus } from '../../core/models/order';
import { orderStatusPresentation } from '../utils/order-status';

@Component({
  selector: 'app-order-status-badge',
  imports: [MatIcon, MatTooltip],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <span
      class="badge"
      [class]="'badge-' + presentation().tone"
      [matTooltip]="presentation().description"
      [attr.data-status]="status()"
    >
      <mat-icon aria-hidden="true">{{ presentation().icon }}</mat-icon>
      {{ presentation().label }}
    </span>
  `,
})
export class OrderStatusBadge {
  readonly status = input.required<OrderStatus>();
  protected readonly presentation = computed(() => orderStatusPresentation(this.status()));
}
