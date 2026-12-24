import { forwardRef, useEffect, useId, useRef, useState } from 'react';
import type { HTMLAttributes, ReactNode } from 'react';
import type { LucideIcon } from 'lucide-react';
import { createPortal } from 'react-dom';
import { ChevronRight, X } from 'lucide-react';
import { cx } from './cx';
import { IconButton } from './Button';
import { useFocusTrap } from '../../hooks/useFocusTrap';

/*
 * Primitives for tab workspaces that fill the viewport instead of growing the page.
 *
 *   TabWorkspace   column that takes the height <main> gives it (fill) or flows normally
 *   StickyToolbar  slim bar (title, quick filters, one primary action) that never scrolls away
 *   ScrollRegion   the one container that scrolls (table, list, column)
 *   KpiStrip       single row of slim KPI tiles, swipeable on phones
 *   PeekDrawer     right slide-over for a record's detail, without leaving the list
 *   MasterDetail   scrollable list on the left, detail pane on the right (drawer on small screens)
 */

export interface TabWorkspaceProps extends HTMLAttributes<HTMLDivElement> {
  /**
   * Fill the viewport so only ScrollRegion children scroll: `true`/'always' on every screen, 'lg'
   * or 'xl' from that breakpoint only (narrower screens flow and <main> scrolls). Without it the page flows.
   */
  fill?: boolean | 'always' | 'lg' | 'xl';
}

export function TabWorkspace({ fill, className, children, ...rest }: TabWorkspaceProps) {
  const mode = fill === 'lg' || fill === 'xl' ? fill : fill ? 'always' : null;
  return (
    <div
      data-workspace={mode ?? 'flow'}
      className={cx(
        mode === 'always' && 'flex flex-col gap-3 h-full min-h-[30rem]',
        mode === 'lg' && 'space-y-3 lg:space-y-0 lg:flex lg:flex-col lg:gap-3 lg:h-full lg:min-h-[30rem]',
        mode === 'xl' && 'space-y-3 xl:space-y-0 xl:flex xl:flex-col xl:gap-3 xl:h-full xl:min-h-[30rem]',
        !mode && 'space-y-5',
        className,
      )}
      {...rest}
    >
      {children}
    </div>
  );
}

export interface StickyToolbarProps {
  /** Left side: page title or breadcrumb. */
  title?: ReactNode;
  /** Page icon shown in a gradient chip before the title. */
  Icon?: LucideIcon;
  /** Quick filter pills / month picker, after the title. */
  filters?: ReactNode;
  /** The one primary call to action, pinned right. */
  actions?: ReactNode;
  /** Extra row inside the same sticky block, e.g. a SectionNav. */
  below?: ReactNode;
  className?: string;
}

/**
 * A 44-48px bar that stays in view. Inside a `fill` workspace it is simply the fixed top row;
 * inside a flowing page it sticks to the top of <main> (z-30, under the header). Anything that
 * must also stick (a SectionNav) goes in `below` so the two never overlap.
 */
export function StickyToolbar({ title, Icon, filters, actions, below, className }: StickyToolbarProps) {
  return (
    <div
      data-sticky-toolbar
      className={cx(
        'sticky top-0 z-nav -mx-4 md:-mx-6 px-4 md:px-6 shrink-0',
        'bg-surface-card/95 backdrop-blur-md border-b border-surface-border',
        className,
      )}
    >
      <div className="flex flex-wrap lg:flex-nowrap items-center gap-x-2 gap-y-1.5 min-h-[var(--toolbar-h)] py-1">
        {title && (
          <div className="order-1 min-w-0 shrink-0 max-w-[60%] lg:max-w-[50%] flex items-center gap-2.5">
            {Icon && <span className="chip-icon w-9 h-9 rounded-xl tone-section shrink-0" aria-hidden><Icon size={20} /></span>}
            <span className="truncate text-title-sm text-ink">{title}</span>
          </div>
        )}
        {filters && <div className="order-3 lg:order-2 basis-full lg:basis-auto lg:flex-1 min-w-0 flex items-center gap-2 overflow-x-auto scrollbar-none px-1 py-1 -mx-1">{filters}</div>}
        {!filters && <div className="hidden lg:block lg:flex-1 lg:order-2" />}
        {actions && <div className="order-2 lg:order-3 ml-auto lg:ml-0 flex items-center gap-2 shrink-0">{actions}</div>}
      </div>
      {below}
    </div>
  );
}

