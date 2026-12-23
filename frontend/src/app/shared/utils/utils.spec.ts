// Unit tests for the shared helpers (order lines, validators, formatting, search).

import { FormControl } from '@angular/forms';
import { formatMoney } from '../pipes/money.pipe';
import { byId, toOrderLines, toProductIds } from './order-lines';
import { orderStatusPresentation } from './order-status';
import { initials, matches } from './text';
import { integer, notBlank } from './validators';

describe('order lines', () => {
  const products = byId([
    { id: 1, name: 'A', price: 1000 },
    { id: 3, name: 'C', price: 2000 },
  ]);

  it('groups repeated ids into quantities in order of appearance', () => {
    const lines = toOrderLines([3, 1, 3, 3], products);
    expect(lines.map((l) => [l.productId, l.quantity, l.lineTotal])).toEqual([
      [3, 3, 6000],
      [1, 1, 1000],
    ]);
  });

  it('keeps unknown (deleted) products without a total', () => {
    expect(toOrderLines([42], products)[0]).toEqual({
      productId: 42,
      product: undefined,
      quantity: 1,
      lineTotal: undefined,
    });
  });

  it('expands quantities back into the id list order-service expects', () => {
    expect(
      toProductIds([
        { productId: 1, quantity: 2 },
        { productId: 3, quantity: 1 },
      ]),
    ).toEqual([1, 1, 3]);
  });
});

describe('validators', () => {
  it('integer refuses decimals and accepts empty values', () => {
    expect(integer(new FormControl(2.5))).toEqual({ integer: true });
    expect(integer(new FormControl(3))).toBeNull();
    expect(integer(new FormControl(null))).toBeNull();
  });

  it('notBlank refuses whitespace-only strings', () => {
    expect(notBlank(new FormControl('   '))).toEqual({ whitespace: true });
    expect(notBlank(new FormControl(' a '))).toBeNull();
  });
});

describe('formatting helpers', () => {
  it('formats whole amounts', () => {
    expect(formatMoney(50000)).toBe('$50,000');
    expect(formatMoney(0)).toBe('$0');
    expect(formatMoney(null)).toBe('—');
  });

  it('search is case and accent insensitive', () => {
    expect(matches('jose', 'José Ramírez')).toBe(true);
    expect(matches('', 'anything')).toBe(true);
    expect(matches('zzz', 'abc', 12)).toBe(false);
    expect(matches('12', 'abc', 12)).toBe(true);
  });

  it('initials', () => {
    expect(initials('Adam  Smith')).toBe('AS');
    expect(initials('Cher')).toBe('CH');
  });

  it('describes each order status', () => {
    expect(orderStatusPresentation('ACCEPTED').label).toBe('Awaiting payment');
    expect(orderStatusPresentation('PROCESSING').label).toBe('Payment processing');
    expect(orderStatusPresentation('DONE').label).toBe('Completed');
    expect(orderStatusPresentation('REJECTED').tone).toBe('danger');
  });
});
