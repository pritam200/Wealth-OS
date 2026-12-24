import { Suspense, memo, useCallback, useLayoutEffect, useRef, useState } from 'react';
import type { RefObject } from 'react';
import { TabErrorBoundary } from './TabErrorBoundary';
import { PageSkeleton } from '../shared/Skeleton';
import { TabVisibleContext } from '../../hooks/useTabVisible';
import { DEFAULT_TAB_ID, findTab, headerFor } from '../../navigation/registry';
import { fillClass, nextMounted } from '../../navigation/keepAlive';
import { cx } from '../shared/cx';

/** Shown while a tab's chunk is in flight, shaped like the content it replaces. Cold loads only. */
function TabSkeleton() {
  return <PageSkeleton kpis={3} />;
}

interface PanelProps {
  tabId: number;
  active: boolean;
  onNavigate: (tabId: number) => void;
}

/**
 * One kept-alive tab. Hidden panels stay mounted (state, scroll positions of their inner lists,
 * typed filters all survive) but are `hidden` + `inert`: not painted, not focusable, not read by
 * assistive tech, and told they are not visible so they stop polling and refetching.
 */
const TabPanel = memo(function TabPanel({ tabId, active, onNavigate }: PanelProps) {
  const tab = findTab(tabId) ?? findTab(DEFAULT_TAB_ID);
  const Page = tab?.component;
  const inner = useRef(new Map<Element, number>());
  const panelRef = useRef<HTMLDivElement>(null);

  // Inner scroll containers (tables, lists) are remembered while shown and put back on return,
  // because a `display: none` subtree can lose its scroll offsets.
  useLayoutEffect(() => {
    if (!active) return;
    inner.current.forEach((top, el) => { if (el.isConnected && el.scrollTop !== top) el.scrollTop = top; });
  }, [active]);

  if (!Page) return null;
  return (
    <div
      ref={panelRef}
      data-tab-panel={tabId}
      data-active={active || undefined}
      hidden={!active}
      inert={!active}
      aria-hidden={!active || undefined}
      onScrollCapture={e => { if (active && e.target !== panelRef.current) inner.current.set(e.target as Element, (e.target as HTMLElement).scrollTop); }}
      className={cx(fillClass(tabId))}
    >
      <TabVisibleContext.Provider value={active}>
        <TabErrorBoundary tabLabel={headerFor(tabId).title}>
          <Suspense fallback={<TabSkeleton />}>
            <Page onNavigate={onNavigate} />
          </Suspense>
        </TabErrorBoundary>
      </TabVisibleContext.Provider>
    </div>
  );
});

interface HostProps {
  activeTab: number;
  onNavigate: (tabId: number) => void;
  /** The element that scrolls (<main>): its offset is saved per tab and put back when you return. */
  scrollRef: RefObject<HTMLElement | null>;
}

/**
 * Renders every tab the user has opened that is worth keeping (see navigation/keepAlive.ts) and
 * shows only the active one, so a revisit is a `hidden` toggle instead of a remount + refetch.
 * Panels are rendered in tab-id order, not recency order, so React never has to move their DOM
 * nodes (moving a node would reset the scroll offsets inside it).
 */
export function TabHost({ activeTab, onNavigate, scrollRef }: HostProps) {
  const [mounted, setMounted] = useState<number[]>(() => nextMounted([], activeTab));
  if (mounted[mounted.length - 1] !== activeTab) setMounted(nextMounted(mounted, activeTab));

  const positions = useRef(new Map<number, number>());
  const activeRef = useRef(activeTab);
  const keptBefore = useRef(new Set<number>());

  useLayoutEffect(() => {
    const el = scrollRef.current;
    if (!el) return;
    const onScroll = () => { positions.current.set(activeRef.current, el.scrollTop); };
    el.addEventListener('scroll', onScroll, { passive: true });
    return () => el.removeEventListener('scroll', onScroll);
  }, [scrollRef]);

  useLayoutEffect(() => {
    activeRef.current = activeTab;
    const el = scrollRef.current;
    // A panel that was kept alive comes back where you left it; a fresh one starts at the top.
    if (el) el.scrollTop = keptBefore.current.has(activeTab) ? positions.current.get(activeTab) ?? 0 : 0;
    keptBefore.current = new Set(mounted);
  }, [activeTab, scrollRef, mounted]);

  const stableNavigate = useCallback((id: number) => onNavigate(id), [onNavigate]);

  return (
    <>
      {[...mounted].sort((a, b) => a - b).map(id => (
        <TabPanel key={id} tabId={id} active={id === activeTab} onNavigate={stableNavigate} />
      ))}
    </>
  );
}
