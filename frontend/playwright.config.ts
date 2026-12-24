import { defineConfig } from '@playwright/test';

// Smoke / visual-audit suite. The API is mocked per test (e2e/fixtures.ts), so only the Vite dev
// server is needed. Uses the system Chrome when present to avoid a browser download.
export default defineConfig({
  testDir: './e2e',
  timeout: 120_000,
  workers: 2,
  reporter: [['list']],
  use: {
    baseURL: process.env.E2E_BASE_URL ?? 'http://localhost:5197',
    channel: process.env.E2E_CHANNEL ?? 'chrome',
  },
  webServer: process.env.E2E_BASE_URL ? undefined : {
    command: 'npx vite --port 5197 --strictPort',
    url: 'http://localhost:5197',
    reuseExistingServer: true,
    timeout: 60_000,
  },
});
