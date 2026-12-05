import { defineConfig } from '@playwright/test';

const baseURL = process.env.JENKINS_BASE_URL ?? 'http://127.0.0.1:8080';

export default defineConfig({
  testDir: './tests',
  timeout: 120_000,
  expect: { timeout: 30_000 },
  fullyParallel: false,
  workers: 1,
  // One retry in CI absorbs remaining infrastructure hiccups (shared test Jenkins); Playwright
  // still reports such tests as "flaky" in the HTML/JUnit output, so they stay visible.
  retries: process.env.CI ? 1 : 0,
  reporter: process.env.CI
    ? [['list'], ['junit', { outputFile: 'test-results/junit.xml' }], ['html', { open: 'never' }]]
    : [['list'], ['html', { open: 'never' }]],
  use: {
    baseURL,
    trace: 'retain-on-failure',
    screenshot: 'only-on-failure',
    ignoreHTTPSErrors: true,
    // Avoid stale run-detail HTML after POST (CI / reverse proxies sometimes cache GET).
    launchOptions: {
      args: ['--disable-http-cache'],
    },
  },
});
