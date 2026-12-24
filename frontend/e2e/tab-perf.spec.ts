import { test, expect } from '@playwright/test';
import type { Page } from '@playwright/test';
import fs from 'node:fs';
import path from 'node:path';
import { installMocks, seedAuth } from './fixtures';

/**
 * Click-to-paint timing for tab switches, with a 120 ms artificial API latency (the real database
 * is remote). For each click it records:
 *   indicatorMs  click -> the clicked link carries aria-current="page"
 *   paintMs      click -> URL is on the tab, no visible skeleton / spinner / aria-busy, and real content on screen
 *   gets         API GETs issued between the click and the end of the visit
 * First visits and revisits are reported separately.
 *   TAB_PHASE=before|after TAB_OUT=<dir> npx playwright test e2e/tab-perf.spec.ts
 */
const PHASE = process.env.TAB_PHASE ?? 'after';
const OUT = path.resolve(process.env.TAB_OUT ?? '.ui-audit/tab-perf', PHASE);
const SEQUENCE = [8, 10, 11, 16, 30, 0, 8, 10, 11, 16, 30, 0, 8, 11];
const VIEWPORTS = [
  { name: '1440x900', width: 1440, height: 900 },
  { name: '390x844', width: 390, height: 844 },
];

declare global {
  interface Window { __navProbe: unknown; __navDone: unknown[] }
}

async function installProbe(page: Page) {
  await page.addInitScript(() => {
    const TITLES = { 0: 'Dashboard', 8: 'My Wealth', 10: 'Income & Expenses', 11: 'Cards & Rewards', 16: 'Action Checklist', 30: 'Transactions' } as Record<number, string>;
    type Probe = { t0: number; tab: number; indicator?: number; paint?: number; settled?: number; inflightAtClick: number };
    const w = window as unknown as { __navProbe: Probe | null; __navDone: unknown[]; __inflight: number };
    w.__navProbe = null; w.__navDone = []; w.__inflight = 0;
    const origSend = XMLHttpRequest.prototype.send;
    XMLHttpRequest.prototype.send = function (...args) {
      w.__inflight++;
      this.addEventListener('loadend', () => { w.__inflight--; }, { once: true });
      return origSend.apply(this, args as []);
    };
    const visible = (el: Element) => (el as HTMLElement).checkVisibility?.({ checkVisibilityCSS: true }) ?? (el as HTMLElement).offsetParent !== null;
    let quietSince = 0;
    const tick = () => {
      const p = w.__navProbe;
      const now = performance.now();
      if (p) {
        if (p.indicator === undefined && document.querySelector(`a[href="/?tab=${p.tab}"][aria-current="page"]`)) p.indicator = now - p.t0;
        const h1 = document.querySelector('header h1')?.textContent?.trim();
        const onTab = new URLSearchParams(location.search).get('tab') === String(p.tab) && h1 === TITLES[p.tab];
        const main = document.querySelector('main');
        if (onTab && main) {
          const busy = [...main.querySelectorAll('.skeleton, [aria-busy="true"], .animate-spin')].some(visible);
          const text = (main as HTMLElement).innerText.trim().length;
          const ready = !busy && text > 80;
          if (ready && p.paint === undefined) p.paint = now - p.t0;
          if (ready && w.__inflight === 0) {
            if (!quietSince) quietSince = now;
            if (now - quietSince > 120) {
              p.settled = quietSince - p.t0;
              w.__navDone.push({ ...p });
              w.__navProbe = null;
              quietSince = 0;
            }
          } else quietSince = 0;
        }
      }
      requestAnimationFrame(tick);
    };
    requestAnimationFrame(tick);
    document.addEventListener('click', e => {
      const a = (e.target as Element).closest?.('a[href^="/?tab="]');
      if (!a) return;
      const tab = Number(new URL((a as HTMLAnchorElement).href).searchParams.get('tab'));
      w.__navProbe = { t0: performance.now(), tab, inflightAtClick: w.__inflight };
    }, true);
  });
}

