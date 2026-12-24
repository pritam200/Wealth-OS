import type { MouseEvent, ReactNode } from 'react';
import type { LucideIcon } from 'lucide-react';
import { ChevronRight, RotateCw } from 'lucide-react';
import { usePrivacyStore } from '../../store/privacyStore';
import { formatPctSigned } from '../../utils/money';
import { cx } from './cx';
import type { Tone } from './cx';
import { DeltaChip } from './Money';
import { Skeleton } from './Skeleton';
import { Sparkline } from './Sparkline';

/** Legacy shape `{ text, positive }`, or a plain number (percent change; pair with `deltaLabel` for other units). */
export type StatDelta = { text: string; positive: boolean } | number | null;

interface Props {
  label: string;
  value: string;
  Icon: LucideIcon;
  tone?: Tone;
  sub?: string;
  // Most StatTiles show a rupee amount, so masking defaults on — pass false explicitly
  // for non-monetary tiles (counts, percentages of a signal, etc.) that are safe to show.
  sensitive?: boolean;
  /** Change vs a reference period: `{ text: '+2.4%', positive: true }`, or a number (percent) with an optional `deltaLabel`. Always an arrow + sign + colour. */
  delta?: StatDelta;
  /** Text shown for a numeric `delta` instead of the formatted percentage (e.g. `+₹5,120`). */
  deltaLabel?: string;
  /** Recent values for the 56x28 trend line (hidden when the tile is narrower than 200px). */
  spark?: readonly number[];
  /** Makes the whole tile a link; pair with `onClick` for in-app navigation (the default is prevented when `onClick` is set). */
  href?: string;
  onClick?: (e: MouseEvent<HTMLElement>) => void;
  /** Shape-matched skeleton instead of the figure. */
  loading?: boolean;
  /** Load failed: shows "—" (never ₹0) and, with `onRetry`, a retry button. */
  error?: boolean;
  onRetry?: () => void;
  /** Optional trailing content on the right of the tile (badge, action). */
  trailing?: ReactNode;
  className?: string;
}

const MASK = '••••••';

function resolveDelta(delta: StatDelta | undefined, label?: string): { value: number | null; text: string } | null {
  if (delta === undefined) return null;
  if (delta === null) return null;
  if (typeof delta === 'number') return { value: delta, text: label ?? formatPctSigned(delta) };
  return { value: delta.positive ? 1 : -1, text: delta.text };
}

// Icon + label/value KPI tile — the recurring building block for every stat grid in the app
// (net worth summary, holdings totals, FD/RD/loan summaries, dashboard headline numbers).
// Centralizing this one component is what makes every KPI in the app look consistent, and
// is also what lets the global privacy toggle (Topbar eye icon) mask every money figure at
// once instead of leaking whichever screen happens to be open when someone glances over.
export function StatTile({
  label, value, Icon, tone = 'brand', sub, sensitive = true, delta, deltaLabel, spark, href, onClick,
  loading, error, onRetry, trailing, className,
}: Props) {
  const masked = usePrivacyStore(s => s.masked);
  const hide = sensitive && masked;
  const d = resolveDelta(delta, deltaLabel);
  const interactive = !!(href || onClick);

  const body = (
    <>
      <div className="flex items-center gap-2 min-w-0">
        <span className="chip-icon chip-icon-sm" aria-hidden><Icon size={16} /></span>
        <span className="stat-label truncate">{label}</span>
        {interactive && <ChevronRight size={16} aria-hidden className="ml-auto shrink-0 text-gray-600 opacity-0 transition-opacity group-hover:opacity-100 group-focus-visible:opacity-100" />}
      </div>
      {loading ? (
        <div className="space-y-1.5" aria-hidden>
          <Skeleton className="h-6 w-4/5" />
          <Skeleton className="h-3 w-3/5" />
        </div>
      ) : (
        <>
          <div
            className="text-money-md num text-ink whitespace-nowrap overflow-hidden text-ellipsis"
            title={error ? "Couldn't load" : undefined}
          >
            {error ? '—' : hide ? MASK : value}
          </div>
          {error ? (
            <div className="flex items-center gap-1.5 text-xs text-gray-500">
              Couldn&apos;t load
              {onRetry && (
                <button
                  type="button"
                  onClick={e => { e.preventDefault(); e.stopPropagation(); onRetry(); }}
                  aria-label={`Retry ${label}`}
                  className="inline-flex items-center justify-center w-6 h-6 rounded-md text-brand-light hover:bg-surface-hover"
                >
                  <RotateCw size={16} aria-hidden />
                </button>
              )}
            </div>
          ) : (d || sub) && (
            <div className="flex items-center gap-1.5 min-w-0">
              {d && (hide
                ? <span className="text-xs text-gray-500 num">{MASK}</span>
                : <DeltaChip value={d.value} text={d.text} className="shrink-0 !text-xs" />)}
              {sub && <span className="text-xs text-gray-500 truncate">{hide ? MASK : sub}</span>}
            </div>
          )}
        </>
      )}
      {spark && !loading && !error && (
        <Sparkline values={spark} trend={d?.value ?? null} className="kpi-spark" />
      )}
      {trailing && <div className="absolute right-3 top-3">{trailing}</div>}
    </>
  );

  const cls = cx('kpi', `tone-${tone}`, interactive && 'group card-interactive text-left no-underline', className);
  if (href) {
    const follow = (e: MouseEvent<HTMLAnchorElement>) => {
      if (!onClick || e.defaultPrevented || e.button !== 0 || e.metaKey || e.ctrlKey || e.shiftKey || e.altKey) return;
      e.preventDefault();
      onClick(e);
    };
    return <a href={href} onClick={follow} className={cls}>{body}</a>;
  }
  if (onClick) return <button type="button" onClick={onClick} className={cls}>{body}</button>;
  return <div className={cls}>{body}</div>;
}

/** Responsive grid for StatTiles: 2 columns on mobile, `cols` (default 4) from `lg`. */
export function StatGrid({ children, cols = 4, className }: { children: ReactNode; cols?: 2 | 3 | 4 | 5 | 6; className?: string }) {
  const lg = { 2: 'lg:grid-cols-2', 3: 'lg:grid-cols-3', 4: 'lg:grid-cols-4', 5: 'lg:grid-cols-5', 6: 'lg:grid-cols-6' }[cols];
  return <div className={cx('grid grid-cols-1 min-[360px]:grid-cols-2 gap-2 sm:gap-3', lg, className)}>{children}</div>;
}
