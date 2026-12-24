import { portfolioApi } from '../api/portfolio';
import { trackingApi } from '../api/tracking';
import { wealthApi } from '../api/wealth';
import { reconciliationApi } from '../api/reconciliation';
import { todaysActionsApi } from '../api/todaysActions';
import { actionsApi } from '../api/actions';
import { useHorizonStore } from '../store/horizonStore';
import { prefetchQuery } from './queryCache';

/**
 * Shared definitions (key + fetcher) of the queries several screens use, so a screen and the
 * prefetcher that warms it for a hover agree on one cache entry.
 */
export interface QueryDef<T> { key: string; fetch: () => Promise<T> }

const def = <T,>(key: string, fetch: () => Promise<T>): QueryDef<T> => ({ key, fetch });

export const Q = {
  trackingSummary: def('/api/tracking/summary', () => trackingApi.getSummary().then(r => r.data)),
  wealthSummary: def('/api/wealth/summary', () => wealthApi.getSummary().then(r => r.data)),
  portfolioList: def('/api/portfolios', () => portfolioApi.list().then(r => r.data)),
  combinedSummary: def('/api/portfolios/combined-summary', () => portfolioApi.getCombinedSummary().then(r => r.data)),
  integrity: def('/api/portfolios/integrity', () => portfolioApi.integrityCheck().then(r => r.data)),
  reconciliation: def('/api/reconciliation/report', () => reconciliationApi.getReport().then(r => r.data)),
  // Reads the horizon at fetch time; screens that change it reload this query.
  todaysActions: def('/api/todays-actions', () => todaysActionsApi.get(useHorizonStore.getState().horizon).then(r => r.data)),
  actionsToday: def('/api/actions/today', () => actionsApi.today().then(r => r.data).catch(() => [])),
} as const;

/** Queries warmed when the user shows intent to open a tab (hover, focus, palette highlight). */
export const TAB_QUERIES: Record<number, ReadonlyArray<QueryDef<unknown>>> = {
  0: [Q.trackingSummary, Q.wealthSummary, Q.portfolioList, Q.integrity, Q.reconciliation],
  8: [Q.trackingSummary, Q.wealthSummary],
  7: [Q.portfolioList, Q.combinedSummary, Q.wealthSummary],
  13: [Q.portfolioList, Q.combinedSummary, Q.wealthSummary],
  16: [Q.todaysActions, Q.actionsToday],
};

export function warmTabQueries(tabId: number): void {
  for (const q of TAB_QUERIES[tabId] ?? []) prefetchQuery(q.key, q.fetch);
}
