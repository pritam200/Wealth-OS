import { useCachedQuery } from '../../data/useCachedQuery';

export interface LoadState<T> {
  data: T | null;
  /** True only on a cold load (nothing cached yet); a background refresh never sets it. */
  loading: boolean;
  /** A refresh is running behind data that is already shown. */
  refreshing?: boolean;
  /** HTTP status when the request failed with a response, 0 for a network failure, null when ok. */
  error: number | null;
  reload: () => void;
}

/**
 * One independent request per dashboard widget: a slow or failing endpoint degrades only its own
 * card, and a failure is reported as a failure, never as empty data. Backed by the shared query
 * cache, so coming back to the dashboard shows the last numbers at once and refreshes them quietly.
 */
export function useLoad<T>(key: string, fetcher: () => Promise<T>): LoadState<T> {
  const q = useCachedQuery<T>(key, fetcher);
  return { data: q.data, loading: q.isLoading, refreshing: q.isFetching && q.data !== null, error: q.error, reload: () => { void q.reload(); } };
}
