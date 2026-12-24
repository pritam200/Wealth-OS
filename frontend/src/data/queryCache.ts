import { create } from 'zustand';

/**
 * A small stale-while-revalidate cache for GET data, backed by zustand so components re-render
 * when an entry changes. It exists so that coming back to a screen shows what was loaded last
 * time immediately and refreshes it quietly in the background, instead of starting from a
 * skeleton every visit.
 *
 *  - entries are keyed by API path + params (see `queryKey`)
 *  - identical requests in flight are shared
 *  - data younger than `staleTime` is served without any request
 *  - `invalidate(prefix)` marks matching entries stale; mounted, visible consumers refetch
 *  - any mutation (non-GET) marks everything stale (wired in api/client.ts), so what a screen
 *    shows after an edit is never older than the edit
 *  - the cache is emptied on login and logout so one user's data never reaches the next
 */
export interface QueryEntry {
  data: unknown;
  hasData: boolean;
  /** HTTP status of the last failed fetch, 0 for a network failure, null when the last fetch worked. */
  error: number | null;
  updatedAt: number;
  stale: boolean;
  fetching: boolean;
}

interface CacheState { entries: Record<string, QueryEntry> }

export const DEFAULT_STALE_MS = 30_000;

export const useQueryStore = create<CacheState>(() => ({ entries: {} }));

const inFlight = new Map<string, Promise<unknown>>();
/** Bumped by every invalidation; a response that started before one is stored but marked stale. */
let epoch = 0;

export function queryKey(path: string, params?: Record<string, unknown> | null): string {
  if (!params) return path;
  const keys = Object.keys(params).filter(k => params[k] !== undefined).sort();
  if (!keys.length) return path;
  return `${path}?${keys.map(k => `${k}=${JSON.stringify(params[k])}`).join('&')}`;
}

const blank: QueryEntry = { data: undefined, hasData: false, error: null, updatedAt: 0, stale: false, fetching: false };

function patch(key: string, change: Partial<QueryEntry>) {
  useQueryStore.setState(s => ({ entries: { ...s.entries, [key]: { ...(s.entries[key] ?? blank), ...change } } }));
}

export function peekQuery<T>(key: string): T | undefined {
  const e = useQueryStore.getState().entries[key];
  return e?.hasData ? (e.data as T) : undefined;
}

export function isFresh(entry: QueryEntry | undefined, staleTime: number, now = Date.now()): boolean {
  return !!entry && entry.hasData && !entry.stale && now - entry.updatedAt < staleTime;
}

export interface FetchOptions { staleTime?: number; force?: boolean }

export function fetchQuery<T>(key: string, fetcher: () => Promise<T>, { staleTime = DEFAULT_STALE_MS, force = false }: FetchOptions = {}): Promise<T> {
  const entry = useQueryStore.getState().entries[key];
  if (!force && isFresh(entry, staleTime)) return Promise.resolve(entry!.data as T);
  const pending = inFlight.get(key);
  if (pending) return pending as Promise<T>;

  const startedAt = epoch;
  patch(key, { fetching: true });
  const p = fetcher()
    .then(data => {
      patch(key, { data, hasData: true, error: null, updatedAt: Date.now(), stale: epoch !== startedAt, fetching: false });
      return data;
    })
    .catch((e: { response?: { status?: number } }) => {
      patch(key, { error: e?.response?.status ?? 0, fetching: false });
      throw e;
    })
    .finally(() => { if (inFlight.get(key) === p) inFlight.delete(key); });
  inFlight.set(key, p);
  return p;
}

/** Warm the cache without subscribing; failures are swallowed (the screen will retry when opened). */
export function prefetchQuery<T>(key: string, fetcher: () => Promise<T>, opts?: FetchOptions): void {
  fetchQuery(key, fetcher, opts).catch(() => {});
}

/** Overwrite a cached value (optimistic updates, or data a mutation already returned). */
export function setQueryData<T>(key: string, updater: T | ((prev: T | undefined) => T)): void {
  const prev = peekQuery<T>(key);
  const data = typeof updater === 'function' ? (updater as (p: T | undefined) => T)(prev) : updater;
  patch(key, { data, hasData: true, error: null, updatedAt: Date.now(), stale: false });
}

/** Mark every entry whose key starts with `prefix` stale. Mounted, visible consumers refetch. */
export function invalidate(prefix: string): void {
  epoch++;
  useQueryStore.setState(s => {
    const entries = { ...s.entries };
    for (const k of Object.keys(entries)) if (k.startsWith(prefix)) entries[k] = { ...entries[k], stale: true };
    return { entries };
  });
}

export function invalidateAll(): void { invalidate(''); }

export function clearQueryCache(): void {
  epoch++;
  inFlight.clear();
  useQueryStore.setState({ entries: {} });
}
