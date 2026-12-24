import { test, expect } from '@playwright/test';
import AxeBuilder from '@axe-core/playwright';
import { installMocks, seedAuth } from './fixtures';

/**
 * Accessibility gate: axe-core on the main pages in both themes, colour contrast included.
 * Fails on any `serious` / `critical` violation (WCAG 2.0/2.1 A + AA) that is not in KNOWN below.
 *
 * KNOWN is the baseline of issues that predate the Ink & Indigo tokens and live in files owned by later
 * phases (Phase 1b shell, Phase 2 pages). It can only shrink: delete an entry when its owner fixes it.
 * Run `A11Y_STRICT=1 npx playwright test e2e/a11y.spec.ts` for the zero-tolerance gate (the Phase 3 target).
 */
const STRICT = process.env.A11Y_STRICT === '1';

const PAGES = [
  { id: 'dashboard', url: '/?tab=0' },
  { id: 'stocks-holdings', url: '/?tab=13' },
  { id: 'transactions', url: '/?tab=30' },
  { id: 'cards', url: '/?tab=11' },
  { id: 'data-sync', url: '/?tab=15' },
  { id: 'settings', url: '/?tab=18' },
];

/** Rules known to fail today, with the file that has to change. */
const SHELL = { 'label-content-name-mismatch': 'Topbar: "Open quick navigation" / "Account menu" aria-labels do not contain the visible text (Phase 1b)' };
const KNOWN: Record<string, Record<string, string>> = {
  dashboard: { ...SHELL },
  'stocks-holdings': {
    ...SHELL,
    'color-contrast': 'Tab7RiskMatrix: secondary text uses text-gray-700 (a non-text token, 3.6:1); use gray-600 (Phase 2.2)',
  },
  transactions: {
    ...SHELL,
    'color-contrast': 'Transactions: group / secondary text on gray-700 (Phase 2.4)',
  },
  cards: { ...SHELL, 'select-name': 'Tab11Cards: card <select> has no accessible name (Phase 2.7)' },
  'data-sync': { ...SHELL },
  settings: { ...SHELL, label: 'Settings: a date input has no accessible label (Phase 2.9)' },
};

for (const theme of ['light', 'dark'] as const) {
  for (const p of PAGES) {
    test(`${p.id} has no new serious or critical axe violations (${theme})`, async ({ page }) => {
      await page.emulateMedia({ colorScheme: theme });
      await page.setViewportSize({ width: 1440, height: 900 });
      await seedAuth(page, theme);
      await installMocks(page, 'full');
      await page.goto(p.url, { waitUntil: 'domcontentloaded' });
      await page.waitForLoadState('networkidle').catch(() => {});
      await page.waitForTimeout(900);

      const results = await new AxeBuilder({ page })
        .withTags(['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa'])
        .analyze();

      const known = STRICT ? {} : KNOWN[p.id] ?? {};
      const blocking = results.violations.filter(v => v.impact === 'serious' || v.impact === 'critical');
      for (const v of blocking.filter(v => known[v.id])) {
        test.info().annotations.push({ type: 'known-a11y', description: `${v.id} (${v.nodes.length}) - ${known[v.id]}` });
      }
      const fresh = blocking
        .filter(v => !known[v.id])
        .map(v => `${v.impact} ${v.id} (${v.nodes.length}): ${v.nodes.slice(0, 3).map(n => n.target.join(' ')).join(' | ')}`);
      expect(fresh, `axe violations on ${p.id} (${theme})`).toEqual([]);
    });
  }
}
