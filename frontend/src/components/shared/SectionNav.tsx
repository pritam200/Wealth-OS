import { useCallback, useEffect, useRef, useState } from 'react';
import type { MouseEvent } from 'react';
import { cx } from './cx';

export interface SectionNavItem {
  /** DOM id of the section this pill jumps to. */
  id: string;
  label: string;
}

export interface SectionNavProps {
  items: readonly SectionNavItem[];
  /** Accessible name of the landmark. */
  ariaLabel?: string;
  className?: string;
  /**
   * Render inside a StickyToolbar's `below` slot: the toolbar is what sticks, so this bar drops its own
   * stickiness, background and margins, and anchors scroll clear of the whole toolbar.
   */
  embedded?: boolean;
}

/** A target counts once it has rendered content: pages mount sections as their data arrives, and some
 *  render nothing at all (an empty wrapper must not get a pill that scrolls nowhere). */
const isRendered = (el: HTMLElement | null): el is HTMLElement =>
  !!el && (el.childElementCount > 0 || !!el.textContent?.trim());

const prefersReducedMotion = () =>
  typeof window !== 'undefined' && typeof window.matchMedia === 'function'
  && window.matchMedia('(prefers-reduced-motion: reduce)').matches;

/** The nearest ancestor that actually scrolls (the app's <main>), or null for the viewport. */
function scrollParent(el: HTMLElement | null): HTMLElement | null {
  for (let p = el?.parentElement ?? null; p; p = p.parentElement) {
    const oy = getComputedStyle(p).overflowY;
    if (oy === 'auto' || oy === 'scroll') return p;
  }
  return null;
}

/**
 * Sticky horizontal pill bar that smooth-scrolls to the major sections of a long page and
 * highlights the one in view.
 *  - sticks to the top of the scrolling content region, directly under the app header
 *  - active pill tracked with an IntersectionObserver rooted on that scroll region
 *  - targets get `scroll-margin-top` so their headings never hide behind the bar
 *  - the pill row scrolls sideways on narrow screens and keeps the active pill in view
 *  - honours prefers-reduced-motion (jumps instead of animating)
 * Targets are plain elements with matching `id`s; ids that aren't in the DOM yet are skipped.
 */
