import type { KeyboardEvent } from 'react';

/**
 * Props that make a non-button element (a card or row with a click handler) operable by keyboard:
 * focusable, announced as a button, and activated with Enter or Space. Prefer a real <button>
 * when the element contains no other interactive content.
 */
export function clickable(onActivate: () => void, expanded?: boolean) {
  return {
    role: 'button' as const,
    tabIndex: 0,
    ...(expanded === undefined ? {} : { 'aria-expanded': expanded }),
    onClick: onActivate,
    onKeyDown: (e: KeyboardEvent<HTMLElement>) => {
      if (e.target !== e.currentTarget) return;
      if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); onActivate(); }
    },
  };
}
