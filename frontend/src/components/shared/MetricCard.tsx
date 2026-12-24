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

export interface MetricCardProps {
  label: string;
  value: ReactNode;
  Icon?: LucideIcon;
  tone?: Tone;
  /**
   * Change since a reference point. `{ text, positive }` is the original shape (`positive` drives colour AND the
   * arrow, so it is never colour-only; `null` = unchanged). A number is a percent change, shown as `▲ +1.24%`
   * unless `deltaLabel` supplies other text.
   */
  delta?: { text: string; positive: boolean | null } | number | null;
  deltaLabel?: string;
  sub?: ReactNode;
  /** Mask the value with the global privacy toggle (default for money). */
  sensitive?: boolean;
  onClick?: (e: MouseEvent<HTMLElement>) => void;
  /** Makes the card a link; pair with `onClick` for in-app navigation. */
  href?: string;
  /** Recent values for the 56x28 trend line (hidden when the card is narrower than 200px). */
  spark?: readonly number[];
  /** Shape-matched skeleton instead of the figure. */
  loading?: boolean;
  /** Load failed: shows "—" (never ₹0) and, with `onRetry`, a retry button. */
  error?: boolean;
  onRetry?: () => void;
  /** Extra content under the value (split bar). Lifts the 96px height cap. */
  footer?: ReactNode;
  className?: string;
}

const MASK = '••••••';

function resolveDelta(delta: MetricCardProps['delta'], label?: string): { value: number | null; text: string } | null {
  if (delta == null) return null;
  if (typeof delta === 'number') return { value: delta, text: label ?? formatPctSigned(delta) };
  return { value: delta.positive === null ? 0 : delta.positive ? 1 : -1, text: delta.text };
}

/** Headline number for dashboards: label, large value, optional delta chip and supporting line. */
export function MetricCard({
  label, value, Icon, tone = 'brand', delta, deltaLabel, sub, sensitive = true, onClick, href, spark,
  loading, error, onRetry, footer, className,
}: MetricCardProps) {
  const masked = usePrivacyStore(s => s.masked);
  const hide = sensitive && masked;
  const d = resolveDelta(delta, deltaLabel);
  const interactive = !!(href || onClick);

  const body = (
    <>
      <div className="flex items-center gap-2 min-w-0">
        {Icon && <span className="chip-icon chip-icon-sm" aria-hidden><Icon size={16} /></span>}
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
          <div className="text-money-md num text-ink whitespace-nowrap overflow-hidden text-ellipsis" title={error ? "Couldn't load" : undefined}>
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
            <div className="flex items-center gap-2 min-w-0 text-xs">
              {d && (hide
                ? <span className="text-gray-500 num">{MASK}</span>
                : <DeltaChip value={d.value} text={d.text} className="shrink-0 !text-xs" />)}
              {sub && <span className="text-gray-500 truncate">{hide ? MASK : sub}</span>}
            </div>
          )}
        </>
      )}
      {spark && !loading && !error && <Sparkline values={spark} trend={d?.value ?? null} className="kpi-spark" />}
      {footer}
    </>
  );

  const cls = cx('kpi min-w-0 text-left', `tone-${tone}`, !!footer && '!max-h-none', interactive && 'group card-interactive no-underline', className);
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
