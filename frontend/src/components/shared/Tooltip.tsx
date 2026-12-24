import { cloneElement, useCallback, useEffect, useId, useLayoutEffect, useRef, useState } from 'react';
import type { ReactElement, ReactNode } from 'react';
import { createPortal } from 'react-dom';

export interface TooltipProps {
  content: ReactNode;
  /** A single focusable element; the tooltip describes it via aria-describedby. */
  children: ReactElement<{ 'aria-describedby'?: string }>;
  side?: 'top' | 'bottom' | 'right';
}

/**
 * Hover / keyboard-focus tooltip rendered in a portal, so it is never clipped by a scrolling
 * table or card and never sits underneath a sibling's stacking context. Flips below the trigger
 * when there is no room above, and clamps to the viewport horizontally.
 */
export function Tooltip({ content, children, side = 'top' }: TooltipProps) {
  const id = useId();
  const triggerRef = useRef<HTMLSpanElement>(null);
  const tipRef = useRef<HTMLDivElement>(null);
  const [open, setOpen] = useState(false);
  const [pos, setPos] = useState<{ left: number; top: number } | null>(null);

  const place = useCallback(() => {
    const trigger = triggerRef.current;
    const tip = tipRef.current;
    if (!trigger || !tip) return;
    const t = trigger.getBoundingClientRect();
    const w = tip.offsetWidth;
    const h = tip.offsetHeight;
    const gap = 8;
    if (side === 'right') {
      const top = Math.min(Math.max(4, t.top + t.height / 2 - h / 2), window.innerHeight - h - 4);
      const left = Math.min(t.right + gap, window.innerWidth - w - 4);
      setPos({ left, top });
      return;
    }
    let top = side === 'top' ? t.top - h - gap : t.bottom + gap;
    if (top < 4) top = t.bottom + gap;
    else if (top + h > window.innerHeight - 4) top = Math.max(4, t.top - h - gap);
    const left = Math.min(Math.max(4, t.left + t.width / 2 - w / 2), window.innerWidth - w - 4);
    setPos({ left, top });
  }, [side]);

  useLayoutEffect(() => { if (open) place(); }, [open, place, content]);

  useEffect(() => {
    if (!open) return;
    const close = () => setOpen(false);
    const onKey = (e: KeyboardEvent) => { if (e.key === 'Escape') close(); };
    window.addEventListener('scroll', close, true);
    window.addEventListener('resize', close);
    document.addEventListener('keydown', onKey);
    return () => {
      window.removeEventListener('scroll', close, true);
      window.removeEventListener('resize', close);
      document.removeEventListener('keydown', onKey);
    };
  }, [open]);

  return (
    <>
      <span
        ref={triggerRef}
        className="inline-flex"
        onMouseEnter={() => setOpen(true)}
        onMouseLeave={() => setOpen(false)}
        onFocus={() => setOpen(true)}
        onBlur={() => setOpen(false)}
      >
        {cloneElement(children, { 'aria-describedby': open ? id : children.props['aria-describedby'] })}
      </span>
      {open && createPortal(
        <div
          ref={tipRef}
          id={id}
          role="tooltip"
          style={{ left: pos?.left ?? 0, top: pos?.top ?? 0, visibility: pos ? 'visible' : 'hidden' }}
          className="fixed z-tooltip max-w-xs rounded-lg border border-surface-border bg-surface-panel px-2.5 py-1.5 text-xs leading-snug text-ink shadow-panel pointer-events-none"
        >
          {content}
        </div>,
        document.body,
      )}
    </>
  );
}
