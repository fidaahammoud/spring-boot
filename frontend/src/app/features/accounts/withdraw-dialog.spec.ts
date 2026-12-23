// Unit tests for the withdraw dialog.

import { TestBed } from '@angular/core/testing';
import { MAT_DIALOG_DATA, MatDialogRef } from '@angular/material/dialog';
import {
  confirmations,
  http,
  problem,
  settle,
  testProviders,
} from '../../../testing/test-providers';
import { Account } from '../../core/models/account';
import { WithdrawDialog } from './withdraw-dialog';

const account: Account = { id: 7, number: '1234567890', balance: 500, customerId: 1 };

describe('WithdrawDialog', () => {
  let close: ReturnType<typeof vi.fn>;

  async function setup() {
    close = vi.fn();
    TestBed.configureTestingModule({
      imports: [WithdrawDialog],
      providers: [
        ...testProviders(),
        { provide: MAT_DIALOG_DATA, useValue: account },
        { provide: MatDialogRef, useValue: { close } },
      ],
    });
    const fixture = TestBed.createComponent(WithdrawDialog);
    await fixture.whenStable();
    const element = fixture.nativeElement as HTMLElement;
    const input = element.querySelector('input') as HTMLInputElement;
    const type = async (value: string) => {
      input.value = value;
      input.dispatchEvent(new Event('input'));
      await settle();
    };
    const submit = async () => {
      (element.querySelector('form') as HTMLFormElement).dispatchEvent(
        new Event('submit', { cancelable: true }),
      );
      await settle();
    };
    return { fixture, element, type, submit };
  }

  afterEach(() => http().verify());

  it('shows the available balance', async () => {
    const { element } = await setup();
    expect(element.querySelector('[data-testid="available-balance"]')?.textContent).toContain(
      '$500',
    );
  });

  it.each([
    ['', 'Amount is required'],
    ['0', 'Amount must be at least 1'],
    ['-20', 'Amount must be at least 1'],
    ['12.5', 'Amount must be a whole number'],
    ['501', 'Not enough funds: the balance is $500'],
  ])('refuses "%s" without calling the API', async (value, message) => {
    const { element, type, submit } = await setup();
    await type(value);
    await submit();
    expect(element.querySelector('mat-error')?.textContent).toContain(message);
    expect(confirmations().asked).toHaveLength(0);
    http().expectNone(() => true);
  });

  it('confirms, withdraws and closes with the updated account', async () => {
    const { type, submit } = await setup();
    await type('500'); // the whole balance is allowed
    await submit();
    expect(confirmations().asked[0].highlight).toBe('$500');
    const request = http().expectOne('/api/account/withdraw/7/500');
    expect(request.request.method).toBe('PUT');
    request.flush({ ...account, balance: 0 });
    expect(close).toHaveBeenCalledWith({ ...account, balance: 0 });
  });

  it('does nothing when the confirmation is declined', async () => {
    const { type, submit } = await setup();
    confirmations().answer = false;
    await type('100');
    await submit();
    http().expectNone('/api/account/withdraw/7/100');
    expect(close).not.toHaveBeenCalled();
  });

  it('explains an insufficient balance answered by the server (409)', async () => {
    const { fixture, element, type, submit } = await setup();
    await type('300');
    await submit();
    const { body, opts } = problem(409, 'Not enough funds: id=7, amount=300');
    http().expectOne('/api/account/withdraw/7/300').flush(body, opts);
    await fixture.whenStable();
    expect(element.querySelector('[role="alert"]')?.textContent).toContain('Insufficient balance');
    expect(close).not.toHaveBeenCalled();
  });
});
