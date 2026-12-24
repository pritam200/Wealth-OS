import { useEffect, useId, useMemo, useRef, useState } from 'react';
import type { KeyboardEvent } from 'react';
import { createPortal } from 'react-dom';
import { CornerDownLeft, Search } from 'lucide-react';
import { searchEntries } from '../../navigation/search';
import { prefetchTab } from '../../navigation/prefetch';
import type { PaletteEntry } from '../../navigation/types';
import { useFocusTrap } from '../../hooks/useFocusTrap';
import { cx } from '../shared/cx';

/** True for the Cmd+K (macOS) / Ctrl+K (everything else) shortcut. */
export function isPaletteHotkey(e: Pick<KeyboardEvent, 'key' | 'metaKey' | 'ctrlKey' | 'altKey' | 'shiftKey'>): boolean {
  return e.key.toLowerCase() === 'k' && (e.metaKey || e.ctrlKey) && !e.altKey && !e.shiftKey;
}

export function shortcutLabel(): string {
  const mac = typeof navigator !== 'undefined' && /mac|iphone|ipad/i.test(navigator.platform || navigator.userAgent || '');
  return mac ? '⌘K' : 'Ctrl K';
}

const KIND_LABEL: Record<PaletteEntry['kind'], string> = { page: 'Pages', section: 'Sections', record: 'Records', action: 'Actions' };

export interface CommandPaletteProps {
  open: boolean;
  onClose: () => void;
  entries: readonly PaletteEntry[];
  /** Called for page / section entries after the palette has closed. Actions run themselves. */
  onNavigate: (tabId: number, anchorId?: string) => void;
}

/**
 * Cmd/Ctrl+K quick switcher. ARIA combobox (the input) controlling a listbox of options, with
 * `aria-activedescendant` so DOM focus stays in the input while ↑/↓ move the highlight; Enter
 * activates, Esc closes, Tab is trapped, and focus returns to whatever opened it.
 */
export function CommandPalette({ open, onClose, entries, onNavigate }: CommandPaletteProps) {
  if (!open) return null;
  return <PaletteDialog onClose={onClose} entries={entries} onNavigate={onNavigate} />;
}

