import { useEffect, useId, useRef } from 'react';
import type { ReactNode } from 'react';
import { createPortal } from 'react-dom';
import { X } from 'lucide-react';
import { cx } from './cx';

const FOCUSABLE = 'a[href], button:not([disabled]), input:not([disabled]), select:not([disabled]), textarea:not([disabled]), [tabindex]:not([tabindex="-1"])';

// Body scroll is locked by the first open dialog and released by the last, so stacked dialogs
// (a confirmation opened from inside a form dialog) never unlock the page underneath early.
let openCount = 0;
let savedOverflow = '';

const SIZE = { sm: 'sm:max-w-sm', md: 'sm:max-w-md', lg: 'sm:max-w-2xl', xl: 'sm:max-w-4xl' } as const;

export interface ModalShellProps {
  onClose: () => void;
  /** Accessible name when the content has no heading wired to `labelledBy`. */
  ariaLabel?: string;
  labelledBy?: string;
  describedBy?: string;
  size?: keyof typeof SIZE;
  /** `alertdialog` for confirmations that need an explicit answer. */
  role?: 'dialog' | 'alertdialog';
  /** Disable backdrop click / Escape while a request is in flight. */
  dismissible?: boolean;
  className?: string;
  children: ReactNode;
}

/**
 * Overlay + panel behaviour shared by every modal: rendered in a portal on document.body so no
 * ancestor's overflow, transform or stacking context can clip or bury it; traps focus, closes on
 * Escape / backdrop click, locks page scroll and restores focus on close. Below the `sm`
 * breakpoint the panel is a full-screen sheet so forms stay usable on phones. Content decides its
 * own header/body (use <Dialog> for the standard layout). Mount it only while the modal is open.
 */
export function ModalShell({
  onClose, ariaLabel, labelledBy, describedBy, size = 'md', role = 'dialog', dismissible = true, className, children,
}: ModalShellProps) {
  const panelRef = useRef<HTMLDivElement>(null);
  const onCloseRef = useRef(onClose);
  onCloseRef.current = onClose;

  useEffect(() => {
    const previouslyFocused = document.activeElement as HTMLElement | null;
    if (openCount++ === 0) {
      savedOverflow = document.body.style.overflow;
      document.body.style.overflow = 'hidden';
    }
    const panel = panelRef.current;
    const first = panel?.querySelector<HTMLElement>('[data-autofocus]') ?? panel?.querySelector<HTMLElement>(FOCUSABLE);
    (first ?? panel)?.focus();

    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape' && dismissible) { e.stopPropagation(); onCloseRef.current(); return; }
      if (e.key !== 'Tab' || !panel) return;
      const nodes = Array.from(panel.querySelectorAll<HTMLElement>(FOCUSABLE));
      if (!nodes.length) { e.preventDefault(); return; }
      const firstNode = nodes[0];
      const lastNode = nodes[nodes.length - 1];
      if (e.shiftKey && (document.activeElement === firstNode || document.activeElement === panel)) { e.preventDefault(); lastNode.focus(); }
      else if (!e.shiftKey && document.activeElement === lastNode) { e.preventDefault(); firstNode.focus(); }
    };
    document.addEventListener('keydown', onKey, true);
    return () => {
      document.removeEventListener('keydown', onKey, true);
      if (--openCount === 0) document.body.style.overflow = savedOverflow;
      previouslyFocused?.focus?.();
    };
  }, [dismissible]);

  return createPortal(
    <div className="fixed inset-0 z-modal flex items-stretch sm:items-center justify-center sm:p-4">
      <div className="absolute inset-0 bg-black/60 backdrop-blur-[2px]" onClick={dismissible ? onClose : undefined} aria-hidden />
      <div
        ref={panelRef}
        role={role}
        aria-modal="true"
        aria-label={ariaLabel}
        aria-labelledby={labelledBy}
        aria-describedby={describedBy}
        tabIndex={-1}
        className={cx(
          'panel relative flex flex-col w-full min-h-0 outline-none animate-fade-rise',
          'max-sm:h-dvh max-sm:!rounded-none sm:max-h-[min(90dvh,60rem)]', SIZE[size], className,
        )}
      >
        {children}
      </div>
    </div>,
    document.body,
  );
}

export interface DialogProps extends Omit<ModalShellProps, 'children' | 'ariaLabel' | 'labelledBy' | 'describedBy'> {
  open: boolean;
  title: ReactNode;
  description?: ReactNode;
  /** Sticky action row. */
  footer?: ReactNode;
  children?: ReactNode;
}

/** Standard modal layout: title bar with close button, scrolling body, sticky footer. */
export function Dialog({ open, title, description, footer, children, onClose, dismissible = true, ...shell }: DialogProps) {
  const titleId = useId();
  const descId = useId();
  if (!open) return null;
  return (
    <ModalShell onClose={onClose} dismissible={dismissible} labelledBy={titleId} describedBy={description ? descId : undefined} {...shell}>
      <div className="flex items-start justify-between gap-3 px-5 pt-4 pb-3 border-b border-surface-border shrink-0">
        <div className="min-w-0">
          <h2 id={titleId} className="text-base font-bold text-ink leading-6">{title}</h2>
          {description && <p id={descId} className="text-xs text-gray-500 mt-0.5">{description}</p>}
        </div>
        {dismissible && (
          <button type="button" aria-label="Close dialog" onClick={onClose} className="btn-icon -mr-1.5 shrink-0">
            <X size={20} aria-hidden />
          </button>
        )}
      </div>
      <div className="flex-1 min-h-0 overflow-y-auto px-5 py-4">{children}</div>
      {footer && (
        <div className="flex flex-col-reverse sm:flex-row sm:justify-end gap-2 px-5 py-3 border-t border-surface-border shrink-0 bg-surface-muted/60">
          {footer}
        </div>
      )}
    </ModalShell>
  );
}