export interface ScrollRegionProps extends HTMLAttributes<HTMLDivElement> {
  /** Accessible name; a scrollable region must be focusable and named for keyboard users. */
  label: string;
  /** Tailwind max-height for regions inside a flowing page (`max-h-[28rem]`). Omit inside a fill workspace. */
  maxHeight?: string;
  /** 'lg' / 'xl': only scroll internally from that breakpoint (a matching `fill` workspace); below it the region grows with its content. */
  from?: 'always' | 'lg' | 'xl';
}

/** The scrolling part of a workspace. `flex-1 min-h-0` fills the space left by the toolbar. */
export const ScrollRegion = forwardRef<HTMLDivElement, ScrollRegionProps>(function ScrollRegion(
  { label, maxHeight, from = 'always', className, children, ...rest }, ref,
) {
  return (
    <div
      ref={ref}
      role="region"
      aria-label={label}
      tabIndex={0}
      data-scroll-region
      className={cx(
        'rounded-card focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-brand/60',
        from === 'lg' ? 'lg:min-h-0 lg:overflow-y-auto lg:overscroll-contain'
          : from === 'xl' ? 'xl:min-h-0 xl:overflow-y-auto xl:overscroll-contain'
          : 'min-h-0 overflow-y-auto overscroll-contain',
        maxHeight ?? (from === 'lg' ? 'lg:flex-1' : from === 'xl' ? 'xl:flex-1' : 'flex-1'),
        className,
      )}
      {...rest}
    >
      {children}
    </div>
  );
});

/** One horizontal row of slim KPI tiles (<=96px tall): snaps and swipes on phones, an even grid from md. */
export function KpiStrip({ children, className }: { children: ReactNode; className?: string }) {
  return (
    <div
      data-kpi-strip
      className={cx(
        'flex gap-3 overflow-x-auto snap-x snap-mandatory scrollbar-none overscroll-x-contain shrink-0',
        '[&>*]:shrink-0 [&>*]:snap-start [&>*]:min-w-[11.5rem] [&>*]:max-h-[96px]',
        'md:grid md:grid-flow-col md:auto-cols-fr md:overflow-visible md:[&>*]:min-w-0',
        className,
      )}
    >
      {children}
    </div>
  );
}

export interface PeekDrawerProps {
  open: boolean;
  onClose: () => void;
  title: ReactNode;
  /** Short text under the title (e.g. the date and account). */
  subtitle?: ReactNode;
  children: ReactNode;
  footer?: ReactNode;
  /** Accessible label when `title` is not plain text. */
  label?: string;
}

/**
 * Right-hand slide-over for a record's detail. Modal while open: focus moves in and is trapped,
 * Esc / the close button / a click on the scrim close it, and focus returns to the row that opened it.
 */
export function PeekDrawer({ open, onClose, ...rest }: PeekDrawerProps) {
  if (!open) return null;
  return <Drawer onClose={onClose} {...rest} />;
}

