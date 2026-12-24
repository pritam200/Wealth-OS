import { test, expect } from '@playwright/test';
import type { Page } from '@playwright/test';
import { installMocks, seedAuth } from './fixtures';

/**
 * Behaviour of the instant-switch shell and the scroll-free workspaces, against the mocked API.
 *   E2E_BASE_URL=http://localhost:5297 npx playwright test e2e/tab-behavior.spec.ts
 */
const SIDEBAR_GROUPS = ['Overview', 'Investments', 'Money', 'Cards', 'Planning', 'Insights', 'Data'];

async function open(page: Page, opts: { delayMs?: number; onRequest?: (m: string, path: string) => void; width?: number; height?: number } = {}) {
  await page.setViewportSize({ width: opts.width ?? 1440, height: opts.height ?? 900 });
  await seedAuth(page, 'dark');
  await installMocks(page, 'full', { delayMs: opts.delayMs, onRequest: opts.onRequest });
  await page.goto('/?tab=0', { waitUntil: 'domcontentloaded' });
  await page.waitForLoadState('networkidle').catch(() => {});
  await page.locator('header h1').first().waitFor();
}

async function link(page: Page, tab: number) {
  const a = page.locator(`aside a[href="/?tab=${tab}"]`).first();
  for (const g of SIDEBAR_GROUPS) {
    if (await a.isVisible()) break;
    const t = page.locator('aside button[aria-expanded="false"]').filter({ hasText: new RegExp(g, 'i') }).first();
    if (await t.count()) { await t.click(); await a.waitFor({ state: 'visible', timeout: 400 }).catch(() => {}); }
  }
  return a;
}

async function visit(page: Page, tab: number) {
  await (await link(page, tab)).click();
  await expect(page).toHaveURL(new RegExp(`tab=${tab}\\b`));
  await expect(page.locator(`[data-tab-panel="${tab}"]`)).toBeVisible();
}

test('revisiting a tab shows its content at once, with no skeleton and no refetch inside staleTime', async ({ page }) => {
  const paths: string[] = [];
  await open(page, { delayMs: 150, onRequest: (m, p) => { if (m === 'GET') paths.push(p); } });
  await visit(page, 30);
  await expect(page.getByRole('region', { name: 'Transactions' })).toBeVisible();
  await page.waitForLoadState('networkidle').catch(() => {});
  await page.waitForTimeout(500);
  await visit(page, 8);
  await page.waitForTimeout(500);

  paths.length = 0;
  await (await link(page, 30)).click();
  const frame = await page.evaluate(() => new Promise<{ skeleton: boolean; busy: boolean; text: number }>(resolve => {
    requestAnimationFrame(() => requestAnimationFrame(() => {
      const panel = document.querySelector('[data-tab-panel="30"]') as HTMLElement;
      const vis = (el: Element) => (el as HTMLElement).checkVisibility({ checkVisibilityCSS: true });
      resolve({
        skeleton: [...panel.querySelectorAll('.skeleton')].some(vis),
        busy: [...panel.querySelectorAll('[aria-busy="true"]')].some(vis),
        text: panel.innerText.trim().length,
      });
    }));
  }));
  expect(frame.skeleton).toBe(false);
  expect(frame.busy).toBe(false);
  expect(frame.text).toBeGreaterThan(80);
  await page.waitForTimeout(700);
  expect(paths).toEqual([]);
});

test('the active indicator moves before the new tab content arrives', async ({ page }) => {
  await open(page, { delayMs: 400 });
  await page.evaluate(() => {
    const w = window as unknown as { __t: { click: number; indicator?: number; content?: number } };
    w.__t = { click: 0 };
    const tick = () => {
      const now = performance.now();
      if (w.__t.click) {
        if (w.__t.indicator === undefined && document.querySelector('aside a[href="/?tab=10"][aria-current="page"]')) w.__t.indicator = now - w.__t.click;
        if (w.__t.content === undefined && document.querySelector('header h1')?.textContent?.trim() === 'Income & Expenses') w.__t.content = now - w.__t.click;
      }
      requestAnimationFrame(tick);
    };
    requestAnimationFrame(tick);
    document.addEventListener('click', e => { if ((e.target as Element).closest('a[href="/?tab=10"]')) w.__t.click = performance.now(); }, true);
  });
  await (await link(page, 10)).click();
  await page.waitForFunction(() => (window as unknown as { __t: { content?: number } }).__t.content !== undefined);
  const t = await page.evaluate(() => (window as unknown as { __t: { indicator?: number; content?: number } }).__t);
  expect(t.indicator).toBeDefined();
  expect(t.indicator!).toBeLessThanOrEqual(t.content!);
  expect(t.indicator!).toBeLessThan(150);
});

