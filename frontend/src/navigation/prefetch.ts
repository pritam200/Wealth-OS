import { findTab } from './registry';
import { PINNED_TABS } from './keepAlive';
import { warmTabQueries } from '../data/queries';

type Preloadable = { preload?: () => Promise<unknown> };

const chunkRequested = new Set<number>();

/** Fetch just the code of a tab so opening it never waits on the network. */
export function preloadTabChunk(tabId: number): Promise<unknown> {
  const comp = findTab(tabId)?.component as Preloadable | undefined;
  chunkRequested.add(tabId);
  return comp?.preload?.().catch(() => undefined) ?? Promise.resolve();
}

/**
 * Get a tab ready before the click: its code, and the data its first screen needs. Safe to call
 * repeatedly (hover, focus, palette highlight): chunks load once and queries are deduped and
 * served from cache while fresh.
 */
export function prefetchTab(tabId: number): void {
  void preloadTabChunk(tabId);
  warmTabQueries(tabId);
}

/** After first paint, quietly load the code of the screens people use all day. */
export function preloadPinnedTabsWhenIdle(): () => void {
  type Idle = (cb: () => void, opts?: { timeout: number }) => number;
  const ric: Idle = (window as unknown as { requestIdleCallback?: Idle }).requestIdleCallback
    ?? ((cb: () => void) => window.setTimeout(cb, 1500));
  const handle = ric(() => { PINNED_TABS.forEach(id => { if (!chunkRequested.has(id)) void preloadTabChunk(id); }); }, { timeout: 4000 });
  return () => {
    const cancel = (window as unknown as { cancelIdleCallback?: (h: number) => void }).cancelIdleCallback;
    if (cancel) cancel(handle); else window.clearTimeout(handle);
  };
}
