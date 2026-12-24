import type { ReactNode } from 'react';
import type { LucideIcon } from 'lucide-react';
import { cx } from './cx';
import type { Tone } from './cx';

export interface BadgeProps {
  tone?: Tone;
  Icon?: LucideIcon;
  /** Text glyph before the label (`▲`, `▼`, `✓`) for meaning that must not rely on colour. Shown after `Icon`. */
  glyph?: ReactNode;
  /** Leading status dot instead of an icon. */
  dot?: boolean;
  /** Dashed outline: "not yet confirmed" (e.g. Unverified). */
  dashed?: boolean;
  /** `sm` is 20px tall (dense tables), `md` 22px. */
  size?: 'sm' | 'md';
  mono?: boolean;
  /** `soft` tinted pill (default) · `solid` white text on the tone gradient, for the one status that must pop. */
  variant?: 'soft' | 'solid';
  className?: string;
  children: ReactNode;
}

// Tinted fill + 1px border + tone ink text (badge-tone in index.css); every pairing is >= 4.5:1 in both themes.
const MUTED = 'bg-surface-hover text-gray-400 border-surface-border';

/** Status pill / tag. Status is always colour + text (and optionally icon / glyph), never colour alone. */
export function Badge({ tone = 'muted', Icon, glyph, dot, dashed, size = 'md', mono, variant = 'soft', className, children }: BadgeProps) {
  const solid = variant === 'solid' && tone !== 'muted';
  return (
    <span className={cx(
      'badge', `tone-${tone}`, solid ? 'badge-solid' : tone === 'muted' ? MUTED : 'badge-tone',
      size === 'sm' && '!h-5 !px-1.5', dashed && 'border-dashed', mono && 'num', className,
    )}>
      {dot && (
        <span
          className={cx('w-1.5 h-1.5 rounded-full shrink-0', solid ? 'bg-white' : tone === 'muted' ? 'bg-gray-600' : 'bg-tone')}
          aria-hidden
        />
      )}
      {Icon && <Icon size={16} className="w-3 h-3 shrink-0" aria-hidden />}
      {glyph != null && <span aria-hidden>{glyph}</span>}
      {children}
    </span>
  );
}
