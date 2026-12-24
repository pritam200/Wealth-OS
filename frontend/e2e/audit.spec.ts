import { test } from '@playwright/test';
import fs from 'node:fs';
import path from 'node:path';
import { installMocks, seedAuth } from './fixtures';
import type { MockMode } from './fixtures';

/**
 * Visual-regression audit. For every route x viewport it loads the page against mocked API data,
 * screenshots it, and records console errors, failed requests and horizontal overflow.
 * Run:  AUDIT_PHASE=after npx playwright test e2e/audit.spec.ts
 * Output: .ui-audit/<phase>/<route>/<viewport>.png and .ui-audit/<phase>/results.json
 */
const PHASE = process.env.AUDIT_PHASE ?? 'after';
const MODE = (process.env.AUDIT_MODE ?? 'full') as MockMode;
const THEME = (process.env.AUDIT_THEME ?? 'dark') as 'dark' | 'light';
const OUT = path.resolve(process.env.AUDIT_OUT ?? `.ui-audit/${PHASE}${MODE === 'full' ? '' : '-' + MODE}${THEME === 'light' ? '-light' : ''}`);

export const VIEWPORTS = [
  { name: '1920x1080', width: 1920, height: 1080 },
  { name: '1440x900', width: 1440, height: 900 },
  { name: '1366x768', width: 1366, height: 768 },
  { name: '1280x800', width: 1280, height: 800 },
  { name: '1024x768', width: 1024, height: 768 },
  { name: '768x1024', width: 768, height: 1024 },
  { name: '390x844', width: 390, height: 844 },
  { name: '375x812', width: 375, height: 812 },
];

export const ROUTES: Array<{ id: string; url: string }> = [
  { id: 'dashboard', url: '/?tab=0' },
  { id: 'card-benefits', url: '/?tab=31' },
  { id: 'market-trends', url: '/?tab=1' },
  { id: 'stock-insights', url: '/?tab=2' },
  { id: 'market-forecast', url: '/?tab=3' },
  { id: 'price-projections', url: '/?tab=4' },
  { id: 'news', url: '/?tab=5' },
  { id: 'mutual-funds', url: '/?tab=6' },
  { id: 'net-worth-risk', url: '/?tab=7' },
  { id: 'my-wealth', url: '/?tab=8' },
  { id: 'ai-advisor', url: '/?tab=9' },
  { id: 'income-expenses', url: '/?tab=10' },
  { id: 'cards', url: '/?tab=11' },
  { id: 'planning', url: '/?tab=12' },
  { id: 'stocks-holdings', url: '/?tab=13' },
  { id: 'dividends', url: '/?tab=14' },
  { id: 'data-sync', url: '/?tab=15' },
  { id: 'action-checklist', url: '/?tab=16' },
  { id: 'household-plan', url: '/?tab=17' },
  { id: 'settings', url: '/?tab=18' },
  { id: 'needs-review', url: '/?tab=19' },
  { id: 'cash-flow', url: '/?tab=20' },
  { id: 'subscriptions', url: '/?tab=21' },
  { id: 'reconciliation', url: '/?tab=22' },
  { id: 'data-platform', url: '/?tab=23' },
  { id: 'setup-checklist', url: '/?tab=24' },
  { id: 'statements', url: '/?tab=25' },
  { id: 'banking-charges', url: '/?tab=26' },
  { id: 'transactions', url: '/?tab=30' },
  { id: 'stock-detail', url: '/stock/RELIANCE' },
];

const only = process.env.AUDIT_ROUTES?.split(',');
const onlyVp = process.env.AUDIT_VIEWPORTS?.split(',');
const routes = only ? ROUTES.filter(r => only.includes(r.id)) : ROUTES;
const viewports = onlyVp ? VIEWPORTS.filter(v => onlyVp.includes(v.name)) : VIEWPORTS;

interface Result {
  route: string; viewport: string; pageScrollOverflowPx: number; overflowing: string[];
  consoleErrors: string[]; failedRequests: string[]; unmocked: string[];
}

function record(r: Result) {
  const dir = path.join(OUT, 'results');
  fs.mkdirSync(dir, { recursive: true });
  fs.writeFileSync(path.join(dir, `${r.route}__${r.viewport}.json`), JSON.stringify(r));
}

