import { ResponsiveContainer } from 'recharts';
import type { ReactElement, ReactNode } from 'react';
import { BarChart3 } from 'lucide-react';
import { cx } from './cx';
import { EmptyState } from './EmptyState';
import { Skeleton } from './Skeleton';
import { useHasBeenVisible } from '../../hooks/useTabVisible';

export interface ChartFrameProps {
  /** Fixed pixel height. A ResponsiveContainer needs a parent with a real size; this is that parent. */
  height?: number;
  loading?: boolean;
  /** When true, render the empty state instead of the chart. */
  empty?: boolean;
  emptyTitle?: ReactNode;
  emptyDescription?: ReactNode;
  /** Text alternative for the chart (charts are images to a screen reader). */
  ariaLabel: string;
  className?: string;
  children: ReactElement;
}

/**
 * Sized wrapper for every recharts chart. `min-w-0` lets it shrink inside flex/grid parents,
 * the explicit height gives ResponsiveContainer something to measure (no "width(0) and height(0)"
 * warnings, no collapsed charts), and loading / empty states keep the card the same size.
 */
export function ChartFrame({ height = 240, loading, empty, emptyTitle = 'No data to chart yet', emptyDescription, ariaLabel, className, children }: ChartFrameProps) {
  const everVisible = useHasBeenVisible();
  if (loading || !everVisible) return <Skeleton className={cx('w-full', className)} style={{ height }} />;
  if (empty) return <EmptyState Icon={BarChart3} title={emptyTitle} description={emptyDescription} className="!py-0 justify-center" />;
  return (
    <div role="img" aria-label={ariaLabel} className={cx('w-full min-w-0', className)} style={{ height }}>
      <ResponsiveContainer width="100%" height="100%" minWidth={0}>{children}</ResponsiveContainer>
    </div>
  );
}
