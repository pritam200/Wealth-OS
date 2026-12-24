import type { ReactNode } from 'react';
import type { LucideIcon } from 'lucide-react';
import { cx } from './cx';
import type { Tone } from './cx';

export interface SectionHeaderProps {
  title: ReactNode;
  description?: ReactNode;
  Icon?: LucideIcon;
  /** Defaults to the page's section hue. */
  tone?: Tone;
  actions?: ReactNode;
  /** Heading level to render; defaults to h3 (pages use h2 via PageHeader). */
  as?: 'h2' | 'h3' | 'h4';
  className?: string;
}

/** Heading for a group of cards inside a page ("Liquid Assets", "Fixed Income"…). */
export function SectionHeader({ title, description, Icon, tone = 'section', actions, as: Tag = 'h3', className }: SectionHeaderProps) {
  return (
    <div className={cx('flex items-end justify-between gap-3 mb-3', `tone-${tone}`, className)}>
      <div className="flex items-center gap-2.5 min-w-0">
        {Icon
          ? <span className="icon-badge icon-badge-sm" aria-hidden><Icon size={16} /></span>
          : <span className="w-1 h-5 rounded-full shrink-0 bg-tone-gradient" aria-hidden />}
        <div className="min-w-0">
          <Tag className="text-[0.9375rem] font-semibold text-ink leading-5 tracking-tight">{title}</Tag>
          {description && <p className="text-xs text-gray-500">{description}</p>}
        </div>
      </div>
      {actions && <div className="flex items-center gap-2 shrink-0">{actions}</div>}
    </div>
  );
}
