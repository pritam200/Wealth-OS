import type { ReactNode } from 'react';
import type { LucideIcon } from 'lucide-react';
import { cx } from './cx';
import type { Tone } from './cx';
import { Scene } from './scenes';
import type { SceneName } from './scenes';

export interface PageHeaderProps {
  title: ReactNode;
  subtitle?: ReactNode;
  Icon?: LucideIcon;
  /** Chip colour. Defaults to the section hue of the page (from the shell's `data-accent`), which is almost always right. */
  tone?: Tone;
  /** Right-aligned buttons / controls; wraps under the title on narrow screens. */
  actions?: ReactNode;
  /** Small label above the title (e.g. the nav group). */
  eyebrow?: ReactNode;
  /** Banner artwork: renders the header as a softly tinted banner with this scene on the right (hidden below `md`). */
  art?: SceneName;
  className?: string;
}

/** Title block at the top of every page/tab: gradient icon chip, title, one-line description, actions. */
export function PageHeader({ title, subtitle, Icon, tone = 'section', actions, eyebrow, art, className }: PageHeaderProps) {
  const heading = (
    <div className="flex items-center gap-3.5 min-w-0">
      {Icon && (
        <span className={cx('chip-icon chip-icon-xl', `tone-${tone}`)} aria-hidden>
          <Icon size={24} strokeWidth={1.9} />
        </span>
      )}
      <div className="min-w-0">
        {eyebrow && <div className="text-2xs font-semibold uppercase tracking-[0.08em] text-sec-ink mb-0.5">{eyebrow}</div>}
        <h2 className="text-xl md:text-[1.375rem] font-bold text-ink leading-tight tracking-tight">{title}</h2>
        {subtitle && <p className="text-gray-500 text-sm mt-0.5 max-w-3xl">{subtitle}</p>}
      </div>
    </div>
  );
  const controls = actions && <div className="flex items-center gap-2 flex-wrap">{actions}</div>;

  if (!art) {
    return (
      <div className={cx('flex items-start justify-between gap-x-4 gap-y-3 flex-wrap', className)}>
        {heading}
        {controls}
      </div>
    );
  }

  return (
    <div className={cx('page-banner', className)}>
      <div className="flex flex-col gap-3 min-w-0 flex-1">
        {heading}
        {controls}
      </div>
      <div className="page-banner-art hidden md:block" data-testid="page-banner-art">
        <Scene name={art} />
      </div>
    </div>
  );
}
