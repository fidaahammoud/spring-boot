// E2E (Playwright): what the UI shows when a backend is down (account-service or the gateway
// stopped). Only runs when OUTAGE=... is set.

import { expect, test } from '@playwright/test';
import { ADMIN } from './credentials';
import { Api } from './support';

/**
 * Dependency failures. Run only when the harness stopped a container first:
 *   OUTAGE=account-service  (docker compose stop account-service)
 *   OUTAGE=gateway          (docker compose stop gateway-service)
 */
const outage = process.env['OUTAGE'];

test.describe('backend unavailability', () => {
  test.skip(!outage, 'set OUTAGE to run');

  test('account-service down: customer page and order creation degrade with a 503 explanation', async ({
    page,
    request,
  }) => {
    test.skip(outage !== 'account-service');
    await page.goto('/customers/1');
    // customer-service answers 503 for withAccounts; the page falls back to the plain customer.
    await expect(page.getByRole('heading', { name: 'John Scott', level: 1 })).toBeVisible();
    await expect(page.getByRole('alert')).toContainText('Service unavailable');

    await page.goto('/accounts');
    await expect(page.getByRole('alert')).toContainText(
      /Service unavailable|Unexpected server error/,
    );

    const order = await new Api(request).json<{ detail: string }>('POST', '/order/', {
      customerId: 1,
      productIds: [1],
    });
    expect(order.status).toBe(503);
  });

  test('gateway down: the UI still loads and sign-in explains that the API is unavailable', async ({
    page,
  }) => {
    test.skip(outage !== 'gateway');
    // The session cannot be confirmed without the gateway: the console asks to sign in again.
    await page.goto('/orders');
    await expect(page).toHaveURL(/\/login/);
    await page.getByLabel('Username').fill(ADMIN.username);
    await page.getByLabel('Password', { exact: true }).fill(ADMIN.password);
    await page.getByRole('button', { name: 'Sign in' }).click();
    await expect(page.getByTestId('login-error')).toContainText(
      'The API gateway is not reachable',
    );
  });
});
