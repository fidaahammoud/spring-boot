// E2E (Playwright): main business flows in a real browser against the running stack
// (products, customers, accounts, withdrawals, order create/accept). Run: npm run e2e.

import { expect, test } from '@playwright/test';
import { Api, Ids, RUN, choose, cleanUp, idFromUrl, statCard, toast } from './support';

/**
 * Full business flows through the browser against the real backend. Each test creates its own
 * customers/accounts/products (suffix RUN) and deletes them afterwards.
 */
test.describe('Commerce Console against the live stack', () => {
  let api: Api;
  const ids: Ids = { customers: [], accounts: [], products: [] };

  test.beforeEach(({ request }) => {
    api = new Api(request);
  });

  test.afterAll(async ({ request }) => {
    await cleanUp(new Api(request), ids);
  });

  test('shell, dashboard and gateway status @responsive', async ({ page, request }) => {
    const local = new Api(request);
    const [customers, orders] = await Promise.all([
      local.ok<unknown[]>('GET', '/customer/'),
      local.ok<{ status: string }[]>('GET', '/order/'),
    ]);
    const consoleErrors: string[] = [];
    page.on('console', (msg) => msg.type() === 'error' && consoleErrors.push(msg.text()));

    await page.goto('/');
    await expect(page).toHaveURL(/\/dashboard$/);
    await expect(page).toHaveTitle('Dashboard · Commerce Console');
    await expect(
      page
        .getByRole('status')
        .filter({ hasText: 'API online' })
        .or(page.locator('.api-status[data-status="up"]')),
    ).toBeVisible();
    // Figures computed from the real endpoints.
    await expect(statCard(page, 'Customers')).toContainText(String(customers.length));
    await expect(statCard(page, 'Orders')).toContainText(String(orders.length));
    await expect(page.getByRole('heading', { name: 'Order status' })).toBeVisible();
    expect(consoleErrors).toEqual([]);
  });

  test('deep links and unknown routes', async ({ page }) => {
    await page.goto('/customers');
    await expect(page.getByRole('heading', { name: 'Customers', level: 1 })).toBeVisible();
    await page.goto('/nowhere');
    await expect(page.getByText('Page not found')).toBeVisible();
    await page.goto('/orders/99999999');
    await expect(page.getByRole('alert')).toContainText('Order 99999999 not found');
  });

  test('product CRUD with validation and search', async ({ page }) => {
    await page.goto('/products');
    await page.getByRole('button', { name: 'New product' }).first().click();
    const dialog = page.getByRole('dialog');
    await dialog.getByLabel('Name').fill('   ');
    await dialog.getByLabel('Price').fill('-5');
    await dialog.getByRole('button', { name: 'Create product' }).click();
    await expect(dialog.getByText('Name must not be blank')).toBeVisible();
    await expect(dialog.getByText('Price must be at least 0')).toBeVisible();

    await dialog.getByLabel('Name').fill(`E2E Lamp ${RUN}`);
    await dialog.getByLabel('Price').fill('1250');
    await dialog.getByRole('button', { name: 'Create product' }).click();
    await expect(toast(page)).toContainText(`Product “E2E Lamp ${RUN}” created`);

    await page.getByLabel('Search by name or id').fill(`lamp ${RUN}`);
    const row = page.getByRole('row', { name: new RegExp(`E2E Lamp ${RUN}`) });
    await expect(row).toContainText('$1,250');
    const created = (await api.ok<{ id: number; name: string }[]>('GET', '/product/')).find(
      (p) => p.name === `E2E Lamp ${RUN}`,
    )!;
    ids.products.push(created.id);

    await row.getByRole('button', { name: /Actions for/ }).click();
    await page.getByRole('menuitem', { name: 'Edit' }).click();
    await page.getByRole('dialog').getByLabel('Price').fill('1300');
    await page.getByRole('dialog').getByRole('button', { name: 'Save changes' }).click();
    await expect(toast(page)).toContainText('updated');
    await expect(row).toContainText('$1,300');
    expect((await api.ok<{ price: number }>('GET', `/product/${created.id}`)).price).toBe(1300);

    await row.getByRole('button', { name: /Actions for/ }).click();
    await page.getByRole('menuitem', { name: 'Delete' }).click();
    await page.getByRole('alertdialog').getByRole('button', { name: 'Delete' }).click();
    await expect(toast(page)).toContainText('deleted');
    expect((await api.json('GET', `/product/${created.id}`)).status).toBe(404);
    ids.products.pop();
  });

  test('customer, account, withdrawal and deletion rules', async ({ page }) => {
    // Create the customer through the UI.
    await page.goto('/customers');
    await page.getByRole('button', { name: 'New customer' }).first().click();
    const dialog = page.getByRole('dialog');
    await dialog.getByLabel('Full name').fill(`E2E Customer ${RUN}`);
    await choose(page, dialog, 'Customer type', 'REGULAR');
    await dialog.getByRole('button', { name: 'Create customer' }).click();
    await expect(page).toHaveURL(/\/customers\/\d+$/);
    const customerId = idFromUrl(page);
    ids.customers.push(customerId);
    await expect(
      page.getByRole('heading', { name: `E2E Customer ${RUN}`, level: 1 }),
    ).toBeVisible();

    // Open an account from the customer page.
    await page.getByRole('button', { name: 'Open account' }).click();
    const accountDialog = page.getByRole('dialog');
    await expect(accountDialog.getByRole('combobox', { name: 'Owner' })).toContainText(
      `E2E Customer ${RUN}`,
    );
    await accountDialog.getByLabel('Account number').fill(`E2E-${RUN}`);
    await accountDialog.getByLabel('Opening balance').fill('1000');
    await accountDialog.getByRole('button', { name: 'Open account' }).click();
    await expect(toast(page)).toContainText(`Account E2E-${RUN} opened`);
    const [account] = await api.ok<{ id: number; balance: number }[]>(
      'GET',
      `/account/customer/${customerId}`,
    );
    ids.accounts.push(account.id);
    expect(account.balance).toBe(1000);

    // Duplicate account number: 409 shown on the field.
    await page.getByRole('button', { name: 'Open account' }).click();
    await page.getByRole('dialog').getByLabel('Account number').fill(`E2E-${RUN}`);
    await page.getByRole('dialog').getByRole('button', { name: 'Open account' }).click();
    await expect(page.getByRole('dialog').locator('mat-error')).toContainText(`E2E-${RUN}`);
    await page.getByRole('dialog').getByRole('button', { name: 'Cancel' }).click();

    // A customer with accounts cannot be deleted: the button is disabled, the API refuses too.
    await expect(page.getByRole('button', { name: 'Delete' })).toBeDisabled();
    const refused = await api.json<{ detail: string }>('DELETE', `/customer/${customerId}`);
    expect(refused.status).toBe(409);

    // Withdrawal from the account page.
    await page.getByRole('link', { name: new RegExp(`E2E-${RUN}`) }).click();
    await expect(page.getByTestId('balance')).toHaveText('$1,000');
    await page.getByRole('button', { name: 'Withdraw' }).click();
    const withdraw = page.getByRole('dialog').filter({ hasText: 'Withdraw money' });
    await withdraw.getByLabel('Amount').fill('1500');
    await withdraw.getByRole('button', { name: 'Withdraw' }).click();
    await expect(withdraw.getByText('Not enough funds: the balance is $1,000')).toBeVisible();
    await withdraw.getByLabel('Amount').fill('-1');
    await withdraw.getByRole('button', { name: 'Withdraw' }).click();
    await expect(withdraw.getByText('Amount must be at least 1')).toBeVisible();
    await withdraw.getByLabel('Amount').fill('250');
    await expect(withdraw).toContainText('Balance after withdrawal: $750');
    await withdraw.getByRole('button', { name: 'Withdraw' }).click();
    const confirm = page.getByRole('alertdialog');
    await expect(confirm).toContainText('$250');
    await confirm.getByRole('button', { name: 'Withdraw' }).click();
    await expect(toast(page)).toContainText('New balance: $750');
    await expect(page.getByTestId('balance')).toHaveText('$750');
    expect((await api.ok<{ balance: number }>('GET', `/account/${account.id}`)).balance).toBe(750);

    // Insufficient balance decided by the server: the balance drops while the dialog is open.
    await page.getByRole('button', { name: 'Withdraw' }).click();
    await page.getByRole('dialog').getByLabel('Amount').fill('700');
    await api.ok('PUT', `/account/withdraw/${account.id}/600`); // someone else withdraws
    await page.getByRole('dialog').getByRole('button', { name: 'Withdraw' }).click();
    await page.getByRole('alertdialog').getByRole('button', { name: 'Withdraw' }).click();
    await expect(page.getByRole('dialog').getByRole('alert')).toContainText('Insufficient balance');
    await page.getByRole('dialog').getByRole('button', { name: 'Cancel' }).click();
    expect((await api.ok<{ balance: number }>('GET', `/account/${account.id}`)).balance).toBe(150);
  });

  test('order lifecycle: create, accept, repeated acceptance, rejection', async ({ page }) => {
    // Test data through the API: one product, one funded customer, one poor customer.
    const product = await api.ok<{ id: number }>('POST', '/product/', {
      name: `E2E Desk ${RUN}`,
      price: 1000,
    });
    ids.products.push(product.id);
    const rich = await api.ok<{ id: number }>('POST', '/customer/', {
      name: `E2E Rich ${RUN}`,
      type: 'VIP',
    });
    const poor = await api.ok<{ id: number }>('POST', '/customer/', {
      name: `E2E Poor ${RUN}`,
      type: 'NEW',
    });
    ids.customers.push(rich.id, poor.id);
    const richAccount = await api.ok<{ id: number }>('POST', '/account/', {
      number: `E2E-R-${RUN}`,
      balance: 10000,
      customerId: rich.id,
    });
    const poorAccount = await api.ok<{ id: number }>('POST', '/account/', {
      number: `E2E-P-${RUN}`,
      balance: 100,
      customerId: poor.id,
    });
    ids.accounts.push(richAccount.id, poorAccount.id);

    // 1. Create through the form: 2 x desk for the VIP customer.
    await page.goto(`/orders/new?customerId=${rich.id}`);
    await expect(page.getByRole('combobox', { name: 'Customer' })).toContainText(`E2E Rich ${RUN}`);
    await expect(page.getByText(`E2E-R-${RUN}`)).toBeVisible();
    await page.getByTestId('submit-order').click(); // no product yet: refused client-side
    await expect(page.getByText('Choose a product')).toBeVisible();
    await choose(page, page.getByTestId('order-line').first(), 'Product', `E2E Desk ${RUN}`);
    await page.getByTestId('order-line').first().getByLabel('Qty').fill('2');
    await expect(page.getByTestId('subtotal')).toHaveText('$2,000');
    await page.getByTestId('submit-order').click();
    await expect(page).toHaveURL(/\/orders\/\d+$/);
    const orderId = idFromUrl(page);
    const created = await api.ok<{
      status: string;
      price: number;
      accountId: number;
      productIds: number[];
    }>('GET', `/order/${orderId}`);
    expect(created.status).toBe('ACCEPTED');
    expect(created.productIds).toEqual([product.id, product.id]);
    expect(created.accountId).toBe(richAccount.id);
    expect(created.price).toBe(1800); // VIP 10 %, no completed order yet: computed by order-service
    await expect(page.getByTestId('order-price')).toHaveText('$1,800');
    await expect(page.getByText('Discount applied')).toBeVisible();
    await expect(page.locator('app-order-status-badge').first()).toContainText('Awaiting payment');

    // 2. Accept: confirmation, withdrawal, DONE.
    await page.getByRole('button', { name: 'Accept and pay' }).click();
    await expect(page.getByRole('alertdialog')).toContainText('$1,800');
    await page.getByRole('alertdialog').getByRole('button', { name: 'Accept and pay' }).click();
    await expect(toast(page)).toContainText(`Order #${orderId} paid and completed`);
    await expect(page.locator('app-order-status-badge').first()).toContainText('Completed');
    await expect(page.getByRole('button', { name: 'Accept and pay' })).toHaveCount(0);
    expect((await api.ok<{ balance: number }>('GET', `/account/${richAccount.id}`)).balance).toBe(
      8200,
    );

    // 3. Repeated acceptance: the page still shows ACCEPTED while the order was paid elsewhere.
    const second = await api.ok<{ id: number; status: string; price: number }>('POST', '/order/', {
      customerId: rich.id,
      productIds: [product.id],
    });
    expect(second.status).toBe('ACCEPTED');
    expect(second.price).toBe(890); // VIP 10 % + 1 completed order (loyalty 1 %)
    await page.goto(`/orders/${second.id}`);
    await expect(page.getByRole('button', { name: 'Accept and pay' })).toBeVisible();
    await api.ok('PUT', `/order/${second.id}`); // accepted from another client
    await page.getByRole('button', { name: 'Accept and pay' }).click();
    await page.getByRole('alertdialog').getByRole('button', { name: 'Accept and pay' }).click();
    await expect(toast(page)).toContainText('its status is DONE');
    await expect(page.locator('app-order-status-badge').first()).toContainText('Completed');
    expect((await api.ok<{ balance: number }>('GET', `/account/${richAccount.id}`)).balance).toBe(
      8200 - 890,
    ); // paid once

    // 4. Rejection: the poor customer cannot pay.
    await page.goto(`/orders/new?customerId=${poor.id}`);
    await expect(page.getByRole('combobox', { name: 'Customer' })).toContainText(`E2E Poor ${RUN}`);
    await choose(page, page.getByTestId('order-line').first(), 'Product', `E2E Desk ${RUN}`);
    await page.getByTestId('submit-order').click();
    await expect(page).toHaveURL(/\/orders\/\d+$/);
    await expect(toast(page)).toContainText('was rejected');
    await expect(page.locator('app-order-status-badge').first()).toContainText('Rejected');
    await expect(page.getByTestId('order-price')).toHaveText('Not priced');
    await expect(page.getByRole('button', { name: 'Accept and pay' })).toHaveCount(0);
    const rejected = await api.json<{ status: number }>('PUT', `/order/${idFromUrl(page)}`);
    expect(rejected.status).toBe(409);

    // 5. The list filters and shows the new orders.
    await page.goto(`/orders?customerId=${rich.id}`);
    await expect(page.getByRole('row', { name: new RegExp(`#${orderId}`) })).toContainText(
      'Completed',
    );

    // 6. Invalid requests are refused by the backend with problem details.
    const unknownProduct = await api.json<{ detail: string }>('POST', '/order/', {
      customerId: rich.id,
      productIds: [99999999],
    });
    expect(unknownProduct.status).toBe(422);
    expect(unknownProduct.body.detail).toContain('Unknown product ids');
    expect(
      (await api.json('POST', '/order/', { customerId: rich.id, productIds: [] })).status,
    ).toBe(400);
  });
});
