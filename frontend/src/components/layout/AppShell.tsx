import { useCallback, useEffect, useMemo, useRef, useState, useTransition } from 'react';
import { useLocation, useNavigate, useSearchParams } from 'react-router-dom';
import { Eye, LogOut, Monitor, Moon, Sun } from 'lucide-react';
import { Sidebar } from './Sidebar';
import { Topbar } from './Topbar';
import { BottomNav } from './BottomNav';
import { MoreSheet } from './MoreSheet';
import { CommandPalette, isPaletteHotkey } from './CommandPalette';
import { TabHost } from './TabHost';
import { SyncIndicator } from './SyncIndicator';
import { LiveTicker, useMarketStatus } from './LiveTicker';
import { useAuthStore } from '../../store/authStore';
import { usePrivacyStore } from '../../store/privacyStore';
import { useThemeStore } from '../../store/themeStore';
import { authApi } from '../../api/auth';
import { DEFAULT_TAB_ID, NAV_SECTIONS, accentOf, buildNavEntries, headerFor, isKnownTab } from '../../navigation';
import { fillClass } from '../../navigation/keepAlive';
import { prefetchTab, preloadPinnedTabsWhenIdle } from '../../navigation/prefetch';
import { useRecordProviders } from '../../navigation/recordProviders';
import { scrollToSection } from '../../navigation/scroll';
import type { PaletteEntry } from '../../navigation/types';

/**
 * The authenticated app frame. Nothing here scrolls except <main>, so the navigation never
 * leaves the viewport:
 *   desktop  sticky header + `h-screen sticky` sidebar (grouped, collapsible to a rail)
 *   mobile   compact sticky header + fixed bottom bar (4 pinned routes + "More" sheet)
 * Cmd/Ctrl+K opens the quick switcher everywhere. Destinations come from the navigation registry.
 */
