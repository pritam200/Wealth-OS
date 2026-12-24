import type { ReactNode } from 'react';
import { Inbox } from 'lucide-react';
import type { LucideIcon } from 'lucide-react';
import { cx } from './cx';
import type { Tone } from './cx';
import { Illustration } from './illustrations';
import type { IllustrationName } from './illustrations';

export interface EmptyStateProps {
  title: ReactNode;
  description?: ReactNode;
  /** Small icon tile; used when no `illustration` is given. */
  Icon?: LucideIcon;
  /** 160x120 illustration (replaces the icon tile): `inbox` caught up, `ledger` no transactions, `cards`, `growth` no holdings, `search` no matches, `offline`. */
  illustration?: IllustrationName;
  /** `sm` (112x84) for empty states inside compact dashboard cards. */
  illustrationSize?: 'sm' | 'md';
  /** Primary call to action, e.g. an "Add holding" button. */
  action?: ReactNode;
  /** Quieter second action next to the primary one. */
  secondary?: ReactNode;
  /** `card` draws a dashed container; `bare` is for use inside an existing card. */
  variant?: 'card' | 'bare';
  /** Colour of the icon chip; defaults to the page's section hue (so an "All clear" inside a red card stays friendly). */
  tone?: Tone;
  className?: string;
}

/** "Nothing here yet" — explains why and offers the next step. Not for load failures (see LoadFailure). */
export function EmptyState({ title, description, Icon = Inbox, illustration, illustrationSize, action, secondary, variant = 'bare', tone = 'section', className }: EmptyStateProps) {
  return (
    <div className={cx(
      'flex flex-col items-center justify-center text-center gap-1.5 py-8 px-4',
      variant === 'card' && 'rounded-card border border-dashed border-sec/30 bg-sec-soft',
      className,
    )}>
      {illustration ? (
        <Illustration name={illustration} size={illustrationSize} />
      ) : (
        <span className={cx('relative mb-2 inline-flex items-center justify-center w-16 h-16', `tone-${tone}`)} aria-hidden>
          <span className="absolute inset-0 rounded-full" style={{ background: 'radial-gradient(circle, rgb(var(--tone) / 0.2), transparent 70%)' }} />
          <span className="absolute inset-1 rounded-full border border-dashed border-tone/40" />
          <span className="chip-icon chip-icon-lg !rounded-full relative">
            <Icon size={20} />
          </span>
        </span>
      )}
      <p className="text-title-sm text-ink">{title}</p>
      {description && <p className="text-body-sm text-gray-500 max-w-sm leading-relaxed">{description}</p>}
      {(action || secondary) && (
        <div className="mt-2 flex flex-wrap items-center justify-center gap-2">{action}{secondary}</div>
      )}
    </div>
  );
}