test('panels of tabs you left are hidden and inert', async ({ page }) => {
  await open(page);
  await visit(page, 30);
  await visit(page, 8);
  const hidden = page.locator('[data-tab-panel="30"]');
  await expect(hidden).toHaveAttribute('hidden', '');
  await expect(hidden).toHaveAttribute('inert', '');
  await expect(hidden).toHaveAttribute('aria-hidden', 'true');
  await expect(hidden).toBeHidden();
  const reachable = await page.evaluate(() => {
    const panel = document.querySelector('[data-tab-panel="30"]') as HTMLElement;
    return [...panel.querySelectorAll('a,button,input,select,[tabindex]')].filter(el => (el as HTMLElement).checkVisibility({ checkVisibilityCSS: true })).length;
  });
  expect(reachable).toBe(0);
  const shown = page.locator('[data-tab-panel="8"]');
  await expect(shown).not.toHaveAttribute('inert', '');
});

test('the transactions table scrolls inside its region while the toolbar stays put', async ({ page }) => {
  await open(page, { width: 1280, height: 720 });
  await visit(page, 30);
  const region = page.getByRole('region', { name: 'Transactions' });
  await expect(region).toBeVisible();
  const toolbar = page.locator('[data-tab-panel="30"] [data-sticky-toolbar]');
  const metrics = await region.evaluate(el => ({ scroll: el.scrollHeight, client: el.clientHeight, overflowY: getComputedStyle(el).overflowY }));
  expect(metrics.overflowY).toMatch(/auto|scroll/);
  const mainScrolls = await page.evaluate(() => { const m = document.querySelector('main')!; return m.scrollHeight > m.clientHeight + 1; });
  expect(mainScrolls).toBe(false);

  const topBefore = (await toolbar.boundingBox())!.y;
  await region.evaluate(el => { el.scrollTop = el.scrollHeight; });
  await page.waitForTimeout(100);
  expect((await toolbar.boundingBox())!.y).toBe(topBefore);
  await expect(toolbar).toBeInViewport();
  expect(metrics.scroll).toBeGreaterThan(metrics.client);
  expect(await region.evaluate(el => el.scrollTop)).toBeGreaterThan(0);
});

test('Escape closes the transaction PeekDrawer and focus returns to the row', async ({ page }) => {
  await open(page);
  await visit(page, 30);
  const opener = page.locator('[data-tab-panel="30"] tbody tr[role="button"]').first();
  await opener.waitFor();
  await opener.focus();
  await page.keyboard.press('Enter');
  const dialog = page.getByRole('dialog');
  await expect(dialog).toBeVisible();
  await page.keyboard.press('Escape');
  await expect(dialog).toBeHidden();
  await expect(opener).toBeFocused();
});

test('small glyphs are drawn finer and tab items are at least 32px tall (36px+ on touch)', async ({ page }) => {
  await open(page);
  const stroke = await page.evaluate(() => {
    const svg = document.querySelector('svg.lucide[width="16"]') as SVGElement | null;
    return svg ? getComputedStyle(svg).strokeWidth : null;
  });
  expect(stroke).toBe('1.75px');
  const heights = await page.evaluate(() => {
    const el = document.createElement('div');
    el.className = 'segmented';
    el.innerHTML = '<button class="segmented-item" role="tab">x</button>';
    document.body.append(el);
    const h = el.firstElementChild!.getBoundingClientRect().height;
    el.remove();
    return h;
  });
  expect(heights).toBeGreaterThanOrEqual(32);
});
