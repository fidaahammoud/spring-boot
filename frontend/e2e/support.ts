// E2E helpers shared by the tests: direct API calls, test-data cleanup, unique names (RUN),
// and small page helpers (choose a select option, read a toast, find a stat card).

import { APIRequestContext, Locator, Page, expect } from '@playwright/test';

/** Unique suffix so every run creates its own data and never collides with demo data. */
export const RUN = `${Date.now().toString(36)}`;

/** Direct calls through the same origin as the browser (/api -> Nginx -> gateway). */
export class Api {
  constructor(private readonly request: APIRequestContext) {}

  /**
   * Uses the saved admin session (storageState). Writes echo the XSRF-TOKEN cookie in the
   * X-XSRF-TOKEN header, as Angular does.
   */
  async json<T>(
    method: string,
    path: string,
    data?: unknown,
  ): Promise<{ status: number; body: T }> {
    const { cookies } = await this.request.storageState();
    const xsrf = cookies.find((c) => c.name === 'XSRF-TOKEN')?.value;
    const headers: Record<string, string> = xsrf ? { 'X-XSRF-TOKEN': xsrf } : {};
    const response = await this.request.fetch(`/api${path}`, { method, data, headers });
    const text = await response.text();
    return { status: response.status(), body: (text ? JSON.parse(text) : null) as T };
  }

  async ok<T>(method: string, path: string, data?: unknown): Promise<T> {
    const { status, body } = await this.json<T>(method, path, data);
    expect(status, `${method} ${path}`).toBe(200);
    return body;
  }
}

export interface Ids {
  customers: number[];
  accounts: number[];
  products: number[];
}

/** Deletes what the API allows deleting (orders have no delete endpoint). */
export async function cleanUp(api: Api, ids: Ids): Promise<void> {
  for (const id of ids.accounts) await api.json('DELETE', `/account/${id}`);
  for (const id of ids.customers) await api.json('DELETE', `/customer/${id}`);
  for (const id of ids.products) await api.json('DELETE', `/product/${id}`);
}

/** Opens a mat-select by its label and picks the option whose text contains `option`. */
export async function choose(
  page: Page,
  scope: Page | Locator,
  label: string,
  option: string | RegExp,
): Promise<void> {
  await scope.getByRole('combobox', { name: label }).click();
  await page.getByRole('option', { name: option }).first().click();
}

/** The most recent toast (a new one replaces the previous one, which may still be leaving). */
export function toast(page: Page): Locator {
  return page.locator('mat-snack-bar-container').last();
}

/** A KPI tile by its exact label. */
export function statCard(page: Page, label: string): Locator {
  return page.locator('app-stat-card').filter({ has: page.getByText(label, { exact: true }) });
}

export function idFromUrl(page: Page): number {
  return Number(new URL(page.url()).pathname.split('/').pop());
}
