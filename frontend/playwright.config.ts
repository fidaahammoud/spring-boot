// Playwright configuration for the e2e tests (browser, base URL, login setup project,
// reports in e2e-results/).

import { defineConfig, devices } from '@playwright/test';
import { ADMIN_STATE } from './e2e/credentials';

/**
 * End-to-end tests of the RUNNING stack: a real Chromium drives the Angular app served by the
 * frontend container, which proxies /api to the Spring Cloud Gateway and the real services.
 * Nothing is mocked. Run with `npm run e2e` (see docs/frontend.md); BASE_URL defaults to the
 * Compose port.
 */
export default defineConfig({
  testDir: './e2e',
  testMatch: '**/*.e2e.ts',
  fullyParallel: false,
  workers: 1,
  retries: 0,
  timeout: 60_000,
  expect: { timeout: 10_000 },
  reporter: [['list']],
  outputDir: './e2e-results',
  use: {
    baseURL: process.env['BASE_URL'] ?? 'http://localhost:4200',
    trace: 'retain-on-failure',
    screenshot: 'only-on-failure',
  },
  // `setup` signs in once (e2e/auth.setup.ts); the other projects start with its saved session.
  projects: [
    { name: 'setup', testMatch: /auth\.setup\.ts$/ },
    {
      name: 'desktop',
      use: {
        ...devices['Desktop Chrome'],
        viewport: { width: 1440, height: 900 },
        storageState: ADMIN_STATE,
      },
      dependencies: ['setup'],
    },
    {
      name: 'mobile',
      use: { ...devices['Pixel 7'], storageState: ADMIN_STATE },
      grep: /@responsive/,
      dependencies: ['setup'],
    },
  ],
});
