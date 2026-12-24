import { test, expect } from '@playwright/test';
import type { Page } from '@playwright/test';
import { installMocks, seedAuth } from './fixtures';

/** Behaviour checks the screenshot audit cannot make: overlays, focus, keyboard, drawer. */
async function open(page: Page, url: string, viewport = { width: 1440, height: 900 }) {
  await page.setViewportSize(viewport);
  await seedAuth(page, 'dark');
  await installMocks(page, 'full');
  await page.goto(url, { waitUntil: 'domcontentloaded' });
  await page.waitForLoadState('networkidle').catch(() => {});
}

test('account menu opens above page content and closes on Escape', async ({ page }) => {
  await open(page, '/?tab=11');
  await page.getByRole('button', { name: 'Account menu' }).click();
  const menu = page.getByRole('menu', { name: 'Account' });
  await expect(menu).toBeVisible();
  const box = (await menu.boundingBox())!;
  const topmostIsMenu = await page.evaluate(([x, y]) => {
    const el = document.elementFromPoint(x, y);
    return !!el?.closest('[role=menu]');
  }, [box.x + box.width / 2, box.y + box.height / 2]);
  expect(topmostIsMenu).toBe(true);
  await page.keyboard.press('Escape');
  await expect(menu).toBeHidden();
});

test('modal traps focus, closes on Escape and returns focus to its opener', async ({ page }) => {
  await open(page, '/?tab=6');
  const opener = page.getByRole('button', { name: /add mf holding/i });
  await opener.click();
  const dialog = page.getByRole('dialog');
  await expect(dialog).toBeVisible();
  for (let i = 0; i < 25; i++) {
    await page.keyboard.press('Tab');
    expect(await page.evaluate(() => !!document.activeElement?.closest('[role=dialog]'))).toBe(true);
  }
  await page.keyboard.press('Escape');
  await expect(dialog).toBeHidden();
  await expect(opener).toBeFocused();
});

test('destructive actions use the in-app confirmation dialog, not a native prompt', async ({ page }) => {
  let native = 0;
  page.on('dialog', d => { native++; void d.dismiss(); });
  await open(page, '/?tab=10');
  const del = page.getByRole('button', { name: 'Delete' }).first();
  await del.scrollIntoViewIfNeeded();
  await del.click();
  const confirm = page.getByRole('alertdialog');
  await expect(confirm).toBeVisible();
  await confirm.getByRole('button', { name: 'Cancel' }).click();
  await expect(confirm).toBeHidden();
  expect(native).toBe(0);
});

test('mobile bottom bar + More sheet open, navigate and close', async ({ page }) => {
  await open(page, '/?tab=0', { width: 390, height: 844 });
  const bar = page.getByRole('navigation', { name: 'Primary' });
  await expect(bar).toBeVisible();
  await bar.getByRole('button', { name: /more pages/i }).click();
  const sheet = page.getByRole('dialog', { name: /all pages/i });
  await expect(sheet).toBeVisible();
  await sheet.getByRole('link', { name: 'Transactions' }).click();
  await expect(sheet).toBeHidden();
  await expect(page.getByRole('heading', { name: 'Transactions' }).first()).toBeVisible();
  await expect(bar).toBeVisible();
  expect(await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth)).toBeLessThanOrEqual(1);
});

test('command palette: Ctrl+K opens, typing filters, Enter navigates', async ({ page }) => {
  await open(page, '/?tab=0');
  await page.keyboard.press('Control+k');
  const box = page.getByRole('combobox', { name: /search pages and sections/i });
  await expect(box).toBeFocused();
  await box.fill('subscr');
  await page.keyboard.press('Enter');
  await expect(box).toBeHidden();
  await expect(page).toHaveURL(/tab=21/);
});

test('stock search: "/" focuses it and Escape closes the results', async ({ page }) => {
  await open(page, '/?tab=0');
  await page.keyboard.press('/');
  const search = page.getByRole('combobox').first();
  await expect(search).toBeFocused();
  await search.fill('rel');
  await page.keyboard.press('Escape');
  await expect(search).toHaveAttribute('aria-expanded', 'false');
});

test('dashboard widgets degrade independently when one endpoint fails', async ({ page }) => {
  await page.setViewportSize({ width: 1440, height: 900 });
  await seedAuth(page, 'dark');
  await installMocks(page, 'full');
  await page.route(url => url.pathname === '/api/charges/summary', r => r.fulfill({ status: 404, body: '{}' }));
  await page.route(url => url.pathname === '/api/scheduled-investments', r => r.fulfill({ status: 500, body: '{}' }));
  await page.goto('/?tab=0', { waitUntil: 'domcontentloaded' });
  await expect(page.getByText(/banking charges are not available yet/i)).toBeVisible();
  await expect(page.getByText(/could not load your sip schedules/i)).toBeVisible();
  await expect(page.getByRole('heading', { name: 'Recent transactions' })).toBeVisible();
});

test('every route renders without an error boundary', async ({ page }) => {
  for (const tab of [0, 6, 11, 13, 25, 26, 30]) {
    await open(page, `/?tab=${tab}`);
    await expect(page.getByText(/could not display|something went wrong/i)).toHaveCount(0);
  }
});
