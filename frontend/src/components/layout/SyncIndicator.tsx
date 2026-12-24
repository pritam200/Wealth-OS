import { useQueryStore } from '../../data/queryCache';

/**
 * A 2px line under the header that pulses while data that is already on screen is being refreshed
 * in the background. Deliberately quiet: cached content never blanks or shows a spinner.
 */
export function SyncIndicator() {
  const busy = useQueryStore(s => Object.values(s.entries).some(e => e.fetching && e.hasData));
  return (
    <div
      aria-hidden
      data-syncing={busy || undefined}
      className={`h-0.5 shrink-0 transition-opacity duration-300 ${busy ? 'bg-brand/50 animate-pulse opacity-100' : 'opacity-0'}`}
    />
  );
}
