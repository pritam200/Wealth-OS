/**
 * Which tabs stay mounted (hidden) after you leave them, so coming back is instant.
 *
 *   pinned  keep for the whole session once visited: the screens people bounce between all day
 *   soft    keep, but only the most recent SOFT_LIMIT of them: heavier, less frequent screens
 *   other   unmounted on leave; they reload from the query cache, so a revisit is still quick
 *
 * Keyed by tab id (not component): ids 7 and 13 share a module but are different screens.
 */
export const PINNED_TABS: readonly number[] = [0, 8, 10, 11, 16, 13, 30];
export const SOFT_TABS: readonly number[] = [6, 7, 12, 17];
export const SOFT_LIMIT = 3;

/**
 * Tabs whose content is one dense data container: they fill the viewport and only that container
 * scrolls. 'always' fills on every screen; 'lg' fills from the lg breakpoint and flows (page
 * scroll) on phones, where side-by-side columns stack.
 */
export const FILL_MODE: Readonly<Record<number, 'always' | 'lg'>> = {
  30: 'always', // Transactions
  14: 'always', // Dividends
  16: 'lg',     // Action Checklist
  25: 'lg',     // Statements
  22: 'lg',     // Reconciliation Center
};

/** Height classes for the element that hosts a tab, so a fill workspace has a definite height to divide. */
export function fillClass(tabId: number): string {
  const mode = FILL_MODE[tabId];
  return mode === 'always' ? 'h-full' : mode === 'lg' ? 'lg:h-full' : '';
}

export type KeepPolicy = 'pinned' | 'soft' | 'other';

export function keepPolicy(tabId: number): KeepPolicy {
  if (PINNED_TABS.includes(tabId)) return 'pinned';
  if (SOFT_TABS.includes(tabId)) return 'soft';
  return 'other';
}

/**
 * Next list of mounted tabs (least recently used first) after `active` became the current tab.
 * The active tab is always kept.
 */
export function nextMounted(prev: readonly number[], active: number): number[] {
  const list = [...prev.filter(id => id !== active), active];
  const soft = list.filter(id => keepPolicy(id) === 'soft');
  const dropSoft = new Set(soft.slice(0, Math.max(0, soft.length - SOFT_LIMIT)));
  return list.filter(id => id === active || (keepPolicy(id) === 'pinned') || (keepPolicy(id) === 'soft' && !dropSoft.has(id)));
}
