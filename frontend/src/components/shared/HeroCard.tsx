import type { ReactNode } from 'react';
import { cx } from './cx';

export interface HeroCardProps {
  /** Small label above the figure ("Your net worth today"). */
  label?: ReactNode;
  /** The headline figure, usually `<Money size="hero" />`; rendered at display size on the gradient. */
  value: ReactNode;
  /** Inline control after the figure (privacy eye toggle). */
  valueAction?: ReactNode;
  /** Delta pill and context under the figure. */
  meta?: ReactNode;
  /** Top-right slot, typically a range `segmented` control. */
  actions?: ReactNode;
  /** Chart or other visual between the header and the footer stats. */
  children?: ReactNode;
  /** Footer stat row (total assets / liabilities / holdings), separated by a hairline. */
  footer?: ReactNode;
  className?: string;
}

/**
 * The one branded surface on a screen: a gradient in the page's section hue (indigo→violet on the dashboard,
 * amber→rose on cards…) with white text; both stops of every hue are >= 4.5:1 against white.
 * Use at most once per view. In forced-colors mode the gradient falls back to Canvas with a border.
 */
export function HeroCard({ label, value, valueAction, meta, actions, children, footer, className }: HeroCardProps) {
  return (
    <section className={cx('card-hero flex flex-col gap-3', className)}>
      <div className="flex items-start justify-between gap-3">
        <div className="min-w-0">
          {label && <div className="stat-label inline-flex items-center gap-1.5">{label}</div>}
          <div className="mt-1 flex items-center gap-3">
            <div className="stat-value-hero num min-w-0">{value}</div>
            {valueAction}
          </div>
          {meta && <div className="mt-1.5 flex flex-wrap items-center gap-x-3 gap-y-1 text-body-sm">{meta}</div>}
        </div>
        {actions && <div className="shrink-0">{actions}</div>}
      </div>
      {children && <div className="flex-1 -mx-1 flex items-end">{children}</div>}
      {footer && <div className="grid grid-cols-3 gap-3 pt-3 border-t border-white/15">{footer}</div>}
    </section>
  );
}
