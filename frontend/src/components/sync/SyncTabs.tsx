import { useRef } from 'react';
import type { KeyboardEvent, ReactNode } from 'react';

export interface TabDef<T extends string> {
  id: T;
  label: string;
  Icon: React.ElementType;
  /** Shown as a pill; omitted (not zero) when there is nothing to count for this tab. */
  count?: number;
  /** Highlight the count — something here needs the user. */
  attention?: boolean;
}

interface Props<T extends string> {
  tabs: TabDef<T>[];
  active: T;
  onChange: (id: T) => void;
  label: string;
  children: ReactNode;
}

/** Tabs per the WAI-ARIA pattern: roving tabindex, arrow keys and Home/End move between them. */
export function SyncTabs<T extends string>({ tabs, active, onChange, label, children }: Props<T>) {
  const refs = useRef<Record<string, HTMLButtonElement | null>>({});

  const onKeyDown = (e: KeyboardEvent<HTMLDivElement>) => {
    const at = tabs.findIndex(t => t.id === active);
    let next = -1;
    if (e.key === 'ArrowRight') next = (at + 1) % tabs.length;
    else if (e.key === 'ArrowLeft') next = (at - 1 + tabs.length) % tabs.length;
    else if (e.key === 'Home') next = 0;
    else if (e.key === 'End') next = tabs.length - 1;
    if (next < 0) return;
    e.preventDefault();
    onChange(tabs[next].id);
    refs.current[tabs[next].id]?.focus();
  };

  return (
    <div>
      <div role="tablist" aria-label={label} onKeyDown={onKeyDown}
           className="flex gap-1 overflow-x-auto border-b border-surface-border">
        {tabs.map(t => {
          const selected = t.id === active;
          return (
            <button key={t.id} ref={el => { refs.current[t.id] = el; }} role="tab" id={`sync-tab-${t.id}`}
                    aria-selected={selected} aria-controls={`sync-panel-${t.id}`} tabIndex={selected ? 0 : -1}
                    onClick={() => onChange(t.id)}
                    className={`shrink-0 inline-flex items-center gap-1.5 px-3 py-2.5 text-xs font-semibold border-b-2 -mb-px transition-colors focus-visible:outline focus-visible:outline-2 focus-visible:outline-brand rounded-t-lg ${
                      selected ? 'border-brand text-ink' : 'border-transparent text-gray-500 hover:text-gray-300'}`}>
              <t.Icon size={16} aria-hidden />
              {t.label}
              {t.count != null && (
                <span className={`font-mono tabular-nums text-2xs px-1.5 py-0.5 rounded-full border ${
                  t.attention && t.count > 0 ? 'bg-neutral/10 text-neutral border-neutral/30' : 'bg-surface-hover text-gray-400 border-surface-border'}`}>
                  {t.count}
                </span>
              )}
            </button>
          );
        })}
      </div>
      <div role="tabpanel" id={`sync-panel-${active}`} aria-labelledby={`sync-tab-${active}`} tabIndex={0}
           className="pt-4 focus:outline-none">
        {children}
      </div>
    </div>
  );
}
