import { useCallback, useEffect, useRef, useState } from 'react';
import type { ReactNode } from 'react';
import { createPortal } from 'react-dom';
import { AlertTriangle, CheckCircle2, Info, OctagonAlert, X } from 'lucide-react';
import type { LucideIcon } from 'lucide-react';
import { cx } from './cx';
import { IconButton } from './Button';
import { ToastContext, ToastDismissContext } from './toastContext';
import type { ToastFn, ToastItem, ToastOptions, ToastTone } from './toastContext';

const MAX_VISIBLE = 3;
const DEFAULT_MS = 5000;

const TONE: Record<ToastTone, { badge: string; Icon: LucideIcon }> = {
  success: { badge: 'icon-badge-bull', Icon: CheckCircle2 },
  error:   { badge: 'icon-badge-bear', Icon: OctagonAlert },
  warning: { badge: 'icon-badge-neutral', Icon: AlertTriangle },
  info:    { badge: 'icon-badge-accent', Icon: Info },
};

export interface ToastProps extends ToastOptions {
  onDismiss?: () => void;
  className?: string;
}

/**
 * One toast. Errors are `role="alert"` (announced immediately), everything else `role="status"`.
 * Auto-dismisses after `duration` (errors persist); the timer pauses while the pointer or keyboard focus is inside.
 */
export function Toast({ title, detail, tone = 'info', action, duration, onDismiss, className }: ToastProps) {
  const [paused, setPaused] = useState(false);
  const { badge, Icon } = TONE[tone];
  const ms = duration ?? (tone === 'error' ? 0 : DEFAULT_MS);
  const dismiss = useRef(onDismiss);
  dismiss.current = onDismiss;

  useEffect(() => {
    if (!ms || paused) return;
    const t = window.setTimeout(() => dismiss.current?.(), ms);
    return () => window.clearTimeout(t);
  }, [ms, paused]);

  return (
    <div
      role={tone === 'error' ? 'alert' : 'status'}
      className={cx('toast pointer-events-auto w-full max-w-[22.5rem]', className)}
      onMouseEnter={() => setPaused(true)}
      onMouseLeave={() => setPaused(false)}
      onFocus={() => setPaused(true)}
      onBlur={() => setPaused(false)}
    >
      <span className={badge}><Icon size={20} aria-hidden /></span>
      <div className="min-w-0 flex-1">
        <p className="text-body font-semibold text-ink">{title}</p>
        {detail && <p className="text-caption text-gray-500">{detail}</p>}
        {action && (
          <button
            type="button"
            onClick={() => { action.onClick(); onDismiss?.(); }}
            className="mt-1 text-body-sm font-semibold text-brand-light hover:underline"
          >
            {action.label}
          </button>
        )}
      </div>
      {onDismiss && <IconButton Icon={X} label="Dismiss notification" iconSize="sm" className="!w-8 !h-8 -mr-1 -mt-1" onClick={onDismiss} />}
    </div>
  );
}

/** Mount once near the app root: `const toast = useToast()` then works anywhere below it. Newest toasts stack at the bottom right (above the bottom bar on phones), max three. */
export function ToastProvider({ children }: { children: ReactNode }) {
  const [items, setItems] = useState<ToastItem[]>([]);
  const nextId = useRef(1);

  const dismiss = useCallback((id: number) => setItems(list => list.filter(t => t.id !== id)), []);
  const toast = useCallback<ToastFn>(options => {
    const id = nextId.current++;
    setItems(list => [...list, { ...options, id }].slice(-MAX_VISIBLE));
    return id;
  }, []);

  return (
    <ToastContext.Provider value={toast}>
      <ToastDismissContext.Provider value={dismiss}>
        {children}
        {typeof document !== 'undefined' && createPortal(
          <div
            className="pointer-events-none fixed right-4 z-toast flex flex-col items-end gap-2 bottom-[calc(var(--bottom-nav-h)+env(safe-area-inset-bottom)+0.75rem)] lg:bottom-4 max-sm:left-4 max-sm:items-stretch"
            data-toast-viewport
          >
            {items.map(t => <Toast key={t.id} {...t} onDismiss={() => dismiss(t.id)} />)}
          </div>,
          document.body,
        )}
      </ToastDismissContext.Provider>
    </ToastContext.Provider>
  );
}
