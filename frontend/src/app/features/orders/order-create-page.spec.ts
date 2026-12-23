// Unit tests for the new order page.

import { FormArray, FormControl, FormGroup } from '@angular/forms';
import { ComponentFixture, TestBed } from '@angular/core/testing';
import { Router } from '@angular/router';
import {
  http,
  notifications,
  problem,
  settle,
  testProviders,
} from '../../../testing/test-providers';
import { OrderCreatePage } from './order-create-page';

const customers = [
  { id: 1, name: 'John Scott', type: 'NEW', accounts: [] },
  { id: 2, name: 'Adam Smith', type: 'REGULAR', accounts: [] },
];
const products = [
  { id: 1, name: 'Test1', price: 1000 },
  { id: 3, name: 'Test3', price: 2000 },
];

describe('OrderCreatePage', () => {
  let fixture: ComponentFixture<OrderCreatePage>;
  let page: OrderCreatePage;
  // Protected members are reached through this typed view in tests only.
  let view: {
    form: FormGroup<{
      customerId: FormControl<number | null>;
      lines: FormArray<
        FormGroup<{ productId: FormControl<number | null>; quantity: FormControl<number | null> }>
      >;
    }>;
    submit(): void;
    addLine(): void;
    subtotal(): number;
    submitError(): { status: number; detail: string } | null;
  };
  let navigate: ReturnType<typeof vi.spyOn>;

  beforeEach(async () => {
    TestBed.configureTestingModule({ imports: [OrderCreatePage], providers: testProviders() });
    navigate = vi.spyOn(TestBed.inject(Router), 'navigate').mockResolvedValue(true);
    fixture = TestBed.createComponent(OrderCreatePage);
    fixture.componentRef.setInput('customerId', '2');
    page = fixture.componentInstance;
    view = page as unknown as typeof view;
    await settle();
    http().expectOne('/api/customer/').flush(customers);
    http().expectOne('/api/product/').flush(products);
    await settle();
    // Customer 2 prefilled from ?customerId=2: its accounts and order history are loaded.
    http()
      .expectOne('/api/account/customer/2')
      .flush([{ id: 4, number: 'A-4', balance: 50000, customerId: 2 }]);
    http().expectOne('/api/order/').flush([]);
    await settle();
  });

  afterEach(() => http().verify());

  it('prefills the customer from the query string and shows the accounts', () => {
    expect(view.form.controls.customerId.value).toBe(2);
    expect((fixture.nativeElement as HTMLElement).textContent).toContain('A-4');
  });

  it('does not submit an incomplete order', async () => {
    view.submit(); // no product chosen
    await settle();
    http().expectNone('/api/order/');
    expect(view.form.controls.lines.at(0).controls.productId.touched).toBe(true);
  });

  it('refuses invalid quantities', async () => {
    view.form.controls.lines.at(0).setValue({ productId: 1, quantity: 0 });
    view.submit();
    view.form.controls.lines.at(0).setValue({ productId: 1, quantity: 1.5 });
    view.submit();
    await settle();
    http().expectNone('/api/order/');
  });

  it('sends one product id per unit and opens the created order', async () => {
    view.form.controls.lines.at(0).setValue({ productId: 1, quantity: 2 });
    view.addLine();
    view.form.controls.lines.at(1).setValue({ productId: 3, quantity: 1 });
    await settle();
    expect(view.subtotal()).toBe(4000); // catalog prices only, for reference
    view.submit();
    const request = http().expectOne({ method: 'POST', url: '/api/order/' });
    expect(request.request.body).toEqual({ customerId: 2, productIds: [1, 1, 3] });
    request.flush({
      id: 50,
      status: 'ACCEPTED',
      price: 3800,
      customerId: 2,
      accountId: 4,
      productIds: [1, 1, 3],
    });
    await fixture.whenStable();
    expect(notifications().messages[0]).toEqual({
      kind: 'success',
      text: 'Order #50 created: $3,800 awaiting payment',
    });
    expect(navigate).toHaveBeenCalledWith(['/orders', 50]);
  });

  it('reports a REJECTED order as such', async () => {
    view.form.controls.lines.at(0).setValue({ productId: 3, quantity: 1 });
    view.submit();
    http()
      .expectOne('/api/order/')
      .flush({
        id: 51,
        status: 'REJECTED',
        price: 0,
        customerId: 2,
        accountId: null,
        productIds: [3],
      });
    await fixture.whenStable();
    expect(notifications().messages[0].kind).toBe('info');
    expect(notifications().messages[0].text).toContain('rejected');
  });

  it('shows the server error (422 unknown product) and allows a retry', async () => {
    view.form.controls.lines.at(0).setValue({ productId: 3, quantity: 1 });
    view.submit();
    const { body, opts } = problem(422, 'Unknown product ids: [3]');
    http().expectOne('/api/order/').flush(body, opts);
    await fixture.whenStable();
    expect(view.submitError()?.status).toBe(422);
    expect(
      (fixture.nativeElement as HTMLElement).querySelector('[role="alert"]')?.textContent,
    ).toContain('Unknown product ids: [3]');
    expect(navigate).not.toHaveBeenCalled();
  });
});
