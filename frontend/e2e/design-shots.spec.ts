import { test } from '@playwright/test';
import fs from 'node:fs';
import path from 'node:path';
import { installMocks, seedAuth } from './fixtures';

/**
 * Visual pass of the high-traffic screens against the mocked API, in light and dark, desktop and phone.
 *   npx playwright test e2e/design-shots.spec.ts
 * DESIGN_OUT overrides the output folder; DESIGN_TABS (comma-separated ids) limits the pages.
 */
const OUT = path.resolve(process.env.DESIGN_OUT ?? '.ui-audit/design-refresh');
const PAGES = [
  { id: 'dashboard', tab: 0 }, { id: 'mutual-funds', tab: 6 }, { id: 'stocks', tab: 13 }, { id: 'cards', tab: 11 },
  { id: 'card-benefits', tab: 31 }, { id: 'review-queue', tab: 19 }, { id: 'reconciliation', tab: 22 },
  { id: 'actions', tab: 16 }, { id: 'wealth', tab: 8 }, { id: 'expenses', tab: 10 }, { id: 'transactions', tab: 30 },
  { id: 'networth', tab: 7 },
].filter(p => !process.env.DESIGN_TABS || process.env.DESIGN_TABS.split(',').includes(String(p.tab)));
const REVIEW_ITEMS = [
  { id: 901, reviewGroup: 'DUPLICATE_SUSPECT', sender: 'alerts@hdfcbank.net', subject: 'You have spent Rs 4,250.00 on HDFC Regalia Gold', proposedType: 'EXPENSE', confidence: 0.62, reviewReason: 'Looks like a transaction already imported from your statement', amount: 4250, transactionDate: '2026-12-10', counterparty: 'Swiggy', status: 'PENDING', createdAt: '2026-12-11T09:12:00' },
  { id: 902, reviewGroup: 'NEEDS_DETAILS', sender: 'noreply@camsonline.com', subject: 'Redemption confirmation - Parag Parikh Flexi Cap', proposedType: 'MF_REDEMPTION', confidence: 0.71, reviewReason: 'Units were found but the amount was not', transactionDate: '2026-12-09', counterparty: 'Parag Parikh Flexi Cap Fund', status: 'PENDING', createdAt: '2026-12-10T18:40:00' },
  { id: 903, reviewGroup: 'UNVERIFIED_SENDER', sender: 'offers@paytm-mail.in', subject: 'Cashback of Rs 150 credited', proposedType: 'INCOME', confidence: 0.48, reviewReason: 'Sender is not a known bank or broker', amount: 150, transactionDate: '2026-12-08', counterparty: 'Paytm', status: 'PENDING', createdAt: '2026-12-08T11:05:00' },
  { id: 904, reviewGroup: 'RETRY_PENDING', sender: 'statements@axisbank.com', subject: 'Your Axis Ace statement is ready', proposedType: 'CARD_STATEMENT', confidence: 0.9, reviewReason: 'Password-protected statement; retrying on next sync', status: 'PENDING', createdAt: '2026-12-07T07:30:00' },
];

const RUNS = [
  { theme: 'light' as const, width: 1440, height: 900, full: true },
  { theme: 'dark' as const, width: 1440, height: 900, full: true },
  { theme: 'light' as const, width: 390, height: 844, full: false },
];

for (const run of RUNS) {
  test(`design shots ${run.theme} @ ${run.width}`, async ({ browser }) => {
    test.setTimeout(240_000);
    const ctx = await browser.newContext({ viewport: { width: run.width, height: run.height }, colorScheme: run.theme, deviceScaleFactor: run.width < 500 ? 2 : 1 });
    const page = await ctx.newPage();
    await seedAuth(page, run.theme);
    await installMocks(page, 'full');
    await page.route(url => url.pathname === '/api/review', route =>
      route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(REVIEW_ITEMS) }));
    fs.mkdirSync(OUT, { recursive: true });
    for (const pg of PAGES) {
      await page.goto(`/?tab=${pg.tab}`, { waitUntil: 'domcontentloaded' });
      await page.waitForLoadState('networkidle').catch(() => {});
      await page.waitForTimeout(1200);
      const file = path.join(OUT, `${pg.id}-${run.theme}-${run.width}.png`);
      if (run.full) {
        // <main> is the scroll container: grow it to its content height so one image shows the whole page.
        const h = await page.evaluate(() => {
          const main = document.querySelector('main') as HTMLElement;
          return Math.min(6000, main.scrollHeight + (window.innerHeight - main.clientHeight));
        });
        await page.setViewportSize({ width: run.width, height: Math.max(run.height, h) });
        await page.waitForTimeout(400);
        await page.screenshot({ path: file });
        await page.setViewportSize({ width: run.width, height: run.height });
      } else {
        await page.screenshot({ path: file });
      }
    }
    await ctx.close();
  });
}
