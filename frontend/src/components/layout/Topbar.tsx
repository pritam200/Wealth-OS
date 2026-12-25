import { useEffect, useRef, useState } from 'react';
import { LogOut, Eye, EyeOff, Sun, Moon, Monitor, ChevronRight, ChevronDown, Settings as SettingsIcon, Check, Search, X, Compass } from 'lucide-react';
import { StockSearch } from '../market/StockSearch';
import { usePrivacyStore } from '../../store/privacyStore';
import { useThemeStore } from '../../store/themeStore';
import type { Theme } from '../../store/themeStore';
import { Avatar } from '../shared/Image';
import { IconButton } from '../shared/Button';
import { cx } from '../shared/cx';
import { shortcutLabel } from './CommandPalette';

const THEME_OPTIONS: { id: Theme; label: string; Icon: typeof Sun }[] = [
  { id: 'light', label: 'Light', Icon: Sun },
  { id: 'dark', label: 'Dark', Icon: Moon },
  { id: 'system', label: 'System', Icon: Monitor },
];
const THEME_CYCLE: Record<Theme, Theme> = { light: 'dark', dark: 'system', system: 'light' };
const THEME_LABEL: Record<Theme, string> = { light: 'Light', dark: 'Dark', system: 'System default' };

interface Props {
  sectionLabel: string;
  /** Breadcrumb crumbs above the page title, e.g. ['Investments', 'Stocks']. */
  trail?: readonly string[];
  userName?: string;
  marketOpen: boolean;
  onLogout: () => void;
  onOpenSettings: () => void;
  /** Opens the Cmd/Ctrl+K quick switcher. */
  onOpenPalette: () => void;
  liveTicker: React.ReactNode;
}

function UserMenu({ userName, onLogout, onOpenSettings }: Pick<Props, 'userName' | 'onLogout' | 'onOpenSettings'>) {
  const [open, setOpen] = useState(false);
  const ref = useRef<HTMLDivElement>(null);
  const { masked, toggle } = usePrivacyStore();
  const { theme, setTheme } = useThemeStore();

  useEffect(() => {
    if (!open) return;
    const onDown = (e: MouseEvent) => {
      if (ref.current && !ref.current.contains(e.target as Node)) setOpen(false);
    };
    const onKey = (e: KeyboardEvent) => { if (e.key === 'Escape') setOpen(false); };
    document.addEventListener('mousedown', onDown);
    document.addEventListener('keydown', onKey);
    return () => {
      document.removeEventListener('mousedown', onDown);
      document.removeEventListener('keydown', onKey);
    };
  }, [open]);

  const item = 'w-full flex items-center gap-2.5 px-3 min-h-[40px] py-2 text-sm text-left text-gray-300 hover:text-ink hover:bg-surface-hover rounded-lg transition-colors';

  return (
    <div ref={ref} className="relative">
      <button
        type="button"
        aria-haspopup="menu"
        aria-expanded={open}
        aria-label="Account menu"
        onClick={() => setOpen(o => !o)}
        className="flex items-center gap-2 min-h-[40px] pl-0.5 pr-1 lg:pr-2 rounded-full hover:bg-surface-hover transition-colors"
      >
        <Avatar name={userName ?? 'User'} size="sm" className="!bg-brand/15 ring-1 ring-brand/30" />
        <span className="hidden lg:block text-xs font-medium text-gray-300 max-w-[8rem] truncate">{userName}</span>
        <ChevronDown size={16} aria-hidden className="hidden lg:block text-gray-500" />
      </button>

      {open && (
        <div role="menu" aria-label="Account" className="absolute right-0 top-full mt-2 w-60 max-w-[calc(100vw-1.5rem)] panel p-1.5 z-popover animate-fade-rise">
          <div className="px-3 py-2 border-b border-surface-border mb-1">
            <div className="text-sm font-semibold text-ink truncate">{userName ?? 'Account'}</div>
            <div className="text-2xs text-gray-500">
              {new Date().toLocaleDateString('en-IN', { weekday: 'short', day: '2-digit', month: 'short', year: 'numeric' })}
            </div>
          </div>
          <button role="menuitem" className={item} onClick={() => { setOpen(false); onOpenSettings(); }}>
            <SettingsIcon size={20} aria-hidden /> Settings
          </button>
          <button role="menuitem" className={item} onClick={toggle}>
            {masked ? <Eye size={20} aria-hidden /> : <EyeOff size={20} aria-hidden />}
            {masked ? 'Show amounts' : 'Hide amounts'}
          </button>
          <div className="px-3 pt-2 pb-1 stat-label">Theme</div>
          <div className="flex gap-2 px-2 pb-1.5">
            {THEME_OPTIONS.map(({ id, label, Icon }) => (
              <button
                key={id}
                role="menuitemradio"
                aria-checked={theme === id}
                onClick={() => setTheme(id)}
                className={`flex-1 flex items-center justify-center gap-1.5 min-h-[40px] py-1.5 rounded-lg text-xs border transition-colors ${
                  theme === id ? 'bg-brand/10 border-brand/30 text-brand-light font-semibold' : 'border-surface-border text-gray-500 hover:text-ink hover:bg-surface-hover'
                }`}
              >
                {theme === id ? <Check size={16} aria-hidden /> : <Icon size={16} aria-hidden />} {label}
              </button>
            ))}
          </div>
          <div className="border-t border-surface-border mt-1 pt-1">
            <button role="menuitem" className={`${item} hover:!text-bear hover:!bg-bear/10`} onClick={() => { setOpen(false); onLogout(); }}>
              <LogOut size={20} aria-hidden /> Sign out
            </button>
          </div>
        </div>
      )}
    </div>
  );
}

