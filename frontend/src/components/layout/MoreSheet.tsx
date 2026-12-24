import { useRef } from 'react';
import { createPortal } from 'react-dom';
import { Search, X } from 'lucide-react';
import { NAV_GROUPS, groupedSections, mobilePrimary } from '../../navigation/registry';
import type { NavGroup, NavSection } from '../../navigation/types';
import { useFocusTrap } from '../../hooks/useFocusTrap';
import { IconButton } from '../shared/Button';
import { TabLink } from './TabLink';
import { cx } from '../shared/cx';
import { BOTTOM_NAV_MAX } from './BottomNav';

interface Props {
  open: boolean;
  onClose: () => void;
  sections: readonly NavSection[];
  groups?: readonly NavGroup[];
  activeTab: number;
  onSelect: (tabId: number) => void;
  onOpenSearch: () => void;
}

/**
 * Mobile "More" sheet: every destination that isn't pinned to the bottom bar, grouped like the
 * desktop sidebar, as a bottom sheet with a focus trap, Esc / backdrop / close-button dismissal
 * and focus restored to the "More" button.
 */
export function MoreSheet({ open, ...rest }: Props) {
  if (!open) return null;
  return <Sheet {...rest} />;
}

function Sheet({ onClose, sections, groups = NAV_GROUPS, activeTab, onSelect, onOpenSearch }: Omit<Props, 'open'>) {
  const panelRef = useRef<HTMLDivElement>(null);
  useFocusTrap(true, panelRef, { onEscape: onClose });

  const pinned = new Set(mobilePrimary(sections).slice(0, BOTTOM_NAV_MAX).map(s => s.id));
  const secondary = groupedSections(sections.filter(s => !pinned.has(s.id)), groups);

  return createPortal(
    <div className="fixed inset-0 z-drawer md:hidden flex items-end">
      <div className="absolute inset-0 bg-black/60 backdrop-blur-[2px]" onClick={onClose} aria-hidden />
      <div
        ref={panelRef}
        role="dialog"
        aria-modal="true"
        aria-label="All pages"
        tabIndex={-1}
        className="panel relative flex flex-col w-full max-h-[85dvh] !rounded-b-none outline-none animate-fade-rise pb-[env(safe-area-inset-bottom)]"
      >
        <div className="flex items-center gap-2 px-4 pt-3 pb-2 shrink-0">
          <h2 className="flex-1 text-base font-bold text-ink">All pages</h2>
          <IconButton Icon={Search} label="Search pages" onClick={() => { onClose(); onOpenSearch(); }} />
          <IconButton Icon={X} label="Close menu" data-autofocus onClick={onClose} />
        </div>
        <div className="flex-1 min-h-0 overflow-y-auto overscroll-contain px-3 pb-3">
          {secondary.map(group => (
            <section key={group.id} aria-label={group.label} className="mb-3">
              <h3 className="px-1 pb-1 text-[0.68rem] font-semibold uppercase tracking-[0.08em] text-gray-600">{group.label}</h3>
              <ul className="grid grid-cols-2 gap-2">
                {group.sections.flatMap(section => section.tabs.map(tab => {
                  const Icon = section.Icon;
                  const on = tab.id === activeTab;
                  const label = section.tabs.length > 1 ? tab.label : section.label;
                  return (
                    <li key={tab.id} className="min-w-0">
                      <TabLink
                        tabId={tab.id}
                        current={on}
                        onSelect={id => { onClose(); onSelect(id); }}
                        className={cx(
                          'flex items-center gap-2.5 min-h-[48px] px-3 py-2 rounded-xl border text-sm leading-tight transition-colors',
                          `tone-${section.accent ?? group.accent ?? 'green'}`,
                          on ? 'bg-tone/10 border-tone/40 text-tone-ink font-semibold' : 'border-surface-border bg-surface-card text-gray-300 active:bg-surface-hover',
                        )}
                      >
                        <span className="side-glyph" aria-hidden><Icon size={16} /></span>
                        <span className="min-w-0 break-words">{label}</span>
                      </TabLink>
                    </li>
                  );
                }))}
              </ul>
            </section>
          ))}
        </div>
      </div>
    </div>,
    document.body,
  );
}
