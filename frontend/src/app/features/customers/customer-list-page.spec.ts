// Unit tests for the customers list page.

import { TestBed } from '@angular/core/testing';
import {
  confirmations,
  http,
  notifications,
  problem,
  settle,
  testProviders,
} from '../../../testing/test-providers';
import { Customer } from '../../core/models/customer';
import { CustomerListPage } from './customer-list-page';

describe('CustomerListPage', () => {
  const customers: Customer[] = [
    { id: 1, name: 'John Scott', type: 'NEW', accounts: [] },
    { id: 9, name: 'Ann Lee', type: 'VIP', accounts: [] },
  ];

  async function create() {
    TestBed.configureTestingModule({ imports: [CustomerListPage], providers: testProviders() });
    const fixture = TestBed.createComponent(CustomerListPage);
    await settle();
    http().expectOne('/api/customer/').flush(customers);
    http()
      .expectOne('/api/account/')
      .flush([{ id: 1, number: 'A', balance: 700, customerId: 1 }]);
    await settle();
    const page = fixture.componentInstance as unknown as {
      remove(row: unknown): void;
      filteredRows(): unknown[];
      search: { set(v: string): void };
    };
    return { fixture, page, element: fixture.nativeElement as HTMLElement };
  }

  afterEach(() => http().verify());

  it('shows account count and total balance per customer and searches by name', async () => {
    const { element, page } = await create();
    expect(element.textContent).toContain('$700');
    page.search.set('ann');
    await settle();
    expect(page.filteredRows()).toHaveLength(1);
  });

  it('does not even ask to delete a customer who owns accounts', async () => {
    const { page } = await create();
    page.remove({ ...customers[0], accountCount: 1, totalBalance: 700 });
    expect(confirmations().asked).toHaveLength(0);
    expect(notifications().messages[0].text).toContain('Delete the accounts first');
    http().expectNone({ method: 'DELETE' });
  });

  it('explains a deletion refused by the server (409) and reloads', async () => {
    const { page } = await create();
    page.remove({ ...customers[1], accountCount: 0, totalBalance: 0 });
    const { body, opts } = problem(409, 'Customer 9 still has 1 account(s): delete them first');
    http().expectOne({ method: 'DELETE', url: '/api/customer/9' }).flush(body, opts);
    await settle();
    expect(notifications().messages[0].text).toContain('Deletion refused.');
    expect(notifications().messages[0].text).toContain('still has 1 account(s)');
    http().expectOne('/api/customer/').flush(customers);
    http().expectOne('/api/account/').flush([]);
  });

  it('deletes after confirmation', async () => {
    const { page } = await create();
    page.remove({ ...customers[1], accountCount: 0, totalBalance: 0 });
    http().expectOne({ method: 'DELETE', url: '/api/customer/9' }).flush(null);
    await settle();
    expect(notifications().messages[0]).toEqual({
      kind: 'success',
      text: 'Customer “Ann Lee” deleted',
    });
    http().expectOne('/api/customer/').flush([customers[0]]);
    http().expectOne('/api/account/').flush([]);
  });
});
