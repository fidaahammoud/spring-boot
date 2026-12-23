/**
 * order-service `OrderStatus`. `NEW` exists in the backend enum but is never stored by the
 * current workflow; it is kept so an unexpected value still renders.
 */
export type OrderStatus = 'NEW' | 'ACCEPTED' | 'PROCESSING' | 'DONE' | 'REJECTED';

export const ORDER_STATUSES: readonly OrderStatus[] = [
  'ACCEPTED',
  'PROCESSING',
  'DONE',
  'REJECTED',
];

/**
 * order-service `Order`. `price` is the discounted price computed by the backend (0 when
 * REJECTED); `accountId` is the paying account chosen by the backend (null when REJECTED).
 * `productIds` repeats an id once per unit ordered.
 */
export interface Order {
  id: number;
  status: OrderStatus;
  price: number;
  customerId: number;
  accountId: number | null;
  productIds: number[];
}

/** Body of `POST /order/`: only what the client decides. */
export interface OrderRequest {
  customerId: number;
  productIds: number[];
}
