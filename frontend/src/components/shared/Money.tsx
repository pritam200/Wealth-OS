import type { ReactNode } from 'react';
import { usePrivacyStore } from '../../store/privacyStore';
import { splitINR, formatINRShort } from '../../utils/money';
import { cx } from './cx';

export type MoneySize = 'sm' | 'md' | 'lg' | 'hero';
const SIZE: Record<MoneySize, string> = {
  sm: 'text-money-sm', md: 'text-money-md', lg: 'text-money-lg', hero: 'text-display',
};

export interface MoneyProps {
  value: number | null | undefined;
  size?: MoneySize;
  /** `auto`: green for > 0, red for < 0 (P&L). `plain`: inherit. */
  tone?: 'auto' | 'plain';
  /** Show "+" on positives (P&L, deltas). */
  signed?: boolean;
  /** ₹1.24 L / ₹4.5 Cr form. */
  short?: boolean;
  /** Show paise. Only for per-unit prices (NAV, LTP). */
  decimals?: 0 | 2;
  /** Mask with the global privacy toggle (default true: this is money). */
  sensitive?: boolean;
  /** Render "—" instead of ₹0 when the value is unknown. */
  dashIfNull?: boolean;
  className?: string;
}

const MASK = '••••••';

/** A rupee figure. Tabular, lakh/crore grouped, privacy-aware, with a quiet ₹. */
export function Money({
  value, size = 'sm', tone = 'plain', signed, short, decimals = 0, sensitive = true, dashIfNull, className,
}: MoneyProps): ReactNode {
  const masked = usePrivacyStore(s => s.masked);
  const hide = sensitive && masked;
  const color = tone === 'auto' && value != null && value !== 0 ? (value > 0 ? 'text-bull' : 'text-bear') : '';
  const base = cx('num whitespace-nowrap', SIZE[size], color, className);

  if (value == null && dashIfNull) return <span className={base}>—</span>;
  if (hide) return <span className={base} aria-label="Amount hidden"><span className="num-sym">₹</span>{MASK}</span>;
  if (short) return <span className={base}>{formatINRShort(value, { sign: signed })}</span>;

  const p = splitINR(value, decimals, signed);
  return (
    <span className={base}>
      {p.sign}<span className="num-sym">₹</span>{p.whole}
      {p.fraction && <span className="num-dec">.{p.fraction}</span>}
    </span>
  );
}

/** ▲/▼ chip for deltas: colour + arrow + sign + screen-reader word. Never colour alone. */
export function DeltaChip({ value, text, className }: { value: number | null; text: string; className?: string }) {
  const up = value != null && value > 0, down = value != null && value < 0;
  return (
    <span className={cx(
      'delta-pill inline-flex items-center gap-0.5 font-semibold num text-body-sm rounded-md px-1.5 leading-5',
      up ? 'text-bull bg-bull/[0.12]' : down ? 'text-bear bg-bear/[0.12]' : 'text-gray-500 bg-surface-hover', className,
    )}>
      {/* import { ArrowUpRight, ArrowDownRight, Minus } from 'lucide-react' — 16px, 1.75 stroke (global rule) */}
      <span aria-hidden>{up ? '▲' : down ? '▼' : '–'}</span>
      <span className="sr-only">{up ? 'Up ' : down ? 'Down ' : 'Unchanged '}</span>
      {text}
    </span>
  );
}
