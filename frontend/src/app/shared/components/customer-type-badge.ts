// Reusable component <app-customer-type-badge>: colored label NEW / REGULAR / VIP.

import { ChangeDetectionStrategy, Component, computed, input } from '@angular/core';
import { CustomerType } from '../../core/models/customer';
import { Tone } from '../utils/order-status';

const TONES: Record<CustomerType, Tone> = { NEW: 'neutral', REGULAR: 'info', VIP: 'accent' };

@Component({
  selector: 'app-customer-type-badge',
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `<span class="badge" [class]="'badge-' + tone()">{{ type() }}</span>`,
})
export class CustomerTypeBadge {
  readonly type = input.required<CustomerType>();
  protected readonly tone = computed(() => TONES[this.type()] ?? 'neutral');
}
