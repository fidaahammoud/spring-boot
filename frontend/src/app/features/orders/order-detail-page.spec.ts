// Unit tests for the order detail page.

import { ComponentFixture, TestBed } from '@angular/core/testing';
import {
  confirmations,
  http,
  notifications,
  problem,
  settle,
  testProviders,
} from '../../../testing/test-providers';
import { Order } from '../../core/models/order';
import { OrderDetailPage } from './order-detail-page';

const order = (status: Order['status'], extra: Partial<Order> = {}): Order => ({
  id: 12,
  status,
  price: 2850,
  customerId: 2,
  accountId: status === 'REJECTED' ? null : 4,
  productIds: [1, 1, 3],
  ...extra,
});

describe('OrderDetailPage', () => {
  let fixture: ComponentFixture<OrderDetailPage>;
  let element: HTMLElement;

  async function open(current: Order) {
    TestBed.configureTestingModule({ imports: [OrderDetailPage], providers: testProviders() });
    fixture = TestBed.createComponent(OrderDetailPage);
    fixture.componentRef.setInput('id', String(current.id));
    element = fixture.nativeElement as HTMLElement;
    await settle();
    http().expectOne('/api/order/12').flush(current);
    http()
      .expectOne('/api/product/')
      .flush([
        { id: 1, name: 'Test1', price: 1000 },
        { id: 3, name: 'Test3', price: 1000 },
      ]);
    await settle();
    http()
      .expectOne('/api/customer/2')
      .flush({ id: 2, name: 'Adam Smith', type: 'REGULAR', accounts: [] });
    if (current.accountId !== null) {
      http()
        .expectOne(`/api/account/${current.accountId}`)
        .flush({ id: 4, number: 'A-4', balance: 50000, customerId: 2 });
    }
    await settle();
  }

  const acceptButton = () =>
    [...element.querySelectorAll('button')].find((b) =>
      b.textContent?.includes('Accept and pay'),
    ) as HTMLButtonElement | undefined;

  afterEach(() => http().verify());

  it('shows the order, its lines, the paying account and the server price', async () => {
    await open(order('ACCEPTED'));
    const text = element.textContent ?? '';
    expect(text).toContain('Order #12');
    expect(text).toContain('Adam Smith');
    expect(text).toContain('A-4');
    expect(element.querySelector('[data-testid="order-price"]')?.textContent).toContain('$2,850');
    // Catalog value 3000 vs charged 2850: 150 (5 %) discount shown for reference.
    expect(text).toContain('$150');
    expect(text).toContain('Awaiting payment');
  });

  it.each(['DONE', 'PROCESSING', 'REJECTED'] as const)(
    'offers no accept action for a %s order',
    async (status) => {
      await open(order(status));
      expect(acceptButton()).toBeUndefined();
    },
  );

  it('explains a REJECTED order and does not show a price', async () => {
    await open(order('REJECTED', { price: 0 }));
    expect(element.querySelector('[data-testid="order-price"]')?.textContent).toContain(
      'Not priced',
    );
    expect(element.textContent).toContain('none of the customer’s accounts held enough money');
  });

  it('accepts after confirmation, then re-reads the order from the server', async () => {
    await open(order('ACCEPTED'));
    acceptButton()!.click();
    await settle();
    expect(confirmations().asked[0].highlight).toBe('$2,850');
    http().expectOne({ method: 'PUT', url: '/api/order/12' }).flush(order('DONE'));
    await settle();
    http().expectOne('/api/order/12').flush(order('DONE'));
    http()
      .expectOne('/api/account/4')
      .flush({ id: 4, number: 'A-4', balance: 47150, customerId: 2 });
    await settle();
    expect(notifications().messages[0]).toEqual({
      kind: 'success',
      text: 'Order #12 paid and completed',
    });
    expect(element.textContent).toContain('Completed');
    expect(acceptButton()).toBeUndefined();
  });

  it('shows the conflict when the order was already accepted elsewhere (409) and refreshes', async () => {
    await open(order('ACCEPTED'));
    acceptButton()!.click();
    await settle();
    const { body, opts } = problem(
      409,
      'Order 12 cannot be accepted: its status is DONE (only ACCEPTED orders can be accepted)',
    );
    http().expectOne({ method: 'PUT', url: '/api/order/12' }).flush(body, opts);
    await settle();
    http().expectOne('/api/order/12').flush(order('DONE'));
    http()
      .expectOne('/api/account/4')
      .flush({ id: 4, number: 'A-4', balance: 47150, customerId: 2 });
    await settle();
    expect(notifications().messages[0].kind).toBe('error');
    expect(notifications().messages[0].text).toContain('its status is DONE');
    expect(acceptButton()).toBeUndefined();
  });

  it('does not call the API when the confirmation is declined', async () => {
    await open(order('ACCEPTED'));
    confirmations().answer = false;
    acceptButton()!.click();
    await settle();
    http().expectNone('/api/order/12');
  });

  it('shows an error state with retry for an unknown order', async () => {
    TestBed.configureTestingModule({ imports: [OrderDetailPage], providers: testProviders() });
    fixture = TestBed.createComponent(OrderDetailPage);
    fixture.componentRef.setInput('id', '999');
    element = fixture.nativeElement as HTMLElement;
    await settle();
    const { body, opts } = problem(404, 'Order 999 not found');
    http().expectOne('/api/order/999').flush(body, opts);
    http().expectOne('/api/product/').flush([]);
    await settle();
    expect(element.querySelector('[role="alert"]')?.textContent).toContain('Order 999 not found');
    expect(element.textContent).toContain('Try again');
  });
});