function Drawer({ onClose, title, subtitle, children, footer, label }: Omit<PeekDrawerProps, 'open'>) {
  const ref = useRef<HTMLDivElement>(null);
  const titleId = useId();
  useFocusTrap(true, ref, { onEscape: onClose });
  return createPortal(
    <div className="fixed inset-0 z-drawer flex justify-end">
      <div className="scrim absolute inset-0" onClick={onClose} aria-hidden />
      <aside
        ref={ref}
        role="dialog"
        aria-modal="true"
        aria-labelledby={label ? undefined : titleId}
        aria-label={label}
        tabIndex={-1}
        className="panel relative flex flex-col h-full w-full max-w-[30rem] !rounded-none sm:!rounded-l-2xl border-l border-surface-border outline-none animate-fade-rise pt-[env(safe-area-inset-top)] pb-[env(safe-area-inset-bottom)]"
      >
        <header className="flex items-start gap-2 px-4 py-3 border-b border-surface-border shrink-0">
          <div className="flex-1 min-w-0">
            <h2 id={titleId} className="text-title text-ink truncate">{title}</h2>
            {subtitle && <p className="text-xs text-gray-500 mt-0.5 truncate">{subtitle}</p>}
          </div>
          <IconButton Icon={X} label="Close details" iconSize="md" data-autofocus onClick={onClose} />
        </header>
        <div className="flex-1 min-h-0 overflow-y-auto overscroll-contain px-4 py-3">{children}</div>
        {footer && <footer className="shrink-0 px-4 py-3 border-t border-surface-border">{footer}</footer>}
      </aside>
    </div>,
    document.body,
  );
}

const useIsDesktop = (query = '(min-width: 1024px)') => {
  const get = () => typeof window !== 'undefined' && typeof window.matchMedia === 'function' && window.matchMedia(query).matches;
  const [match, setMatch] = useState(get);
  useEffect(() => {
    if (typeof window.matchMedia !== 'function') return;
    const mq = window.matchMedia(query);
    const on = () => setMatch(mq.matches);
    on();
    mq.addEventListener('change', on);
    return () => mq.removeEventListener('change', on);
  }, [query]);
  return match;
};

export interface MasterDetailProps {
  /** The list. Wrap rows in a ScrollRegion yourself so the header/filters can sit above it. */
  master: ReactNode;
  /** The selected record's detail; null shows `empty` (desktop) or nothing (mobile). */
  detail: ReactNode | null;
  /** Placeholder for the detail pane on desktop when nothing is selected. */
  empty?: ReactNode;
  onCloseDetail: () => void;
  detailTitle?: ReactNode;
  detailSubtitle?: ReactNode;
  className?: string;
}

/** Scrollable list left, fixed detail pane right on `lg`; the same detail opens as a PeekDrawer on smaller screens. */
export function MasterDetail({ master, detail, empty, onCloseDetail, detailTitle, detailSubtitle, className }: MasterDetailProps) {
  const desktop = useIsDesktop();
  const hasDetail = detail !== null && detail !== undefined;
  return (
    <div className={cx('flex-1 min-h-0 flex gap-3', className)}>
      <div className="flex-1 min-w-0 min-h-0 flex flex-col">{master}</div>
      {desktop ? (
        <aside aria-label="Details" className="w-[22rem] xl:w-[26rem] shrink-0 min-h-0 overflow-y-auto card">
          {hasDetail ? (
            <>
              <div className="flex items-start gap-2 mb-3">
                <div className="flex-1 min-w-0">
                  <h2 className="text-sm font-bold text-ink truncate">{detailTitle}</h2>
                  {detailSubtitle && <p className="text-xs text-gray-500 truncate">{detailSubtitle}</p>}
                </div>
                <IconButton Icon={X} label="Close details" onClick={onCloseDetail} />
              </div>
              {detail}
            </>
          ) : (empty ?? (
            <p className="text-xs text-gray-500 flex items-center gap-1.5 py-6 justify-center">
              Select a row to see its details <ChevronRight size={16} aria-hidden />
            </p>
          ))}
        </aside>
      ) : (
        <PeekDrawer open={hasDetail} onClose={onCloseDetail} title={detailTitle} subtitle={detailSubtitle}>{detail}</PeekDrawer>
      )}
    </div>
  );
}
