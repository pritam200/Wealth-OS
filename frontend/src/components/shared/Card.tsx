import type { HTMLAttributes, ReactNode } from 'react';
import type { LucideIcon } from 'lucide-react';
import { cx } from './cx';
import type { Tone } from './cx';

export interface CardProps extends Omit<HTMLAttributes<HTMLDivElement>, 'title'> {
  /** `default` white block · `elevated` featured, roomier · `flat` inset sub-surface · `interactive` clickable lift. */
  variant?: 'default' | 'elevated' | 'flat' | 'interactive';
  padding?: 'none' | 'sm' | 'md' | 'lg';
  /** Optional built-in header. Omit all four to render a bare card. */
  title?: ReactNode;
  description?: ReactNode;
  Icon?: LucideIcon;
  iconTone?: Tone;
  actions?: ReactNode;
  /** Coloured top edge in `iconTone` (or the section hue when no icon tone is set). */
  accent?: boolean;
}

const VARIANT: Record<NonNullable<CardProps['variant']>, string> = {
  default: 'card',
  elevated: 'card-elevated',
  flat: 'card-flat',
  interactive: 'card card-interactive',
};
const PAD: Record<NonNullable<CardProps['padding']>, string> = {
  none: '!p-0', sm: '!p-3', md: '', lg: '!p-6',
};

/** The standard content block. Replaces ad-hoc `<div className="card …">` with an optional header. */
export function Card({
  variant = 'default', padding = 'md', title, description, Icon, iconTone = 'brand', actions, accent,
  className, children, ...rest
}: CardProps) {
  const hasHeader = title || description || actions || Icon;
  return (
    <div className={cx(VARIANT[variant], PAD[padding], accent && 'card-accent', Icon && `tone-${iconTone}`, className)} {...rest}>
      {hasHeader && (
        <div className={cx('flex items-start justify-between gap-3 mb-3', padding === 'none' && 'px-4 pt-4')}>
          <div className="flex items-center gap-2.5 min-w-0">
            {Icon && (
              <span className="icon-badge !w-8 !h-8 !rounded-[0.625rem]" aria-hidden><Icon size={16} /></span>
            )}
            <div className="min-w-0">
              {title && <h3 className="text-[0.9375rem] font-semibold text-ink leading-6 truncate tracking-tight">{title}</h3>}
              {description && <p className="text-xs text-gray-500 -mt-0.5">{description}</p>}
            </div>
          </div>
          {actions && <div className="flex items-center gap-2 shrink-0">{actions}</div>}
        </div>
      )}
      {children}
    </div>
  );
}
