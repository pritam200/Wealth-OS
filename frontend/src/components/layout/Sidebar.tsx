import { useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react';
import type { KeyboardEvent } from 'react';
import { createPortal } from 'react-dom';
import { ChevronDown, ChevronLeft, ChevronRight, LayoutGrid } from 'lucide-react';
import type { LucideIcon } from 'lucide-react';
import { NAV_GROUPS, groupedSections } from '../../navigation/registry';
import type { NavGroup, NavSection } from '../../navigation/types';
import { Tooltip } from '../shared/Tooltip';
import { TabLink } from './TabLink';
import { cx } from '../shared/cx';
import { BrandLogo } from '../shared/BrandLogo';

export type { NavSection } from '../../navigation/types';
export type SubTab = NavSection['tabs'][number];

interface Props {
  sections: readonly NavSection[];
  groups?: readonly NavGroup[];
  activeTab: number;
  onSelect: (tabId: number) => void;
}

const COLLAPSE_KEY = 'sidebar-collapsed';

function readCollapsed(): boolean {
  try { return window.localStorage.getItem(COLLAPSE_KEY) === '1'; } catch { return false; }
}

type Group = ReturnType<typeof groupedSections>[number];

const sectionTone = (section: NavSection, group?: Group) => `tone-${section.accent ?? group?.accent ?? 'green'}`;
const groupTone = (group: Group) => `tone-${group.accent ?? group.sections[0]?.accent ?? 'green'}`;
const glyphTone = (x: { tint?: string; accent?: string }) => `tone-${x.tint ?? x.accent ?? 'green'}`;

/**
 * Persistent left navigation (desktop, md and up). It is `h-screen sticky top-0`, so it never
 * leaves the viewport, and it is built so it never needs to scroll at common heights either:
 * the sections are collapsed into six groups and only one group is open at a time (the one
 * holding the current page), so the tallest possible state is ~6 group rows + 7 items.
 * Collapse it to a 68px rail and each group becomes one icon that opens a flyout menu.
 * (The inner <nav> keeps `overflow-y-auto` purely as a safety net for very short windows.)
 */
export function Sidebar({ sections, groups = NAV_GROUPS, activeTab, onSelect }: Props) {
  const [collapsed, setCollapsed] = useState(readCollapsed);
  const grouped = groupedSections(sections, groups);
  const activeGroupId = grouped.find(g => g.sections.some(s => s.tabs.some(t => t.id === activeTab)))?.id ?? null;
  const [openGroup, setOpenGroup] = useState<string | null>(activeGroupId);

  // Navigating by any other route (palette, dashboard card, bottom bar) opens the right group.
  useEffect(() => { setOpenGroup(activeGroupId); }, [activeGroupId]);

  const main = grouped.filter(g => !g.utility);
  const utility = grouped.filter(g => g.utility);
  const renderGroup = (group: Group) => {
    if (collapsed) return <RailGroup key={group.id} group={group} activeTab={activeTab} onSelect={onSelect} />;
    // A group with one section is a destination of its own: no folder to open first.
    if (group.sections.length === 1) {
      return (
        <ul key={group.id} className={cx('mb-1', groupTone(group))}>
          <ExpandedSection section={group.sections[0]} group={group} activeTab={activeTab} onSelect={onSelect} />
        </ul>
      );
    }
    return (
      <ExpandedGroup
        key={group.id}
        group={group}
        activeTab={activeTab}
        open={openGroup === group.id}
        onToggle={() => setOpenGroup(g => (g === group.id ? null : group.id))}
        onSelect={onSelect}
      />
    );
  };

  useEffect(() => {
    try { window.localStorage.setItem(COLLAPSE_KEY, collapsed ? '1' : '0'); } catch { /* storage unavailable */ }
  }, [collapsed]);

  return (
    <aside
      aria-label="Primary navigation"
      data-collapsed={collapsed}
      className={cx(
        'hidden md:flex flex-col shrink-0 h-screen sticky top-0 z-nav bg-surface-card/85 backdrop-blur-xl border-r border-surface-border',
        'transition-[width] duration-200 ease-snap',
        collapsed ? 'w-[var(--sidebar-w-collapsed)]' : 'w-[var(--sidebar-w)]',
      )}
    >
      <div className={cx('flex items-center h-14 border-b border-surface-border shrink-0', collapsed ? 'justify-center' : 'px-4')}>
        <BrandLogo compact={collapsed} />
      </div>

      <nav
        aria-label="Sections"
        className={cx('flex-1 min-h-0 py-3 px-2.5', collapsed ? 'overflow-visible flex flex-col items-center gap-1.5' : 'overflow-y-auto')}
      >
        {main.map(renderGroup)}
        {utility.length > 0 && (
          <div className={cx('mt-3 pt-3 border-t border-surface-border', collapsed && 'flex flex-col items-center gap-1.5 w-full')}>
            {utility.map(renderGroup)}
          </div>
        )}
      </nav>

      <button
        type="button"
        aria-label={collapsed ? 'Expand sidebar' : 'Collapse sidebar'}
        aria-pressed={collapsed}
        onClick={() => setCollapsed(c => !c)}
        className="flex items-center justify-center gap-2 h-11 border-t border-surface-border text-xs text-gray-500 hover:text-ink hover:bg-surface-hover transition-colors shrink-0"
      >
        {collapsed ? <ChevronRight size={20} aria-hidden /> : <><ChevronLeft size={20} aria-hidden /> Collapse</>}
      </button>
    </aside>
  );
}

function GroupIcon({ group, size = 16 }: { group: Group; size?: 16 | 20 }) {
  const Icon: LucideIcon = group.Icon ?? group.sections[0]?.Icon ?? LayoutGrid;
  return <Icon size={size} aria-hidden className="shrink-0" />;
}

function ExpandedGroup({ group, activeTab, open, onToggle, onSelect }: {
  group: Group; activeTab: number; open: boolean; onToggle: () => void; onSelect: (tabId: number) => void;
}) {
  const hasActive = group.sections.some(s => s.tabs.some(t => t.id === activeTab));
  const panelId = `nav-group-${group.id || 'ungrouped'}`;
  return (
    <div className={cx('mb-1', groupTone(group))}>
      <button
        type="button"
        onClick={onToggle}
        aria-expanded={open}
        aria-controls={panelId}
        className={cx(
          'flex items-center gap-2.5 w-full h-9 px-2 rounded-lg text-[0.7rem] font-semibold uppercase tracking-[0.08em] transition-colors',
          hasActive ? 'text-ink' : 'text-gray-500 hover:text-ink hover:bg-surface-hover',
        )}
      >
        <span className={cx('group-glyph', glyphTone(group))}><GroupIcon group={group} /></span>
        <span className="flex-1 text-left truncate">{group.label}</span>
        {hasActive && !open && <span aria-hidden className="w-1.5 h-1.5 rounded-full bg-tone shrink-0" />}
        <ChevronDown size={16} aria-hidden className={cx('shrink-0 text-gray-600 transition-transform duration-200', open && 'rotate-180')} />
      </button>
      {open && (
        <ul id={panelId} className="mt-0.5 mb-1.5 space-y-0.5 animate-fade-in">
          {group.sections.map(section => (
            <ExpandedSection key={section.id} section={section} group={group} activeTab={activeTab} onSelect={onSelect} />
          ))}
        </ul>
      )}
    </div>
  );
}

function ExpandedSection({ section, group, activeTab, onSelect }: {
  section: NavSection; group?: Group; activeTab: number; onSelect: (tabId: number) => void;
}) {
  const Icon = section.Icon;
  const isActive = section.tabs.some(t => t.id === activeTab);
  const multi = section.tabs.length > 1;
  const glyph = <span className={cx('side-glyph', glyphTone(section))} aria-hidden><Icon size={16} /></span>;

  if (!multi) {
    return (
      <li className={sectionTone(section, group)}>
        <TabLink tabId={section.tabs[0].id} current={isActive} onSelect={onSelect} className="side-link">
          {glyph}
          <span className="flex-1 truncate">{section.label}</span>
        </TabLink>
      </li>
    );
  }

  return (
    <li className={sectionTone(section, group)}>
      <button
        type="button"
        aria-expanded={isActive}
        data-active={isActive}
        onClick={() => { if (!isActive) onSelect(section.tabs[0].id); }}
        className="side-link"
      >
        {glyph}
        <span className="flex-1 text-left truncate">{section.label}</span>
        <ChevronDown size={16} aria-hidden className={cx('side-chevron shrink-0 text-gray-600 transition-transform duration-200 mr-1', isActive && 'rotate-180')} />
      </button>
      {isActive && (
        <ul className="mt-1 mb-1 ml-[1.35rem] border-l-2 border-tone/25 pl-2 space-y-0.5">
          {section.tabs.map(t => (
            <li key={t.id}>
              <TabLink tabId={t.id} current={activeTab === t.id} onSelect={onSelect} className="side-sublink">
                {t.label}
              </TabLink>
            </li>
          ))}
        </ul>
      )}
    </li>
  );
}

/** The rail button takes the hue of the page you are on when it holds it, else the group's own hue. */
function railTone(group: Group, activeTab: number) {
  const active = group.sections.find(s => s.tabs.some(t => t.id === activeTab));
  return active ? sectionTone(active, group) : groupTone(group);
}

/** Collapsed-rail entry: one icon per group; opens a flyout listing the group's pages. */
function RailGroup({ group, activeTab, onSelect }: { group: Group; activeTab: number; onSelect: (tabId: number) => void }) {
  const [open, setOpen] = useState(false);
  const buttonRef = useRef<HTMLButtonElement>(null);
  const hasActive = group.sections.some(s => s.tabs.some(t => t.id === activeTab));
  const menuId = `rail-menu-${group.id || 'ungrouped'}`;

  const close = useCallback((returnFocus = true) => {
    setOpen(false);
    if (returnFocus) buttonRef.current?.focus();
  }, []);

  return (
    <>
      <Tooltip content={group.label} side="right">
        <button
          ref={buttonRef}
          type="button"
          aria-label={group.label}
          aria-haspopup="menu"
          aria-expanded={open}
          aria-controls={open ? menuId : undefined}
          onClick={() => setOpen(o => !o)}
          data-active={hasActive}
          className={cx('rail-btn', railTone(group, activeTab))}
        >
          <span className={cx('side-glyph rail-glyph', glyphTone(group))}><GroupIcon group={group} size={20} /></span>
        </button>
      </Tooltip>
      {open && (
        <RailFlyout
          id={menuId}
          group={group}
          anchor={buttonRef}
          activeTab={activeTab}
          onClose={close}
          onSelect={tabId => { close(false); onSelect(tabId); }}
        />
      )}
    </>
  );
}

function RailFlyout({ id, group, anchor, activeTab, onClose, onSelect }: {
  id: string; group: Group; anchor: React.RefObject<HTMLButtonElement | null>; activeTab: number;
  onClose: (returnFocus?: boolean) => void; onSelect: (tabId: number) => void;
}) {
  const menuRef = useRef<HTMLDivElement>(null);
  const [pos, setPos] = useState<{ left: number; top: number } | null>(null);

  useLayoutEffect(() => {
    const a = anchor.current?.getBoundingClientRect();
    const m = menuRef.current;
    if (!a || !m) return;
    setPos({
      left: a.right + 12,
      top: Math.max(8, Math.min(a.top, window.innerHeight - m.offsetHeight - 8)),
    });
  }, [anchor]);

  useEffect(() => {
    const items = () => Array.from(menuRef.current?.querySelectorAll<HTMLElement>('[role="menuitem"]') ?? []);
    (items().find(i => i.getAttribute('aria-current') === 'page') ?? items()[0])?.focus();
    const onDown = (e: MouseEvent) => {
      const t = e.target as Node;
      if (!menuRef.current?.contains(t) && !anchor.current?.contains(t)) onClose(false);
    };
    const dismiss = () => onClose(false);
    document.addEventListener('mousedown', onDown);
    window.addEventListener('resize', dismiss);
    return () => {
      document.removeEventListener('mousedown', onDown);
      window.removeEventListener('resize', dismiss);
    };
  }, [anchor, onClose]);

  const onKeyDown = (e: KeyboardEvent<HTMLDivElement>) => {
    const items = Array.from(menuRef.current?.querySelectorAll<HTMLElement>('[role="menuitem"]') ?? []);
    const i = items.indexOf(document.activeElement as HTMLElement);
    if (e.key === 'Escape') { e.preventDefault(); e.stopPropagation(); onClose(); }
    else if (e.key === 'ArrowDown') { e.preventDefault(); items[(i + 1) % items.length]?.focus(); }
    else if (e.key === 'ArrowUp') { e.preventDefault(); items[(i - 1 + items.length) % items.length]?.focus(); }
    else if (e.key === 'Home') { e.preventDefault(); items[0]?.focus(); }
    else if (e.key === 'End') { e.preventDefault(); items[items.length - 1]?.focus(); }
    else if (e.key === 'Tab') onClose(false);
  };

  const tabs = group.sections.flatMap(s => s.tabs.map(t => ({ tab: t, section: s, multi: s.tabs.length > 1 })));

  return createPortal(
    <div
      ref={menuRef}
      id={id}
      role="menu"
      aria-label={group.label}
      onKeyDown={onKeyDown}
      style={{ left: pos?.left ?? 0, top: pos?.top ?? 0, visibility: pos ? 'visible' : 'hidden' }}
      className={cx('fixed z-popover w-64 max-h-[calc(100dvh-1rem)] overflow-y-auto panel p-1.5 space-y-0.5 animate-fade-rise', groupTone(group))}
    >
      <div className="px-3 pt-1.5 pb-1 text-[0.68rem] font-semibold uppercase tracking-[0.08em] text-tone-ink">{group.label}</div>
      {tabs.map(({ tab, section, multi }) => {
        const Icon = section.Icon;
        const on = tab.id === activeTab;
        return (
          <TabLink
            key={tab.id}
            tabId={tab.id}
            current={on}
            onSelect={onSelect}
            role="menuitem"
            className={cx('side-link', sectionTone(section, group))}
          >
            <span className="side-glyph" aria-hidden><Icon size={16} /></span>
            <span className="flex-1 truncate">{multi ? `${section.label}: ${tab.label}` : section.label}</span>
          </TabLink>
        );
      })}
    </div>,
    document.body,
  );
}