export function SectionNav({ items, ariaLabel = 'Jump to section', className, embedded }: SectionNavProps) {
  const navRef = useRef<HTMLElement>(null);
  const rowRef = useRef<HTMLDivElement>(null);
  const [active, setActive] = useState<string | null>(items[0]?.id ?? null);
  const [available, setAvailable] = useState<string[]>(() => items.map(i => i.id));
  // While a click-initiated smooth scroll runs, the observer would flash every pill in between;
  // pin the clicked one until the scroll settles.
  const pinned = useRef<string | null>(null);
  const pinTimer = useRef<number | undefined>(undefined);

  const allIds = items.map(i => i.id).join('|');

  // Track which targets exist right now. The page mounts sections as data loads, so watch the
  // scroll region for changes (throttled) instead of checking once.
  useEffect(() => {
    const idList = allIds.split('|');
    const measure = () => {
      const present = idList.filter(id => isRendered(document.getElementById(id)));
      setAvailable(prev => (prev.length === present.length && prev.every((v, i) => v === present[i]) ? prev : present));
    };
    measure();
    const root = scrollParent(navRef.current) ?? document.body;
    let timer: number | undefined;
    const mo = new MutationObserver(() => {
      window.clearTimeout(timer);
      timer = window.setTimeout(measure, 120);
    });
    mo.observe(root, { childList: true, subtree: true });
    return () => { mo.disconnect(); window.clearTimeout(timer); };
  }, [allIds]);

  const ids = available.join('|');

  useEffect(() => {
    const targets = ids.split('|').filter(Boolean).map(id => document.getElementById(id)).filter((el): el is HTMLElement => !!el);
    const stuck = embedded ? navRef.current?.closest<HTMLElement>('[data-sticky-toolbar]') ?? navRef.current : navRef.current;
    const margin = embedded ? `${(stuck?.offsetHeight ?? 96) + 12}px` : 'var(--anchor-offset, 4.25rem)';
    targets.forEach(el => { if (!el.style.scrollMarginTop || embedded) el.style.scrollMarginTop = margin; });
    if (targets.length === 0 || typeof IntersectionObserver === 'undefined') return;

    const root = scrollParent(navRef.current);
    const barH = stuck?.offsetHeight ?? 48;
    const visible = new Set<string>();
    const pick = () => {
      if (pinned.current) return;
      const first = targets.find(t => visible.has(t.id));
      if (first) setActive(first.id);
    };
    const observer = new IntersectionObserver(entries => {
      for (const e of entries) {
        if (e.isIntersecting) visible.add(e.target.id); else visible.delete(e.target.id);
      }
      pick();
    }, {
      root,
      // The band between just under the sticky bar and the upper 40% of the region: a section is
      // "current" while any part of it is inside it.
      rootMargin: `-${barH + 8}px 0px -60% 0px`,
      threshold: 0,
    });
    targets.forEach(t => observer.observe(t));
    return () => observer.disconnect();
  }, [ids, embedded]);

  useEffect(() => () => window.clearTimeout(pinTimer.current), []);

  useEffect(() => {
    const pill = rowRef.current?.querySelector<HTMLElement>('[aria-current="location"]');
    const row = rowRef.current;
    if (!pill || !row || row.scrollWidth <= row.clientWidth) return;
    const left = pill.offsetLeft - (row.clientWidth - pill.offsetWidth) / 2;
    row.scrollTo({ left, behavior: prefersReducedMotion() ? 'auto' : 'smooth' });
  }, [active]);

  const jump = useCallback((e: MouseEvent<HTMLAnchorElement>, id: string) => {
    const el = document.getElementById(id);
    if (!el) return;
    e.preventDefault();
    setActive(id);
    pinned.current = id;
    window.clearTimeout(pinTimer.current);
    pinTimer.current = window.setTimeout(() => { pinned.current = null; }, prefersReducedMotion() ? 50 : 700);
    el.scrollIntoView({ behavior: prefersReducedMotion() ? 'auto' : 'smooth', block: 'start' });
    // Keyboard users land on the section, not back at the pill.
    if (!el.hasAttribute('tabindex')) el.setAttribute('tabindex', '-1');
    el.focus({ preventScroll: true });
  }, []);

  const shown = items.filter(i => available.includes(i.id));
  if (shown.length === 0) return null;

  return (
    <nav
      ref={navRef}
      aria-label={ariaLabel}
      className={cx(
        embedded
          ? 'pb-0'
          : 'sticky top-0 z-sticky -mx-4 md:-mx-6 px-4 md:px-6 py-2 mb-4 bg-surface/90 backdrop-blur-md border-b border-surface-border',
        className,
      )}
    >
      <div ref={rowRef} className={cx('flex items-center gap-2 overflow-x-auto scrollbar-none overscroll-x-contain', embedded && 'tabs-underline !gap-1')}>
        {shown.map(item => {
          const on = item.id === active;
          return (
            <a
              key={item.id}
              href={`#${item.id}`}
              onClick={e => jump(e, item.id)}
              aria-current={on ? 'location' : undefined}
              className={cx(
                'shrink-0',
                !embedded && 'inline-flex items-center min-h-[40px] px-3.5 rounded-full border text-xs font-semibold whitespace-nowrap transition-colors',
                !embedded && (on
                  ? 'bg-sec-gradient border-transparent text-white shadow-[0_6px_14px_-6px_rgb(var(--sec-from)/0.7)]'
                  : 'border-surface-border bg-surface-card text-gray-500 hover:text-ink hover:bg-surface-hover'),
              )}
            >
              {item.label}
            </a>
          );
        })}
      </div>
    </nav>
  );
}
