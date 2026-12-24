import type { ReactNode } from 'react';
import { AlertTriangle, CheckCircle2, Info, OctagonAlert, Sparkles, X } from 'lucide-react';
import type { LucideIcon } from 'lucide-react';
import { cx } from './cx';
import { IconButton } from './Button';

type AlertTone = 'info' | 'success' | 'warning' | 'danger' | 'ai';

export interface AlertProps {
  tone?: AlertTone;
  title?: ReactNode;
  /** Right-aligned action (button / link). */
  action?: ReactNode;
  /** Adds a dismiss button; the caller owns the visibility state. */
  onDismiss?: () => void;
  className?: string;
  children?: ReactNode;
}

// 4px accent on the leading edge in the tone colour, a faint tinted wash, and a 20px glyph so the tone is never colour alone.
const STYLE: Record<AlertTone, { box: string; icon: string; Icon: LucideIcon }> = {
  info:    { box: 'border-accent-vivid/30 border-l-accent-vivid bg-accent-vivid/[0.06]',   icon: 'text-accent',  Icon: Info },
  success: { box: 'border-bull-vivid/30 border-l-bull-vivid bg-bull-vivid/[0.06]',         icon: 'text-bull',    Icon: CheckCircle2 },
  warning: { box: 'border-neutral-vivid/35 border-l-neutral-vivid bg-neutral-vivid/[0.08]', icon: 'text-neutral', Icon: AlertTriangle },
  danger:  { box: 'border-bear-vivid/30 border-l-bear-vivid bg-bear-vivid/[0.06]',         icon: 'text-bear',    Icon: OctagonAlert },
  ai:      { box: 'border-ai-fill/30 border-l-ai-fill bg-ai-fill/[0.06]',                  icon: 'text-ai',      Icon: Sparkles },
};

/** Inline banner. Danger / warning announce themselves (role=alert); the rest are polite status text. */
export function Alert({ tone = 'info', title, action, onDismiss, className, children }: AlertProps) {
  const s = STYLE[tone];
  return (
    <div
      role={tone === 'danger' || tone === 'warning' ? 'alert' : 'status'}
      className={cx('flex items-start gap-3 rounded-lg border border-l-4 p-3.5', s.box, className)}
    >
      <s.Icon size={20} aria-hidden className={cx('shrink-0 mt-px', s.icon)} />
      <div className="min-w-0 flex-1">
        {title && <p className="text-body font-semibold text-ink">{title}</p>}
        {children && <div className={cx('text-body-sm text-gray-400 leading-relaxed', !!title && 'mt-0.5')}>{children}</div>}
      </div>
      {action && <div className="shrink-0">{action}</div>}
      {onDismiss && <IconButton Icon={X} label="Dismiss" iconSize="sm" className="!w-8 !h-8 -mr-1.5 -mt-1.5" onClick={onDismiss} />}
    </div>
  );
}
