import type { MouseEvent, ReactNode } from 'react';
import { ChevronRight } from 'lucide-react';
import { cx } from './cx';
import { Avatar } from './Image';
import type { AvatarProps } from './Image';
import { Skeleton } from './Skeleton';

export interface ListRowProps {
  title: ReactNode;
  subtitle?: ReactNode;
  /** Right-aligned figure (a `<Money>` or text). Tabular and never wrapped. */
  value?: ReactNode;
  /** Quiet line under the value (a date, a delta). */
  valueSub?: ReactNode;
  /** Custom leading element. Wins over `avatar`. */
  leading?: ReactNode;
  /** Shorthand for a 36px (32px compact) institution avatar: `{ name: 'HDFC Bank', kind: 'bank' }`. The row prints the name, so it is decorative. */
  avatar?: Pick<AvatarProps, 'name' | 'kind' | 'src' | 'shape'>;
  /** Trailing control (a button, a Badge). Sits after the value. */
  trailing?: ReactNode;
  /** Makes the row a link / button across its whole width. */
  href?: string;
  onClick?: (e: MouseEvent<HTMLElement>) => void;
  /** Chevron on interactive rows (default true). */
  chevron?: boolean;
  /** 40px row for dense lists (default 56px). */
  compact?: boolean;
  /** Shape-matched skeleton. */
  loading?: boolean;
  className?: string;
}

const ROW = 'group flex w-full items-center gap-3 px-2 -mx-2 rounded-lg text-left transition-colors';

/** Avatar + title/subtitle + trailing value: recent transactions, coming up, needs attention, bank and broker lists. */
export function ListRow({
  title, subtitle, value, valueSub, leading, avatar, trailing, href, onClick, chevron = true, compact, loading, className,
}: ListRowProps) {
  const height = compact ? 'min-h-[2.5rem] py-1' : 'min-h-[3.5rem] py-2';
  if (loading) {
    return (
      <div className={cx(ROW, height, className)} aria-hidden>
        <Skeleton className={cx('rounded-full shrink-0', compact ? 'w-8 h-8' : 'w-9 h-9')} />
        <div className="flex-1 min-w-0 space-y-1.5"><Skeleton className="h-3.5 w-2/5" /><Skeleton className="h-3 w-3/5" /></div>
        <Skeleton className="h-4 w-16 shrink-0" />
      </div>
    );
  }
  const interactive = !!(href || onClick);
  const lead = leading ?? (avatar && <Avatar {...avatar} size={compact ? 'compact' : 'sm'} shape={avatar.shape ?? (avatar.kind === 'stock' || avatar.kind === 'person' ? 'circle' : 'square')} decorative />);

  const body = (
    <>
      {lead}
      <span className="min-w-0 flex-1">
        <span className="block truncate text-body font-medium text-ink">{title}</span>
        {subtitle && <span className="block truncate text-caption text-gray-500">{subtitle}</span>}
      </span>
      {(value != null || valueSub != null) && (
        <span className="shrink-0 text-right">
          {value != null && <span className="block text-money-sm num text-ink whitespace-nowrap">{value}</span>}
          {valueSub != null && <span className="block text-caption text-gray-500 whitespace-nowrap">{valueSub}</span>}
        </span>
      )}
      {trailing}
      {interactive && chevron && <ChevronRight size={16} aria-hidden className="shrink-0 text-gray-600 group-hover:text-gray-400" />}
    </>
  );

  const cls = cx(ROW, height, interactive && 'cursor-pointer hover:bg-surface-hover focus-visible:!outline-offset-[-2px] no-underline', className);
  if (href) {
    const follow = (e: MouseEvent<HTMLAnchorElement>) => {
      if (!onClick || e.defaultPrevented || e.button !== 0 || e.metaKey || e.ctrlKey || e.shiftKey || e.altKey) return;
      e.preventDefault();
      onClick(e);
    };
    return <a href={href} onClick={follow} className={cls}>{body}</a>;
  }
  if (onClick) return <button type="button" onClick={onClick} className={cls}>{body}</button>;
  return <div className={cls}>{body}</div>;
}
