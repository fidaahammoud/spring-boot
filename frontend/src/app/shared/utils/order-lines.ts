// Order helpers: product id list <-> lines with quantities (the backend repeats an id per unit).

import { Product } from '../../core/models/product';

/** One product of an order with its quantity (the backend repeats an id once per unit). */
export interface OrderLine {
  productId: number;
  product: Product | undefined;
  quantity: number;
  /** Current catalog price x quantity; undefined when the product no longer exists. */
  lineTotal: number | undefined;
}

/** Groups `productIds` into lines, keeping the order of first appearance. */
export function toOrderLines(
  productIds: readonly number[],
  products: ReadonlyMap<number, Product>,
): OrderLine[] {
  const quantities = new Map<number, number>();
  for (const id of productIds) quantities.set(id, (quantities.get(id) ?? 0) + 1);
  return [...quantities].map(([productId, quantity]) => {
    const product = products.get(productId);
    return {
      productId,
      product,
      quantity,
      lineTotal: product ? product.price * quantity : undefined,
    };
  });
}

/** `[{id:1, qty:2}, {id:3, qty:1}]` -> `[1, 1, 3]`, the format order-service expects. */
export function toProductIds(lines: readonly { productId: number; quantity: number }[]): number[] {
  return lines.flatMap((line) => Array.from({ length: line.quantity }, () => line.productId));
}

export function byId<T extends { id: number }>(items: readonly T[]): Map<number, T> {
  return new Map(items.map((item) => [item.id, item]));
}
