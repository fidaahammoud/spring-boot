// E2E setup step: logs in once as admin (and viewer) and saves the session cookies in .auth/
// so the other e2e tests start already logged in.

import { Page, expect, test as setup } from '@playwright/test';
import { ADMIN, ADMIN_STATE, Credentials, VIEWER, VIEWER_STATE } from './credentials';

/**
 * Signs in through the real login page once and saves the session cookies, so the other tests
 * start logged in (Playwright "setup project", see playwright.config.ts).
 */
async function signIn(page: Page, user: Credentials, state: string): Promise<void> {
  await page.goto('/login');
  await page.getByLabel('Username').fill(user.username);
  await page.getByLabel('Password', { exact: true }).fill(user.password);
  await page.getByRole('button', { name: 'Sign in' }).click();
  await expect(page).toHaveURL(/\/dashboard$/);
  await page.context().storageState({ path: state });
}

setup('sign in as admin', async ({ page }) => {
  expect(ADMIN.password, 'APP_ADMIN_PASSWORD is not set (environment or ../.env)').not.toBe('');
  await signIn(page, ADMIN, ADMIN_STATE);
});

setup('sign in as viewer', async ({ page }) => {
  setup.skip(!VIEWER, 'no read-only user configured');
  await signIn(page, VIEWER!, VIEWER_STATE);
});
