// How each order status is displayed (label, color tone, icon, description).

import { OrderStatus } from '../../core/models/order';

export type Tone = 'neutral' | 'info' | 'warning' | 'success' | 'danger' | 'accent';

export interface StatusPresentation {
  label: string;
  description: string;
  icon: string;
  tone: Tone;
}

/** How each backend order status is shown (docs/testing.md §4 "Order lifecycle"). */
export const ORDER_STATUS_PRESENTATION: Readonly<Record<OrderStatus, StatusPresentation>> = {
  ACCEPTED: {
    label: 'Awaiting payment',
    description:
      'Priced and covered by one of the customer’s accounts. Accepting it withdraws the price.',
    icon: 'schedule',
    tone: 'info',
  },
  PROCESSING: {
    label: 'Payment processing',
    description:
      'The withdrawal is in progress, or its outcome was unknown and an operator must check the account balance.',
    icon: 'sync',
    tone: 'warning',
  },
  DONE: {
    label: 'Completed',
    description: 'The price was withdrawn from the paying account.',
    icon: 'check_circle',
    tone: 'success',
  },
  REJECTED: {
    label: 'Rejected',
    description: 'None of the customer’s accounts could pay the price when the order was created.',
    icon: 'block',
    tone: 'danger',
  },
  NEW: {
    label: 'New',
    description: 'Not yet priced.',
    icon: 'fiber_new',
    tone: 'neutral',
  },
};

export function orderStatusPresentation(status: OrderStatus): StatusPresentation {
  return (
    ORDER_STATUS_PRESENTATION[status] ?? {
      label: String(status),
      description: '',
      icon: 'help',
      tone: 'neutral',
    }
  );
}
