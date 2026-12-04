// implements: [AC58, T24] — E2E tegen de echte backend (stack.sh up); één worker want de flows delen één praktijk
import { defineConfig } from '@playwright/test';

export default defineConfig({
  testDir: 'e2e',
  testMatch: '**/*.spec.ts',
  fullyParallel: false,
  workers: 1,
  retries: 0,
  timeout: 90_000,
  expect: { timeout: 15_000 },
  reporter: [['list'], ['junit', { outputFile: 'build/test-results/e2e-junit.xml' }]],
  use: { baseURL: process.env.E2E_BASE_URL ?? 'http://localhost:4300', locale: 'nl-NL', timezoneId: 'Europe/Amsterdam', trace: 'off', screenshot: 'off' },
  projects: [{ name: 'chromium', use: { browserName: 'chromium' } }],
});