/**
 * Persistent top chrome (`sticky top-0`). Row one: breadcrumb / page title, stock search, the
 * Cmd/Ctrl+K trigger and account controls. Row two (md and up only): a thin market strip with the
 * live index ticker and market status. On phones the bar shrinks to a compact context row and
 * navigation moves to the bottom bar (see BottomNav).
 */
export function Topbar({ sectionLabel, trail = [], userName, marketOpen, onLogout, onOpenSettings, onOpenPalette, liveTicker }: Props) {
  const { masked, toggle } = usePrivacyStore();
  const { theme, setTheme } = useThemeStore();
  const ThemeIcon = THEME_OPTIONS.find(o => o.id === theme)?.Icon ?? Monitor;
  const [mobileSearch, setMobileSearch] = useState(false);

  return (
    // `backdrop-filter` makes the header its own stacking context, so it needs an explicit level
    // (z-header) or its dropdowns would paint UNDER the cards in <main>.
    <header className="sticky top-0 z-header shrink-0 bg-surface-card/90 backdrop-blur-md border-b border-surface-border">
      <div className="flex items-center gap-2 h-[var(--header-h-mobile)] md:h-14 px-3 md:px-5">
        <nav aria-label="Breadcrumb" className="min-w-0 shrink">
          <ol className="flex items-center gap-1.5 text-sm min-w-0">
            {trail.map((crumb, i) => (
              <li
                key={crumb}
                className={cx(
                  'items-center gap-1.5 text-gray-500 truncate shrink-0',
                  i === trail.length - 1 ? 'flex' : 'hidden sm:flex',
                )}
              >
                {crumb}
                <ChevronRight size={16} aria-hidden className="text-gray-700" />
              </li>
            ))}
            <li className="min-w-0">
              <h1 aria-current="page" className="text-base font-bold text-ink truncate tracking-tight">{sectionLabel}</h1>
            </li>
          </ol>
        </nav>

        <div className="flex-1" />

        <div className="hidden sm:block"><StockSearch /></div>

        <div className="flex items-center gap-2">
          <IconButton
            Icon={mobileSearch ? X : Search}
            label={mobileSearch ? 'Close stock search' : 'Search stocks and funds'}
            aria-expanded={mobileSearch}
            onClick={() => setMobileSearch(v => !v)}
            className="sm:hidden"
          />
          <button
            type="button"
            aria-label="Open quick navigation"
            aria-haspopup="dialog"
            aria-keyshortcuts="Control+K Meta+K"
            title={`Quick navigation (${shortcutLabel()})`}
            onClick={onOpenPalette}
            className="btn-icon lg:!px-3 lg:gap-2 lg:border lg:border-surface-border lg:bg-surface-muted"
          >
            <Compass size={20} aria-hidden />
            <span className="hidden lg:inline text-xs text-gray-500">Go to…</span>
            <kbd className="hidden lg:inline rounded border border-surface-border bg-surface-card px-1.5 text-2xs font-mono text-gray-500">{shortcutLabel()}</kbd>
          </button>
          <div className="hidden sm:flex items-center gap-2">
            <button
              onClick={toggle}
              aria-label={masked ? 'Show amounts' : 'Hide amounts'}
              aria-pressed={!masked}
              title={masked ? 'Amounts hidden — click to show' : 'Amounts visible — click to hide'}
              className={`btn-icon ${masked ? '' : '!text-brand-light !bg-brand/10'}`}
            >
              {masked ? <EyeOff size={20} aria-hidden /> : <Eye size={20} aria-hidden />}
            </button>
            <button
              onClick={() => setTheme(THEME_CYCLE[theme])}
              aria-label={`Theme: ${THEME_LABEL[theme]}. Click to change`}
              title={`Theme: ${THEME_LABEL[theme]} (click to change)`}
              className="btn-icon"
            >
              <ThemeIcon size={20} aria-hidden />
            </button>
          </div>
          <UserMenu userName={userName} onLogout={onLogout} onOpenSettings={onOpenSettings} />
        </div>
      </div>

      {mobileSearch && <div className="sm:hidden px-3 pb-2"><StockSearch autoFocus /></div>}

      <div className="hidden md:flex items-stretch h-9 border-t border-surface-border/70 bg-surface-muted/60">
        <div className="flex items-stretch flex-1 min-w-0 overflow-x-auto scrollbar-none [mask-image:linear-gradient(to_right,black_calc(100%-3rem),transparent)]">{liveTicker}</div>
        <div
          className="flex items-center gap-1.5 px-3 border-l border-surface-border/70 shrink-0"
          title={marketOpen ? 'Market open (09:15–15:30 IST)' : 'Market closed'}
          role="status"
        >
          <span className={`w-1.5 h-1.5 rounded-full ${marketOpen ? 'bg-bull animate-pulse' : 'bg-gray-600'}`} aria-hidden />
          <span className={`text-2xs uppercase tracking-widest font-semibold ${marketOpen ? 'text-bull' : 'text-gray-500'}`}>
            {marketOpen ? 'Market live' : 'Market closed'}
          </span>
        </div>
      </div>
    </header>
  );
}
