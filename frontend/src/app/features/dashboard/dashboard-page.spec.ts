// Unit tests for the dashboard page.

import { TestBed } from '@angular/core/testing';
import { http, problem, settle, testProviders } from '../../../testing/test-providers';
import { DashboardPage } from './dashboard-page';

describe('DashboardPage', () => {
  it('computes the indicators from the real list endpoints', async () => {
    TestBed.configureTestingModule({ imports: [DashboardPage], providers: testProviders() });
    const fixture = TestBed.createComponent(DashboardPage);
    const element = fixture.nativeElement as HTMLElement;
    await settle();
    // Skeletons first.
    expect(element.querySelectorAll('.skeleton').length).toBeGreaterThan(0);
    http()
      .expectOne('/api/customer/')
      .flush([
        { id: 1, name: 'John', type: 'NEW', accounts: [] },
        { id: 2, name: 'Ann', type: 'VIP', accounts: [] },
      ]);
    http()
      .expectOne('/api/account/')
      .flush([
        { id: 1, number: 'A', balance: 1000, customerId: 1 },
        { id: 2, number: 'B', balance: 2500, customerId: 2 },
      ]);
    // product-service down: only its tile is affected.
    const { body, opts } = problem(503, 'down');
    http().expectOne('/api/product/').flush(body, opts);
    http()
      .expectOne('/api/order/')
      .flush([
        { id: 4, status: 'ACCEPTED', price: 500, customerId: 2, accountId: 2, productIds: [1] },
        { id: 3, status: 'DONE', price: 1200, customerId: 2, accountId: 2, productIds: [1] },
        { id: 2, status: 'DONE', price: 800, customerId: 1, accountId: 1, productIds: [1] },
        { id: 1, status: 'REJECTED', price: 0, customerId: 1, accountId: null, productIds: [1] },
      ]);
    await settle();
    const text = element.textContent ?? '';
    expect(text).toContain('$3,500 total balance');
    expect(text).toContain('1 VIP');
    expect(text).toContain('Unavailable'); // products tile
    expect(text).toContain('$2,000'); // revenue = DONE prices
    expect(text).toContain('1 order(s) to accept');
    expect(text).toContain('25 %'); // rejection rate
    expect(text).toContain('Ann'); // top customer
  });
});
