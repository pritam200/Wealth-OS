import { useEffect, useRef } from 'react';
import type { RefObject } from 'react';

const FOCUSABLE = 'a[href], button:not([disabled]), input:not([disabled]), select:not([disabled]), textarea:not([disabled]), [tabindex]:not([tabindex="-1"])';

interface Options {
  /** Called on Escape. The key event is consumed so nothing underneath also closes. */
  onEscape?: () => void;
}

/**
 * While `active`: moves focus into the container (preferring `[data-autofocus]`), keeps Tab /
 * Shift+Tab cycling inside it, closes on Escape, and returns focus to whatever had it before when
 * deactivated. Used by the command palette and the mobile "More" sheet.
 */
export function useFocusTrap(active: boolean, ref: RefObject<HTMLElement | null>, { onEscape }: Options = {}) {
  const escapeRef = useRef(onEscape);
  escapeRef.current = onEscape;

  useEffect(() => {
    if (!active) return;
    const container = ref.current;
    if (!container) return;
    const previouslyFocused = document.activeElement as HTMLElement | null;
    const first = container.querySelector<HTMLElement>('[data-autofocus]') ?? container.querySelector<HTMLElement>(FOCUSABLE);
    (first ?? container).focus();

    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') {
        e.stopPropagation();
        e.preventDefault();
        escapeRef.current?.();
        return;
      }
      if (e.key !== 'Tab') return;
      const nodes = Array.from(container.querySelectorAll<HTMLElement>(FOCUSABLE));
      if (nodes.length === 0) { e.preventDefault(); return; }
      const firstNode = nodes[0];
      const lastNode = nodes[nodes.length - 1];
      const current = document.activeElement;
      if (e.shiftKey && (current === firstNode || !container.contains(current))) { e.preventDefault(); lastNode.focus(); }
      else if (!e.shiftKey && (current === lastNode || !container.contains(current))) { e.preventDefault(); firstNode.focus(); }
    };
    document.addEventListener('keydown', onKey, true);
    return () => {
      document.removeEventListener('keydown', onKey, true);
      if (previouslyFocused && document.contains(previouslyFocused)) previouslyFocused.focus();
    };
  }, [active, ref]);
}
