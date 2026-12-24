import { useEffect, useId, useRef, useState } from 'react';
import type { KeyboardEvent } from 'react';
import { MoreHorizontal } from 'lucide-react';

export interface MenuAction {
  key: string;
  label: string;
  hint?: string;
  Icon?: React.ElementType;
  danger?: boolean;
  disabled?: boolean;
  onSelect: () => void;
}

/** A “more actions” button with a keyboard-operable menu (arrows, Home/End, Escape, click-away). */
export function OverflowMenu({ actions, label = 'More actions' }: { actions: MenuAction[]; label?: string }) {
  const [open, setOpen] = useState(false);
  const root = useRef<HTMLDivElement>(null);
  const trigger = useRef<HTMLButtonElement>(null);
  const menuId = useId();

  useEffect(() => {
    if (!open) return;
    const onDown = (e: MouseEvent) => { if (!root.current?.contains(e.target as Node)) setOpen(false); };
    document.addEventListener('mousedown', onDown);
    root.current?.querySelector<HTMLButtonElement>('[role="menuitem"]:not(:disabled)')?.focus();
    return () => document.removeEventListener('mousedown', onDown);
  }, [open]);

  const items = () => [...(root.current?.querySelectorAll<HTMLButtonElement>('[role="menuitem"]:not(:disabled)') ?? [])];

  const onKeyDown = (e: KeyboardEvent<HTMLDivElement>) => {
    if (!open) return;
    if (e.key === 'Escape') { e.preventDefault(); setOpen(false); trigger.current?.focus(); return; }
    const list = items();
    const at = list.indexOf(document.activeElement as HTMLButtonElement);
    const go = (i: number) => { e.preventDefault(); list[(i + list.length) % list.length]?.focus(); };
    if (e.key === 'ArrowDown') go(at + 1);
    else if (e.key === 'ArrowUp') go(at - 1);
    else if (e.key === 'Home') go(0);
    else if (e.key === 'End') go(list.length - 1);
    else if (e.key === 'Tab') setOpen(false);
  };

  return (
    <div ref={root} className="relative" onKeyDown={onKeyDown}>
      <button ref={trigger} onClick={() => setOpen(o => !o)} aria-haspopup="menu" aria-expanded={open}
              aria-controls={open ? menuId : undefined} aria-label={label} title={label}
              className="btn-secondary hit-target px-2.5 py-2">
        <MoreHorizontal size={20} />
      </button>
      {open && (
        <div id={menuId} role="menu" aria-label={label}
             className="absolute right-0 top-full mt-1.5 z-popover min-w-[15rem] rounded-xl border border-surface-border bg-surface-card shadow-card p-1.5">
          {actions.map(a => (
            <button key={a.key} role="menuitem" disabled={a.disabled}
                    onClick={() => { setOpen(false); trigger.current?.focus(); a.onSelect(); }}
                    className={`w-full flex items-start gap-2 text-left rounded-lg px-2.5 py-2 text-xs transition-colors hover:bg-surface-hover focus:bg-surface-hover focus:outline-none disabled:opacity-50 ${a.danger ? 'text-bear' : 'text-gray-200'}`}>
              {a.Icon && <a.Icon size={16} className="mt-0.5 shrink-0" />}
              <span className="min-w-0">
                <span className="block font-medium">{a.label}</span>
                {a.hint && <span className="block text-2xs text-gray-500 font-normal mt-0.5">{a.hint}</span>}
              </span>
            </button>
          ))}
        </div>
      )}
    </div>
  );
}
