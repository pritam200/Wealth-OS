import { test } from '@playwright/test';
import fs from 'node:fs';
import path from 'node:path';
import { installMocks, seedAuth } from './fixtures';

/**
 * Navigation-shell audit: for each viewport it loads a long page, scrolls the content region to
 * the bottom and records whether the header / bottom bar stayed in the viewport, whether the
 * sidebar needed scrolling, then (after) opens the command palette. Screenshots land in
 * <out>/<phase>/.
 *   NAV_PHASE=before|after NAV_OUT=/some/dir npx playwright test e2e/nav-refactor.spec.ts
 */
const PHASE = process.env.NAV_PHASE ?? 'after';
const OUT = path.resolve(process.env.NAV_OUT ?? '.ui-audit/nav-refactor', PHASE);

const VIEWPORTS = [
  { name: '1440x900', width: 1440, height: 900 },
  { name: '1280x720', width: 1280, height: 720 },
  { name: '390x844', width: 390, height: 844 },
];

const PAGES = [
  { id: 'my-wealth', url: '/?tab=8' },
  { id: 'cards', url: '/?tab=11' },
  { id: 'dashboard', url: '/?tab=0' },
];

for (const vp of VIEWPORTS) {
  for (const pg of PAGES) {
    test(`nav ${pg.id} @ ${vp.name}`, async ({ browser }) => {
      const ctx = await browser.newContext({ viewport: { width: vp.width, height: vp.height }, colorScheme: 'dark' });
      const page = await ctx.newPage();
      await seedAuth(page, 'dark');
      await installMocks(page, 'full');
      await page.goto(pg.url, { waitUntil: 'domcontentloaded' });
      await page.waitForLoadState('networkidle').catch(() => {});
      await page.waitForTimeout(800);
      fs.mkdirSync(OUT, { recursive: true });
      const base = path.join(OUT, `${pg.id}-${vp.name}`);

      await page.screenshot({ path: `${base}-top.png` });

      const scrolled = await page.evaluate(async () => {
        const main = document.querySelector('main') as HTMLElement;
        main.scrollTo({ top: main.scrollHeight, behavior: 'instant' as ScrollBehavior });
        await new Promise(r => setTimeout(r, 200));
        const header = document.querySelector('header')?.getBoundingClientRect();
        const bottom = document.querySelector('nav[aria-label="Primary"]')?.getBoundingClientRect();
        const aside = document.querySelector('aside nav') as HTMLElement | null;
        const vh = window.innerHeight;
        return {
          contentHeight: main.scrollHeight,
          viewportHeight: vh,
          headerTop: header ? Math.round(header.top) : null,
          headerVisible: header ? header.top >= 0 && header.bottom > 0 : null,
          bottomBarVisible: bottom ? bottom.bottom <= vh + 1 && bottom.top < vh : null,
          sidebarScrolls: aside ? aside.scrollHeight > aside.clientHeight + 1 : null,
          sidebarOverflowPx: aside ? aside.scrollHeight - aside.clientHeight : null,
          pageScrolls: document.documentElement.scrollHeight > vh + 1,
        };
      });
      fs.writeFileSync(`${base}.json`, JSON.stringify(scrolled, null, 2));
      await page.screenshot({ path: `${base}-scrolled.png` });

      if (PHASE === 'after' && pg.id === 'my-wealth') {
        await page.evaluate(() => (document.querySelector('main') as HTMLElement).scrollTo({ top: 0 }));
        await page.keyboard.press('Control+k');
        await page.waitForSelector('[role="combobox"]', { timeout: 3000 }).catch(() => {});
        await page.keyboard.type('card');
        await page.waitForTimeout(300);
        await page.screenshot({ path: `${base}-palette.png` });
        await page.keyboard.press('Escape');
        if (vp.width < 768) {
          await page.getByRole('button', { name: /^More/ }).click().catch(() => {});
          await page.waitForTimeout(400);
          await page.screenshot({ path: `${base}-drawer.png` });
        }
      }
      await ctx.close();
    });
  }
}