function PaletteDialog({ onClose, entries, onNavigate }: Omit<CommandPaletteProps, 'open'>) {
  const [query, setQuery] = useState('');
  const [active, setActive] = useState(0);
  const panelRef = useRef<HTMLDivElement>(null);
  const listRef = useRef<HTMLDivElement>(null);
  const baseId = useId();
  const listId = `${baseId}-list`;
  const titleId = `${baseId}-title`;

  useFocusTrap(true, panelRef, { onEscape: onClose });

  const results = useMemo(() => searchEntries(query, entries), [query, entries]);
  const activeIndex = Math.min(active, Math.max(0, results.length - 1));
  const optionId = (i: number) => `${baseId}-opt-${i}`;

  useEffect(() => {
    document.getElementById(optionId(activeIndex))?.scrollIntoView?.({ block: 'nearest' });
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [activeIndex, results]);

  // Highlighting a destination is a strong hint it is next: get its code and data ready.
  const highlightedTab = results[activeIndex]?.tabId;
  useEffect(() => { if (highlightedTab !== undefined) prefetchTab(highlightedTab); }, [highlightedTab]);

  const choose = (entry: PaletteEntry | undefined) => {
    if (!entry) return;
    onClose();
    if (entry.kind === 'action') { entry.run?.(); return; }
    if (entry.tabId !== undefined) onNavigate(entry.tabId, entry.anchorId);
  };

  const onKeyDown = (e: KeyboardEvent<HTMLInputElement>) => {
    const n = results.length;
    if (e.key === 'ArrowDown') { e.preventDefault(); if (n) setActive((activeIndex + 1) % n); }
    else if (e.key === 'ArrowUp') { e.preventDefault(); if (n) setActive((activeIndex - 1 + n) % n); }
    else if (e.key === 'Home') { e.preventDefault(); setActive(0); }
    else if (e.key === 'End') { e.preventDefault(); setActive(Math.max(0, n - 1)); }
    else if (e.key === 'Enter' && !e.nativeEvent.isComposing) { e.preventDefault(); choose(results[activeIndex]); }
  };

  let lastKind: PaletteEntry['kind'] | null = null;

  return createPortal(
    <div className="fixed inset-0 z-modal flex items-start justify-center px-3 pt-[max(1rem,10dvh)] sm:pt-[14dvh]">
      <div className="absolute inset-0 bg-black/60 backdrop-blur-[2px]" onClick={onClose} aria-hidden />
      <div
        ref={panelRef}
        role="dialog"
        aria-modal="true"
        aria-labelledby={titleId}
        tabIndex={-1}
        className="panel relative flex flex-col w-full max-w-xl max-h-[min(34rem,calc(100dvh-2rem))] overflow-hidden outline-none animate-fade-rise"
      >
        <h2 id={titleId} className="sr-only">Quick navigation</h2>
        <div className="flex items-center gap-3 px-4 border-b border-surface-border shrink-0">
          <Search size={20} aria-hidden className="text-gray-500 shrink-0" />
          <input
            data-autofocus
            type="text"
            role="combobox"
            aria-expanded="true"
            aria-haspopup="listbox"
            aria-controls={listId}
            aria-autocomplete="list"
            aria-activedescendant={results.length ? optionId(activeIndex) : undefined}
            aria-label="Search pages and sections"
            autoComplete="off"
            autoCorrect="off"
            spellCheck={false}
            placeholder="Jump to a page or section…"
            value={query}
            onChange={e => { setQuery(e.target.value); setActive(0); }}
            onKeyDown={onKeyDown}
            className="flex-1 min-w-0 h-14 bg-transparent text-sm text-ink placeholder-gray-600 outline-none"
          />
          <kbd className="hidden sm:inline-flex items-center rounded-md border border-surface-border bg-surface-muted px-1.5 py-0.5 text-2xs font-mono text-gray-500">Esc</kbd>
        </div>

        <div
          ref={listRef}
          id={listId}
          role="listbox"
          aria-label="Results"
          className="flex-1 min-h-0 overflow-y-auto overscroll-contain p-2"
        >
          {results.map((entry, i) => {
            const header = entry.kind !== lastKind ? KIND_LABEL[entry.kind] : null;
            lastKind = entry.kind;
            const isActive = i === activeIndex;
            const Icon = entry.Icon;
            return (
              <div key={entry.id} role="presentation">
                {header && (
                  <div role="presentation" className="px-3 pt-2 pb-1 text-[0.68rem] font-semibold uppercase tracking-[0.08em] text-gray-600">
                    {header}
                  </div>
                )}
                <div
                  id={optionId(i)}
                  role="option"
                  aria-selected={isActive}
                  onMouseMove={() => { if (!isActive) setActive(i); }}
                  onClick={() => choose(entry)}
                  className={cx(
                    'flex items-center gap-3 px-3 min-h-[44px] rounded-lg cursor-pointer text-sm',
                    isActive ? 'bg-brand/10 text-ink' : 'text-gray-300',
                  )}
                >
                  <Icon size={20} aria-hidden className={cx('shrink-0', isActive ? 'text-brand-light' : 'text-gray-500')} />
                  <span className="flex-1 min-w-0">
                    <span className="block truncate font-medium">{entry.label}</span>
                    {entry.context && <span className="block truncate text-2xs text-gray-500">{entry.context}</span>}
                  </span>
                  {isActive && <CornerDownLeft size={16} aria-hidden className="shrink-0 text-gray-500" />}
                </div>
              </div>
            );
          })}
          {results.length === 0 && (
            <p role="presentation" className="px-3 py-10 text-center text-sm text-gray-500">
              No pages or sections match “{query}”.
            </p>
          )}
        </div>

        <div role="status" aria-live="polite" className="sr-only">
          {results.length === 0 ? 'No results' : `${results.length} result${results.length === 1 ? '' : 's'}`}
        </div>
        <div className="hidden sm:flex items-center gap-4 px-4 py-2 border-t border-surface-border bg-surface-muted/60 text-2xs text-gray-500 shrink-0">
          <span><kbd className="font-mono">↑↓</kbd> navigate</span>
          <span><kbd className="font-mono">↵</kbd> open</span>
          <span><kbd className="font-mono">esc</kbd> close</span>
        </div>
      </div>
    </div>,
    document.body,
  );
}
