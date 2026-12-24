import type { CSSProperties } from 'react';
import { cx } from './cx';

/** A single grey placeholder block. Size it with Tailwind classes (`h-4 w-32`). */
export function Skeleton({ className, style }: { className?: string; style?: CSSProperties }) {
  return <div className={cx('skeleton', className)} style={style} aria-hidden />;
}

export function SkeletonText({ lines = 3, className }: { lines?: number; className?: string }) {
  return (
    <div className={cx('space-y-2', className)} aria-hidden>
      {Array.from({ length: lines }, (_, i) => (
        <Skeleton key={i} className={cx('h-3', i === lines - 1 ? 'w-2/3' : 'w-full')} />
      ))}
    </div>
  );
}

export function SkeletonCard({ className, lines = 3 }: { className?: string; lines?: number }) {
  return (
    <div className={cx('card space-y-3', className)} aria-hidden>
      <Skeleton className="h-4 w-1/3" />
      <SkeletonText lines={lines} />
    </div>
  );
}

export function SkeletonTable({ rows = 5, cols = 4, className }: { rows?: number; cols?: number; className?: string }) {
  return (
    <div className={cx('space-y-2', className)} aria-hidden>
      {Array.from({ length: rows }, (_, r) => (
        <div key={r} className="grid gap-3" style={{ gridTemplateColumns: `repeat(${cols}, minmax(0, 1fr))` }}>
          {Array.from({ length: cols }, (_, c) => <Skeleton key={c} className="h-5" />)}
        </div>
      ))}
    </div>
  );
}

/** KPI-tile placeholder: label, value and delta line, at the real tile height so nothing jumps when data lands. */
export function SkeletonKpi({ className }: { className?: string }) {
  return (
    <div className={cx('kpi', className)} aria-hidden>
      <Skeleton className="h-3 w-3/5" />
      <Skeleton className="h-6 w-4/5" />
      <Skeleton className="h-3 w-2/5" />
    </div>
  );
}

/** List-row placeholder: 36px avatar, two text bars and a trailing value. */
export function SkeletonRow({ className }: { className?: string }) {
  return (
    <div className={cx('flex items-center gap-3 min-h-[3.5rem] px-1', className)} aria-hidden>
      <Skeleton className="w-9 h-9 rounded-full shrink-0" />
      <div className="flex-1 min-w-0 space-y-1.5"><Skeleton className="h-3.5 w-2/5" /><Skeleton className="h-3 w-3/5" /></div>
      <Skeleton className="h-4 w-16 shrink-0" />
    </div>
  );
}

/** One table row of `cols` cells (first cell is wider, like a name column). Render inside a `<tbody>`. */
export function SkeletonTableRow({ cols = 4, className }: { cols?: number; className?: string }) {
  return (
    <tr className={className} aria-hidden>
      {Array.from({ length: cols }, (_, c) => (
        <td key={c}><Skeleton className={cx('h-4', c === 0 ? 'w-3/5' : 'w-2/5 ml-auto')} /></td>
      ))}
    </tr>
  );
}

/** Chart placeholder at the frame's plot height. */
export function SkeletonChart({ height = 220, className }: { height?: number; className?: string }) {
  return <Skeleton className={cx('w-full rounded-lg', className)} style={{ height }} />;
}

/** Full-page loading shape: header, KPI row, one large block. Announces itself to screen readers. */
export function PageSkeleton({ kpis = 4 }: { kpis?: number }) {
  return (
    <div className="space-y-5" role="status" aria-busy="true" aria-label="Loading">
      <div className="flex items-center gap-3">
        <Skeleton className="w-11 h-11 rounded-xl2" />
        <div className="space-y-2"><Skeleton className="h-5 w-48" /><Skeleton className="h-3 w-72 max-w-full" /></div>
      </div>
      <div className="grid grid-cols-2 lg:grid-cols-4 gap-3">
        {Array.from({ length: kpis }, (_, i) => <SkeletonKpi key={i} />)}
      </div>
      <Skeleton className="h-64 rounded-card" />
    </div>
  );
}
