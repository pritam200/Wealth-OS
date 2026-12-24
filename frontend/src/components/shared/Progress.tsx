import type { ReactNode } from 'react';
import { cx } from './cx';
import type { Tone } from './cx';

export interface ProgressBarProps {
  value: number;
  max?: number;
  tone?: Tone;
  /** Accessible name; also shown as the visible label when `showLabel`. */
  label: string;
  className?: string;
  height?: 'sm' | 'md';
}

/** Determinate progress bar (role=progressbar). Clamped to 0–100%. */
export function ProgressBar({ value, max = 100, tone = 'brand', label, className, height = 'md' }: ProgressBarProps) {
  const pct = max > 0 ? Math.min(100, Math.max(0, (value / max) * 100)) : 0;
  return (
    <div
      role="progressbar" aria-label={label} aria-valuemin={0} aria-valuemax={max} aria-valuenow={Math.min(Math.max(value, 0), max)}
      className={cx('w-full rounded-full overflow-hidden bg-surface-hover', `tone-${tone}`, height === 'sm' ? 'h-1.5' : 'h-2', className)}
    >
      <div className="meter-fill-tone transition-[width] duration-500 ease-snap" style={{ width: `${pct}%` }} />
    </div>
  );
}

export interface MilestoneProgressProps {
  title: ReactNode;
  spent: number;
  target: number;
  /** Formats `spent`, `target` and the remainder, e.g. formatINR. */
  format: (n: number) => string;
  /** ISO date the milestone must be reached by. */
  deadline?: string | null;
  reward?: ReactNode;
  className?: string;
}

const daysUntil = (iso: string) => Math.ceil((new Date(iso).getTime() - Date.now()) / 86_400_000);

/**
 * "₹84,000 of ₹1,50,000 · ₹66,000 to go · 23 days left" — a spend milestone that can be read at a
 * glance: how far along, how much is left and when it expires, with state carried by text as well as colour.
 */
export function MilestoneProgress({ title, spent, target, format, deadline, reward, className }: MilestoneProgressProps) {
  const remaining = Math.max(0, target - spent);
  const done = target > 0 && spent >= target;
  const left = deadline ? daysUntil(deadline) : null;
  const expired = left !== null && left < 0 && !done;
  const tone: Tone = done ? 'bull' : expired ? 'bear' : left !== null && left <= 14 ? 'neutral' : 'brand';
  const pct = target > 0 ? Math.min(100, Math.round((spent / target) * 100)) : 0;
  return (
    <div className={cx('min-w-0', className)}>
      <div className="flex items-baseline justify-between gap-2">
        <span className="text-xs font-semibold text-ink truncate">{title}</span>
        <span className={cx('text-xs font-mono font-semibold shrink-0', done ? 'text-bull' : 'text-gray-300')}>{pct}%</span>
      </div>
      <ProgressBar value={spent} max={target} tone={tone} label={`${typeof title === 'string' ? title : 'Milestone'} progress`} className="my-1.5" />
      <div className="flex flex-wrap items-center justify-between gap-x-3 gap-y-0.5 text-2xs text-gray-500">
        <span className="font-mono tabular-nums">{format(spent)} of {format(target)}</span>
        <span className={cx('font-semibold', done ? 'text-bull' : expired ? 'text-bear' : left !== null && left <= 14 ? 'text-neutral' : 'text-gray-400')}>
          {done ? 'Milestone reached' : `${format(remaining)} to go`}
          {!done && left !== null && ` · ${expired ? 'expired' : left === 0 ? 'ends today' : `${left} day${left === 1 ? '' : 's'} left`}`}
        </span>
      </div>
      {reward && <p className="text-2xs text-gray-500 mt-1">Reward: {reward}</p>}
    </div>
  );
}
