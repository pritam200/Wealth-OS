import type { ReactNode } from 'react';
import { ChevronLeft, ChevronRight } from 'lucide-react';
import { cx } from './cx';

/** Wrapping toolbar for search + filters. Children are laid out with consistent gaps and wrap instead of overflowing. */
export function FilterBar({ children, className, ariaLabel = 'Filters' }: { children: ReactNode; className?: string; ariaLabel?: string }) {
  return (
    <div role="group" aria-label={ariaLabel} className={cx('flex flex-wrap items-end gap-2.5', className)}>
      {children}
    </div>
  );
}

const MONTHS = ['January', 'February', 'March', 'April', 'May', 'June', 'July', 'August', 'September', 'October', 'November', 'December'];

export interface MonthPickerProps {
  year: number;
  /** 1-12 */
  month: number;
  onChange: (next: { year: number; month: number }) => void;
  /** Latest selectable month (defaults to the current month). */
  max?: { year: number; month: number };
  className?: string;
}

/** Previous / next month stepper with a readable label. */
export function MonthPicker({ year, month, onChange, max, className }: MonthPickerProps) {
  const now = new Date();
  const limit = max ?? { year: now.getFullYear(), month: now.getMonth() + 1 };
  const atMax = year > limit.year || (year === limit.year && month >= limit.month);
  const step = (d: number) => {
    const idx = year * 12 + (month - 1) + d;
    onChange({ year: Math.floor(idx / 12), month: (idx % 12) + 1 });
  };
  return (
    <div className={cx('inline-flex items-center gap-1', className)} role="group" aria-label="Select month">
      <button type="button" className="btn-icon" aria-label="Previous month" onClick={() => step(-1)}><ChevronLeft size={20} aria-hidden /></button>
      <span className="min-w-[8.5rem] text-center text-sm font-semibold text-ink" aria-live="polite">{MONTHS[month - 1]} {year}</span>
      <button type="button" className="btn-icon" aria-label="Next month" disabled={atMax} onClick={() => step(1)}><ChevronRight size={20} aria-hidden /></button>
    </div>
  );
}
