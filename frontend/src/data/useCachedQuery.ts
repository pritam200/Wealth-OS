import { useCallback, useEffect, useRef } from 'react';
import { DEFAULT_STALE_MS, fetchQuery, useQueryStore } from './queryCache';
import { useTabVisible } from '../hooks/useTabVisible';

export interface CachedQuery<T> {
  data: T | null;
  /** True only on a cold load: nothing cached yet and a request is (about to be) outstanding. */
  isLoading: boolean;
  /** A background refresh is running while `data` is already on screen. */
  isFetching: boolean;
  /** HTTP status (0 = network) when the load failed and there is nothing cached to show; else null. */
  error: number | null;
  /** Fetch now, ignoring staleTime. Resolves when the data landed; never rejects. */
  reload: () => Promise<void>;
}

export interface CachedQueryOptions {
  staleTime?: number;
  /** Pass false to hold the request (e.g. until an id is known). */
  enabled?: boolean;
  /** While a different key (next page, another filter) loads cold, keep showing the previous key's data. */
  keepPrevious?: boolean;
}

/**
 * Read GET data through the shared cache. Cached data renders immediately; if it is older than
 * `staleTime` it is refreshed in the background. A screen that is kept alive but hidden does not
 * request anything until it is shown again.
 */
export function useCachedQuery<T>(key: string | null, fetcher: () => Promise<T>, opts: CachedQueryOptions = {}): CachedQuery<T> {
  const { staleTime = DEFAULT_STALE_MS, enabled = true, keepPrevious = false } = opts;
  const visible = useTabVisible();
  const entry = useQueryStore(s => (key === null ? undefined : s.entries[key]));
  const fetcherRef = useRef(fetcher);
  fetcherRef.current = fetcher;
  const active = enabled && visible && key !== null;
  const stale = entry?.stale ?? false;

  useEffect(() => {
    if (!active || key === null) return;
    fetchQuery(key, () => fetcherRef.current(), { staleTime }).catch(() => {});
  }, [active, key, staleTime, stale]);

  const reload = useCallback(async () => {
    if (key === null) return;
    try { await fetchQuery(key, () => fetcherRef.current(), { force: true }); } catch { /* surfaced through `error` */ }
  }, [key]);

  const hasData = !!entry?.hasData;
  const previous = useRef<T | null>(null);
  if (hasData) previous.current = entry!.data as T;
  const shown: T | null = hasData ? (entry!.data as T) : keepPrevious ? previous.current : null;
  return {
    data: shown,
    isLoading: enabled && key !== null && shown === null && !hasData && entry?.error == null,
    isFetching: !!entry?.fetching || (keepPrevious && !hasData && enabled && entry?.error == null),
    error: hasData || shown !== null ? null : entry?.error ?? null,
    reload,
  };
}
