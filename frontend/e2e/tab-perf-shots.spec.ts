import { test } from '@playwright/test';
import fs from 'node:fs';
import path from 'node:path';
import { installMocks, seedAuth } from './fixtures';

/** Screenshots of the scroll-free workspaces (top and scrolled) for before/after comparison. */
const PHASE = process.env.TAB_PHASE ?? 'after';
const OUT = path.resolve(process.env.TAB_OUT ?? '.ui-audit/tab-perf', PHASE);
const VIEWPORTS = [
  { name: '1440x900', width: 1440, height: 900 },
  { name: '1280x720', width: 1280, height: 720 },
  { name: '390x844', width: 390, height: 844 },
];
const PAGES = [
  { id: 'transactions', tab: 30 }, { id: 'dividends', tab: 14 }, { id: 'actions', tab: 16 },
  { id: 'charges', tab: 26 }, { id: 'mutual-funds', tab: 6 }, { id: 'expenses', tab: 10 }, { id: 'dashboard', tab: 0 },
  { id: 'statements', tab: 25 }, { id: 'reconciliation', tab: 22 }, { id: 'wealth', tab: 8 },
];

for (const vp of VIEWPORTS) {
  test(`workspace shots @ ${vp.name}`, async ({ browser }) => {
    test.setTimeout(180_000);
    const ctx = await browser.newContext({ viewport: { width: vp.width, height: vp.height }, colorScheme: 'dark' });
    const page = await ctx.newPage();
    await seedAuth(page, 'dark');
    await installMocks(page, 'full');
    fs.mkdirSync(OUT, { recursive: true });
    const metrics: Record<string, unknown> = {};
    for (const pg of PAGES) {
      await page.goto(`/?tab=${pg.tab}`, { waitUntil: 'domcontentloaded' });
      await page.waitForLoadState('networkidle').catch(() => {});
      await page.waitForTimeout(900);
      await page.screenshot({ path: path.join(OUT, `${pg.id}-${vp.name}.png`) });
      metrics[pg.id] = await page.evaluate(async () => {
        const main = document.querySelector('main') as HTMLElement;
        const header = document.querySelector('header')!.getBoundingClientRect();
        const regions = [...main.querySelectorAll<HTMLElement>('[data-scroll-region], .table-scroll')]
          .filter(r => r.checkVisibility?.() ?? true)
          .map(r => ({ scrollable: r.scrollHeight > r.clientHeight + 1, h: Math.round(r.clientHeight) }));
        const mainScrolls = main.scrollHeight > main.clientHeight + 1;
        const tb = main.querySelector<HTMLElement>('[data-sticky-toolbar]');
        const region = regions.find(r => r.scrollable);
        const el = [...main.querySelectorAll<HTMLElement>('[data-scroll-region], .table-scroll')].find(r => r.scrollHeight > r.clientHeight + 1 && (r.checkVisibility?.() ?? true));
        let toolbarStaysTop: boolean | null = null;
        if (tb && el) {
          el.scrollTop = el.scrollHeight;
          await new Promise(r => setTimeout(r, 120));
          toolbarStaysTop = tb.getBoundingClientRect().top >= header.bottom - 1 && tb.getBoundingClientRect().bottom <= window.innerHeight;
        }
        return { mainScrolls, mainOverflowPx: main.scrollHeight - main.clientHeight, contentHeight: main.scrollHeight, regionsScrollable: regions.filter(r => r.scrollable).length, firstRegionH: region?.h ?? null, toolbarStaysTop };
      });
      await page.screenshot({ path: path.join(OUT, `${pg.id}-${vp.name}-region-scrolled.png`) });
    }
    fs.writeFileSync(path.join(OUT, `workspaces-${vp.name}.json`), JSON.stringify(metrics, null, 2));
    await ctx.close();
  });
}
