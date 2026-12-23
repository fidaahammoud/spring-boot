// E2E (Playwright): login, logout, redirect to /login without a session, and the read-only
// VIEWER role (sees data, no write buttons).

import { expect, test } from '@playwright/test';
import { ADMIN, VIEWER, VIEWER_STATE } from './credentials';
import { RUN } from './support';

/** Sign-in, sign-out and roles. These tests start without a session unless stated otherwise. */
test.describe('authentication', () => {
  test.use({ storageState: { cookies: [], origins: [] } });

  test('without a session every page leads to the login page and back @responsive', async ({
    page,
  }) => {
    await page.goto('/products');
    await expect(page).toHaveURL(/\/login\?returnUrl=%2Fproducts$/);
    await expect(page.getByRole('heading', { name: 'Sign in', level: 1 })).toBeVisible();

    // Empty form: field errors, no request.
    await page.getByRole('button', { name: 'Sign in' }).click();
    await expect(page.getByText('Enter your username.')).toBeVisible();

    // Wrong password (unknown user name, so the real account is never locked).
    await page.getByLabel('Username').fill(`nobody-${RUN}`);
    await page.getByLabel('Password', { exact: true }).fill('wrong');
    await page.getByRole('button', { name: 'Sign in' }).click();
    await expect(page.getByTestId('login-error')).toContainText('Invalid username or password');

    await page.getByLabel('Username').fill(ADMIN.username);
    await page.getByLabel('Password', { exact: true }).fill(ADMIN.password);
    await page.getByRole('button', { name: 'Sign in' }).click();
    await expect(page).toHaveURL(/\/products$/);
    await expect(page.getByRole('heading', { name: 'Products', level: 1 })).toBeVisible();

    // The session cookie is HttpOnly: page scripts cannot read it.
    const cookies = await page.context().cookies();
    expect(cookies.find((c) => c.name === 'SESSION')?.httpOnly).toBe(true);
    expect(await page.evaluate(() => document.cookie)).not.toContain('SESSION');

    // Sign out ends the session on the gateway too.
    await page.getByTestId('user-menu').click();
    await page.getByRole('menuitem', { name: 'Sign out' }).click();
    await expect(page).toHaveURL(/\/login/);
    const me = await page.request.get('/api/auth/me');
    expect(me.status()).toBe(401);
  });

  test.describe('read-only user', () => {
    test.skip(!VIEWER, 'no read-only user configured');
    test.use({ storageState: VIEWER_STATE });

    test('sees the data but no write actions', async ({ page }) => {
      await page.goto('/products');
      await expect(page.getByRole('heading', { name: 'Products', level: 1 })).toBeVisible();
      await expect(page.getByRole('button', { name: 'New product' })).toHaveCount(0);
      await page.goto('/orders/new');
      await expect(page).toHaveURL(/\/dashboard$/);
    });
  });
});
