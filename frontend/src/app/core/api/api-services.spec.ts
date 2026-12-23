// Unit tests: each API client calls the right URL and HTTP method.

import { TestBed } from '@angular/core/testing';
import { firstValueFrom } from 'rxjs';
import { http, testProviders } from '../../../testing/test-providers';
import { AccountApi } from './account-api';
import { CustomerApi } from './customer-api';
import { OrderApi } from './order-api';
import { ProductApi } from './product-api';

/** Every call goes to the gateway through the same-origin /api prefix, with the backend's exact paths. */
describe('API services', () => {
  beforeEach(() => TestBed.configureTestingModule({ providers: testProviders() }));
  afterEach(() => http().verify());

  it('CustomerApi', () => {
    const api = TestBed.inject(CustomerApi);
    firstValueFrom(api.list());
    http().expectOne({ method: 'GET', url: '/api/customer/' }).flush([]);
    firstValueFrom(api.getWithAccounts(2));
    http().expectOne({ method: 'GET', url: '/api/customer/withAccounts/2' }).flush({});
    firstValueFrom(api.create({ name: 'Ann', type: 'VIP' }));
    const created = http().expectOne({ method: 'POST', url: '/api/customer/' });
    expect(JSON.parse(JSON.stringify(created.request.body))).toEqual({ name: 'Ann', type: 'VIP' });
    created.flush({});
    firstValueFrom(api.update({ id: 3, name: 'Ann', type: 'NEW' }));
    expect(http().expectOne({ method: 'PUT', url: '/api/customer/' }).request.body).toEqual({
      id: 3,
      name: 'Ann',
      type: 'NEW',
    });
    firstValueFrom(api.delete(3));
    http().expectOne({ method: 'DELETE', url: '/api/customer/3' }).flush(null);
  });

  it('AccountApi, including the withdrawal path', () => {
    const api = TestBed.inject(AccountApi);
    firstValueFrom(api.list());
    http().expectOne({ method: 'GET', url: '/api/account/' }).flush([]);
    firstValueFrom(api.listByCustomer(4));
    http().expectOne({ method: 'GET', url: '/api/account/customer/4' }).flush([]);
    firstValueFrom(api.withdraw(7, 250));
    http().expectOne({ method: 'PUT', url: '/api/account/withdraw/7/250' }).flush({});
    firstValueFrom(api.create({ number: 'N1', balance: 10, customerId: 1 }));
    http().expectOne({ method: 'POST', url: '/api/account/' }).flush({});
  });

  it('ProductApi', () => {
    const api = TestBed.inject(ProductApi);
    firstValueFrom(api.get(5));
    http().expectOne({ method: 'GET', url: '/api/product/5' }).flush({});
    firstValueFrom(api.update({ id: 5, name: 'P', price: 10 }));
    http().expectOne({ method: 'PUT', url: '/api/product/' }).flush({});
    firstValueFrom(api.delete(5));
    http().expectOne({ method: 'DELETE', url: '/api/product/5' }).flush(null);
  });

  it('OrderApi sends only customerId and productIds; accept is PUT /order/{id}', () => {
    const api = TestBed.inject(OrderApi);
    firstValueFrom(api.create({ customerId: 2, productIds: [1, 1, 3] }));
    const create = http().expectOne({ method: 'POST', url: '/api/order/' });
    expect(create.request.body).toEqual({ customerId: 2, productIds: [1, 1, 3] });
    create.flush({});
    firstValueFrom(api.accept(9));
    http().expectOne({ method: 'PUT', url: '/api/order/9' }).flush({});
    firstValueFrom(api.list());
    http().expectOne({ method: 'GET', url: '/api/order/' }).flush([]);
  });
});
