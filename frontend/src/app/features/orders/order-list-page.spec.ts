// Unit tests for the orders list page.

import { TestBed } from '@angular/core/testing';
import { auth, http, problem, settle, testProviders } from '../../../testing/test-providers';
import { OrderListPage } from './order-list-page';

describe('OrderListPage', () => {
  async function create(params: Record<string, string> = {}) {
    TestBed.configureTestingModule({ imports: [OrderListPage], providers: testProviders() });
    const fixture = TestBed.createComponent(OrderListPage);
    for (const [key, value] of Object.entries(params)) fixture.componentRef.setInput(key, value);
    await settle();
    return { fixture, element: fixture.nativeElement as HTMLElement };
  }

  afterEach(() => http().verify());

  it('shows a skeleton while loading', async () => {
    const { element } = await create();
    expect(element.querySelector('app-skeleton')).not.toBeNull();
    http().expectOne('/api/order/').flush([]);
    http().expectOne('/api/customer/').flush([]);
    http().expectOne('/api/product/').flush([]);
    await settle();
    expect(element.querySelector('app-skeleton')).toBeNull();
  });

  it('shows an empty state when there is no order', async () => {
    const { element } = await create();
    http().expectOne('/api/order/').flush([]);
    http().expectOne('/api/customer/').flush([]);
    http().expectOne('/api/product/').flush([]);
    await settle();
    expect(element.querySelector('app-empty-state')?.textContent).toContain('No orders yet');
  });

  it('shows the 503 explanation when order-service is down', async () => {
    const { element } = await create();
    const { body, opts } = problem(503, 'product-service is unavailable (status 503)');
    http().expectOne('/api/customer/').flush([]);
    http().expectOne('/api/product/').flush([]);
    http().expectOne('/api/order/').flush(body, opts);
    await settle();
    expect(element.querySelector('app-error-state')?.textContent).toContain('Service unavailable');
  });

  it('lists orders with names, filters by status, and offers Accept only for ACCEPTED ones', async () => {
    const { element } = await create({ status: 'accepted' });
    http()
      .expectOne('/api/order/')
      .flush([
        { id: 3, status: 'ACCEPTED', price: 900, customerId: 1, accountId: 2, productIds: [1] },
        { id: 2, status: 'DONE', price: 1000, customerId: 1, accountId: 2, productIds: [1] },
        { id: 1, status: 'REJECTED', price: 0, customerId: 1, accountId: null, productIds: [1] },
      ]);
    http()
      .expectOne('/api/customer/')
      .flush([{ id: 1, name: 'John Scott', type: 'NEW', accounts: [] }]);
    http()
      .expectOne('/api/product/')
      .flush([{ id: 1, name: 'Test1', price: 1000 }]);
    await settle();
    const rows = element.querySelectorAll('tr.mat-mdc-row');
    expect(rows).toHaveLength(1); // ?status=accepted
    expect(rows[0].textContent).toContain('John Scott');
    expect(rows[0].textContent).toContain('Test1');
    expect(rows[0].textContent).toContain('Accept');
  });

  it('does not offer Accept or New order to a read-only user', async () => {
    const { element } = await create();
    auth().signInAs('VIEWER');
    http()
      .expectOne('/api/order/')
      .flush([
        { id: 3, status: 'ACCEPTED', price: 900, customerId: 1, accountId: 2, productIds: [1] },
      ]);
    http().expectOne('/api/customer/').flush([]);
    http().expectOne('/api/product/').flush([]);
    await settle();
    expect(element.querySelector('tr.mat-mdc-row')?.textContent).not.toContain('Accept');
    expect(element.querySelector('a[href="/orders/new"]')).toBeNull();
  });
});
