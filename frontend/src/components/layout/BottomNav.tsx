import { MoreHorizontal } from 'lucide-react';
import { NAV_SECTIONS, mobilePrimary } from '../../navigation/registry';
import type { NavSection } from '../../navigation/types';
import { TabLink } from './TabLink';
import { cx } from '../shared/cx';

interface Props {
  sections?: readonly NavSection[];
  activeTab: number;
  onSelect: (tabId: number) => void;
  onOpenMore: () => void;
  moreOpen?: boolean;
}

/** Most primary destinations the bar can hold; the last slot is always "More". */
export const BOTTOM_NAV_MAX = 4;

/**
 * Mobile primary navigation: a fixed bottom bar (below `md`) with up to four pinned destinations
 * plus a "More" button that opens the sheet with everything else. Pinned destinations come from
 * `mobile` on the registry's sections. The bar sits above the home indicator via the safe-area
 * inset; AppShell pads <main> by the same amount so it never covers content.
 */
export function BottomNav({ sections = NAV_SECTIONS, activeTab, onSelect, onOpenMore, moreOpen = false }: Props) {
  const primary = mobilePrimary(sections).slice(0, BOTTOM_NAV_MAX);
  const activeInPrimary = primary.some(s => s.tabs.some(t => t.id === activeTab));
  const item = 'flex flex-col items-center justify-center gap-0.5 w-full h-full min-h-[44px] text-[0.68rem] font-semibold transition-colors';

  return (
    <nav
      aria-label="Primary"
      className="md:hidden fixed inset-x-0 bottom-0 z-nav bg-surface-card/95 backdrop-blur-md border-t border-surface-border pb-[env(safe-area-inset-bottom)]"
    >
      <ul className="grid h-[var(--bottom-nav-h)]" style={{ gridTemplateColumns: `repeat(${primary.length + 1}, minmax(0, 1fr))` }}>
        {primary.map(section => {
          const Icon = section.Icon;
          const on = section.tabs.some(t => t.id === activeTab);
          return (
            <li key={section.id} className="min-w-0">
              <TabLink
                tabId={section.tabs[0].id}
                current={on}
                onSelect={onSelect}
                className={cx(item, on ? 'text-sec-ink' : 'text-gray-500 active:text-ink')}
              >
                <span className={cx('inline-flex items-center justify-center w-12 h-7 rounded-full transition-colors', on && 'bg-sec/15')}>
                  <Icon size={24} aria-hidden />
                </span>
                <span className="truncate max-w-full px-1">{section.mobile?.label ?? section.label}</span>
              </TabLink>
            </li>
          );
        })}
        <li className="min-w-0">
          <button
            type="button"
            aria-haspopup="dialog"
            aria-expanded={moreOpen}
            aria-label="More pages"
            onClick={onOpenMore}
            className={cx(item, !activeInPrimary || moreOpen ? 'text-sec-ink' : 'text-gray-500 active:text-ink')}
          >
            <span className={cx('inline-flex items-center justify-center w-12 h-7 rounded-full transition-colors', (!activeInPrimary || moreOpen) && 'bg-sec/15')}>
              <MoreHorizontal size={24} aria-hidden />
            </span>
            <span>More</span>
          </button>
        </li>
      </ul>
    </nav>
  );
}