async function go(page: Page, tab: number, mobile: boolean) {
  const link = page.locator(`${mobile ? 'nav[aria-label="Primary"]' : 'aside'} a[href="/?tab=${tab}"]`).first();
  if (!(await link.isVisible())) {
    if (mobile) {
      await page.getByRole('button', { name: /more pages/i }).click();
      await page.getByRole('dialog', { name: /all pages/i }).getByRole('link', { name: new RegExp('^') }).first().waitFor();
      const sheetLink = page.getByRole('dialog', { name: /all pages/i }).locator(`a[href="/?tab=${tab}"]`);
      await sheetLink.click();
    } else {
      for (const g of ['Overview', 'Investments', 'Money', 'Cards', 'Planning', 'Insights', 'Data']) {
        if (await link.isVisible()) break;
        const t = page.locator('aside button[aria-expanded="false"]').filter({ hasText: new RegExp(g, 'i') }).first();
        if (await t.count()) { await t.click(); await link.waitFor({ state: 'visible', timeout: 500 }).catch(() => {}); }
      }
      await link.click();
    }
  } else {
    await link.click();
  }
  await page.waitForFunction(() => window.__navDone.length > 0, null, { timeout: 15000 });
  const done = await page.evaluate(() => { const d = window.__navDone.pop(); window.__navDone = []; return d; }) as { tab: number; indicator?: number; paint: number; settled: number };
  return done;
}

for (const vp of VIEWPORTS) {
  test(`tab switch timing @ ${vp.name}`, async ({ browser }) => {
    test.setTimeout(100_000);
    const ctx = await browser.newContext({ viewport: { width: vp.width, height: vp.height }, colorScheme: 'dark' });
    const page = await ctx.newPage();
    let gets = 0;
    await seedAuth(page, 'dark');
    await installMocks(page, 'full', { delayMs: 120, onRequest: m => { if (m === 'GET') gets++; } });
    await installProbe(page);
    await page.goto('/?tab=0', { waitUntil: 'domcontentloaded' });
    await page.waitForLoadState('networkidle').catch(() => {});
    await page.waitForTimeout(1500);
    const mobile = vp.width < 768;
    const seen = new Set<number>([0]);
    const rows: Array<{ tab: number; kind: 'first' | 'revisit'; indicatorMs: number | null; paintMs: number; settledMs: number; gets: number }> = [];
    for (const tab of SEQUENCE) {
      const before = gets;
      const r = await go(page, tab, mobile);
      await page.waitForTimeout(400);
      rows.push({ tab, kind: seen.has(tab) ? 'revisit' : 'first', indicatorMs: r.indicator ?? null, paintMs: Math.round(r.paint), settledMs: Math.round(r.settled), gets: gets - before });
      seen.add(tab);
    }
    const median = (xs: number[]) => { const s = [...xs].sort((a, b) => a - b); return s.length ? s[Math.floor(s.length / 2)] : null; };
    const summary = {
      viewport: vp.name,
      revisitMedianPaintMs: median(rows.filter(r => r.kind === 'revisit').map(r => r.paintMs)),
      firstMedianPaintMs: median(rows.filter(r => r.kind === 'first').map(r => r.paintMs)),
      firstMedianSettledMs: median(rows.filter(r => r.kind === 'first').map(r => r.settledMs)),
      revisitMedianSettledMs: median(rows.filter(r => r.kind === 'revisit').map(r => r.settledMs)),
      revisitMedianIndicatorMs: median(rows.filter(r => r.kind === 'revisit' && r.indicatorMs !== null).map(r => r.indicatorMs as number)),
      revisitGets: rows.filter(r => r.kind === 'revisit').reduce((n, r) => n + r.gets, 0),
      rows,
    };
    fs.mkdirSync(OUT, { recursive: true });
    fs.writeFileSync(path.join(OUT, `timing-${vp.name}.json`), JSON.stringify(summary, null, 2));
    expect(rows.length).toBe(SEQUENCE.length);
    await ctx.close();
  });
}