export function AppShell() {
  const { user, logout } = useAuthStore();
  const navigate = useNavigate();
  const location = useLocation();
  const [searchParams, setSearchParams] = useSearchParams();
  const [moreOpen, setMoreOpen] = useState(false);
  const [paletteOpen, setPaletteOpen] = useState(false);
  const mainRef = useRef<HTMLElement>(null);
  const pendingAnchor = useRef<string | null>(null);
  const cancelScroll = useRef<(() => void) | null>(null);

  const openTabFromState = (location.state as { openTab?: number } | null)?.openTab;
  const tabParam = searchParams.get('tab');
  const parsedTab = tabParam !== null ? Number(tabParam) : NaN;
  const activeTab = isKnownTab(parsedTab)
    ? parsedTab
    : typeof openTabFromState === 'number' ? openTabFromState : DEFAULT_TAB_ID;

  // The highlight in the sidebar / bottom bar moves on the click itself (`pendingTab`); the page
  // behind it follows as a transition, so a slow screen never makes the navigation feel stuck.
  const [, startTransition] = useTransition();
  const [pendingTab, setPendingTab] = useState<number | null>(null);

  const selectTab = useCallback((tabId: number, anchorId?: string) => {
    cancelScroll.current?.();
    if (anchorId && tabId === activeTab) {
      cancelScroll.current = scrollToSection(anchorId);
      return;
    }
    pendingAnchor.current = anchorId ?? null;
    prefetchTab(tabId);
    setPendingTab(tabId);
    startTransition(() => {
      setSearchParams(prev => {
        const next = new URLSearchParams(prev);
        next.set('tab', String(tabId));
        return next;
      });
    });
  }, [setSearchParams, activeTab]);

  const selectTabRef = useRef(selectTab);
  selectTabRef.current = selectTab;
  const stableSelectTab = useCallback((tabId: number, anchorId?: string) => selectTabRef.current(tabId, anchorId), []);

  useEffect(() => { if (pendingTab !== null && pendingTab === activeTab) setPendingTab(null); }, [pendingTab, activeTab]);
  useEffect(() => {
    if (pendingTab === null) return;
    const t = setTimeout(() => setPendingTab(null), 3000);
    return () => clearTimeout(t);
  }, [pendingTab]);
  useEffect(() => preloadPinnedTabsWhenIdle(), []);
  const shownTab = pendingTab ?? activeTab;

  // Keep initial state-based openTab reflected in URL on mount if ?tab= wasn't supplied
  useEffect(() => {
    if (tabParam === null && typeof openTabFromState === 'number') selectTab(openTabFromState);
  }, [tabParam, openTabFromState, selectTab]);

  // A page opened from the palette's "section" entry scrolls to that section once it has rendered.
  // (Scroll position of every other switch is handled by <TabHost>: top for a fresh page, where you
  // left it for one that was kept alive.)
  useEffect(() => {
    const anchor = pendingAnchor.current;
    pendingAnchor.current = null;
    if (anchor) cancelScroll.current = scrollToSection(anchor);
    return () => cancelScroll.current?.();
  }, [activeTab]);

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (!isPaletteHotkey(e)) return;
      e.preventDefault();
      setPaletteOpen(o => !o);
    };
    window.addEventListener('keydown', onKey);
    return () => window.removeEventListener('keydown', onKey);
  }, []);

  const header = headerFor(activeTab);
  const marketOpen = useMarketStatus();
  const setTheme = useThemeStore(s => s.setTheme);
  const toggleMasked = usePrivacyStore(s => s.toggle);

  const handleLogout = useCallback(async () => {
    try { await authApi.logout(); } catch { /* the local session is cleared regardless */ }
    logout();
    navigate('/login');
  }, [logout, navigate]);

  const recordEntries = useRecordProviders(paletteOpen);

  const entries = useMemo<PaletteEntry[]>(() => [
    ...buildNavEntries(NAV_SECTIONS),
    ...recordEntries,
    { id: 'action-amounts', kind: 'action', label: 'Show or hide amounts', context: 'Privacy', Icon: Eye, keywords: ['mask', 'privacy', 'hide', 'balance'], run: toggleMasked },
    { id: 'action-theme-light', kind: 'action', label: 'Theme: Light', context: 'Appearance', Icon: Sun, keywords: ['appearance', 'day'], run: () => setTheme('light') },
    { id: 'action-theme-dark', kind: 'action', label: 'Theme: Dark', context: 'Appearance', Icon: Moon, keywords: ['appearance', 'night'], run: () => setTheme('dark') },
    { id: 'action-theme-system', kind: 'action', label: 'Theme: System', context: 'Appearance', Icon: Monitor, keywords: ['appearance', 'auto'], run: () => setTheme('system') },
    { id: 'action-logout', kind: 'action', label: 'Sign out', context: 'Account', Icon: LogOut, keywords: ['log out', 'logout', 'exit'], run: () => { void handleLogout(); } },
  ], [recordEntries, toggleMasked, setTheme, handleLogout]);

  return (
    <div className="flex h-dvh overflow-hidden app-canvas" data-accent={accentOf(shownTab)}>
      <a
        href="#main-content"
        className="sr-only focus:not-sr-only focus:fixed focus:top-3 focus:left-3 focus:z-toast btn-primary"
      >
        Skip to content
      </a>
      <Sidebar sections={NAV_SECTIONS} activeTab={shownTab} onSelect={stableSelectTab} />

      <div className="flex flex-col flex-1 min-w-0 min-h-0 overflow-hidden">
        <Topbar
          sectionLabel={header.title}
          trail={header.trail}
          userName={user?.name}
          marketOpen={marketOpen}
          onLogout={handleLogout}
          onOpenSettings={() => stableSelectTab(18)}
          onOpenPalette={() => setPaletteOpen(true)}
          liveTicker={<LiveTicker />}
        />

        <SyncIndicator />

        {/* The only scroll container. On phones it is padded by the bottom bar's height plus the
            safe-area inset so the fixed bar never covers the last row of content. Every tab
            the user has opened (see navigation/keepAlive.ts) lives inside it, hidden unless active. */}
        <main
          id="main-content"
          ref={mainRef}
          tabIndex={-1}
          className="flex-1 min-h-0 overflow-y-auto overscroll-contain focus:outline-none pb-[calc(var(--bottom-nav-h)+env(safe-area-inset-bottom))] md:pb-0"
        >
          <div className={`p-4 md:p-6 max-w-screen-2xl mx-auto ${fillClass(activeTab)}`}>
            <TabHost activeTab={activeTab} onNavigate={stableSelectTab} scrollRef={mainRef} />
          </div>
        </main>
      </div>

      <BottomNav sections={NAV_SECTIONS} activeTab={shownTab} onSelect={stableSelectTab} onOpenMore={() => setMoreOpen(true)} moreOpen={moreOpen} />
      <MoreSheet
        open={moreOpen}
        onClose={() => setMoreOpen(false)}
        sections={NAV_SECTIONS}
        activeTab={shownTab}
        onSelect={stableSelectTab}
        onOpenSearch={() => setPaletteOpen(true)}
      />
      <CommandPalette open={paletteOpen} onClose={() => setPaletteOpen(false)} entries={entries} onNavigate={stableSelectTab} />
    </div>
  );
}