for (const route of routes) {
  for (const vp of viewports) {
    test(`${route.id} @ ${vp.name}`, async ({ browser }) => {
      const ctx = await browser.newContext({ viewport: { width: vp.width, height: vp.height }, colorScheme: THEME, deviceScaleFactor: 1 });
      const page = await ctx.newPage();
      await seedAuth(page, THEME);
      await installMocks(page, MODE);
      const consoleErrors: string[] = [];
      const failedRequests: string[] = [];
      const unmocked: string[] = [];
      page.on('console', m => {
        const text = m.text();
        if (m.type() === 'error' && !/Failed to load resource/.test(text)) consoleErrors.push(text.slice(0, 300));
        else if (m.type() === 'warning' && /width\(-?\d+\)|height\(-?\d+\)|ResponsiveContainer/i.test(text)) consoleErrors.push('chart sizing: ' + text.slice(0, 200));
      });
      page.on('pageerror', e => consoleErrors.push('pageerror: ' + e.message.slice(0, 300)));
      page.on('response', r => {
        const u = new URL(r.url());
        if (!u.pathname.startsWith('/api/')) return;
        if (r.status() === 404) unmocked.push(u.pathname);
        else if (r.status() >= 400 && MODE !== 'error') failedRequests.push(`${r.status()} ${u.pathname}`);
      });
      await page.goto(route.url, { waitUntil: 'domcontentloaded' });
      await page.waitForLoadState('networkidle').catch(() => {});
      await page.waitForTimeout(900);

      if (await page.locator('vite-error-overlay').count()) consoleErrors.push('vite-error-overlay present (build error)');
      const metrics = await page.evaluate(() => {
        const vw = document.documentElement.clientWidth;
        const bad: string[] = [];
        const inScroller = (el: Element) => {
          for (let p = el.parentElement; p && p !== document.body && p.tagName !== 'MAIN'; p = p.parentElement) {
            const o = getComputedStyle(p).overflowX;
            if (o === 'auto' || o === 'scroll' || o === 'hidden') return true;
          }
          return false;
        };
        const mainEl = document.querySelector('main');
        document.querySelectorAll('body *').forEach(el => {
          const r = el.getBoundingClientRect();
          if (r.width === 0 || r.height === 0) return;
          const cs = getComputedStyle(el);
          if (cs.position === 'fixed' && r.right <= vw + 1) return;
          const limit = mainEl && mainEl.contains(el) ? mainEl.getBoundingClientRect().right : vw;
          if (r.right > limit + 2 && !inScroller(el)) {
            bad.push(`${el.tagName.toLowerCase()}.${String(el.className).split(' ').slice(0, 3).join('.')} right=${Math.round(r.right)}`);
          }
        });
        // Content wider than its own scroll box == a clipped container (main region, cards).
        const clipped: string[] = [];
        document.querySelectorAll('main, .card, .card-elevated, .panel, [role=dialog]').forEach(el => {
          const e = el as HTMLElement;
          const o = getComputedStyle(e).overflowX;
          if (o === 'hidden' && e.scrollWidth > e.clientWidth + 2) {
            clipped.push(`CLIPPED ${e.tagName.toLowerCase()}.${String(e.className).split(' ').slice(0, 3).join('.')} sw=${e.scrollWidth} cw=${e.clientWidth}`);
          }
        });
        const main = document.querySelector('main') as HTMLElement | null;
        const mainOverflow = main ? main.scrollWidth - main.clientWidth : 0;
        return { pageOverflow: Math.max(document.documentElement.scrollWidth - vw, mainOverflow), bad: [...bad.slice(0, 8), ...clipped.slice(0, 6)] };
      });

      const dir = path.join(OUT, route.id);
      fs.mkdirSync(dir, { recursive: true });
      await page.screenshot({ path: path.join(dir, `${vp.name}.png`) });
      if (vp.name === '1440x900' || vp.name === '390x844') {
        await page.addStyleTag({ content: 'html,body,#root,#root>div{height:auto!important;min-height:0!important;overflow:visible!important} main{overflow:visible!important;height:auto!important} aside{height:auto!important;min-height:100vh}' });
        await page.waitForTimeout(250);
        await page.screenshot({ path: path.join(dir, `${vp.name}-full.png`), fullPage: true });
      }
      record({
        route: route.id, viewport: vp.name, pageScrollOverflowPx: metrics.pageOverflow, overflowing: metrics.bad,
        consoleErrors, failedRequests, unmocked: [...new Set(unmocked)],
      });
      await ctx.close();
    });
  }
}
