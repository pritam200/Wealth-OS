import { useRef } from 'react';
import type { KeyboardEvent, ReactNode } from 'react';
import type { LucideIcon } from 'lucide-react';
import { cx } from './cx';

export interface TabItem<T extends string | number = string> {
  id: T;
  label: ReactNode;
  Icon?: LucideIcon;
  /** Small count/badge after the label. */
  count?: number | string;
  disabled?: boolean;
  /** One-line description under the label (`tiles` variant only). */
  hint?: string;
  /** DOM id for the tab button. Section links scroll to and focus it, and focusing a tab selects it,
   *  so a link to a section that lives in a hidden panel still opens that panel. */
  anchorId?: string;
}

export interface TabsProps<T extends string | number = string> {
  items: readonly TabItem<T>[];
  value: T;
  onChange: (id: T) => void;
  /** `segmented` pill control (default), `underline` page-level tabs, or `tiles` (icon chip + label + hint). */
  variant?: 'segmented' | 'underline' | 'tiles';
  /** Accessible name for the tablist. */
  ariaLabel: string;
  className?: string;
  /** Prefix for tab/panel ids, so a panel can point back at its tab with `aria-labelledby`. */
  idPrefix?: string;
}

/** Keyboard-navigable tab strip (←/→/Home/End). Renders only the tabs — the caller renders the panel. */
export function Tabs<T extends string | number = string>({
  items, value, onChange, variant = 'segmented', ariaLabel, className, idPrefix,
}: TabsProps<T>) {
  const refs = useRef<Array<HTMLButtonElement | null>>([]);

  const onKeyDown = (e: KeyboardEvent<HTMLDivElement>) => {
    const enabled = items.map((t, i) => (t.disabled ? -1 : i)).filter(i => i >= 0);
    const cur = enabled.indexOf(items.findIndex(t => t.id === value));
    let next = -1;
    if (e.key === 'ArrowRight') next = enabled[(cur + 1) % enabled.length];
    else if (e.key === 'ArrowLeft') next = enabled[(cur - 1 + enabled.length) % enabled.length];
    else if (e.key === 'Home') next = enabled[0];
    else if (e.key === 'End') next = enabled[enabled.length - 1];
    if (next < 0) return;
    e.preventDefault();
    onChange(items[next].id);
    refs.current[next]?.focus();
  };

  const variantClass = variant === 'segmented' ? 'segmented max-w-full overflow-x-auto scrollbar-none'
    : variant === 'tiles' ? 'tabs-tiles' : 'tabs-underline';

  return (
    <div role="tablist" aria-label={ariaLabel} onKeyDown={onKeyDown} className={cx(variantClass, className)}>
      {items.map((t, i) => {
        const selected = t.id === value;
        return (
          <button
            key={String(t.id)}
            ref={el => { refs.current[i] = el; }}
            id={t.anchorId ?? (idPrefix ? `${idPrefix}-tab-${t.id}` : undefined)}
            role="tab"
            type="button"
            aria-selected={selected}
            aria-controls={idPrefix ? `${idPrefix}-panel` : undefined}
            tabIndex={selected ? 0 : -1}
            disabled={t.disabled}
            onClick={() => onChange(t.id)}
            onFocus={t.anchorId && !selected ? () => onChange(t.id) : undefined}
            className={variant === 'segmented'
              ? cx('segmented-item', t.disabled && 'opacity-50 cursor-not-allowed')
              : cx(t.disabled && 'opacity-50 cursor-not-allowed')}
          >
            {variant === 'tiles' ? (
              <>
                {t.Icon && <span className="tab-chip" aria-hidden><t.Icon size={20} /></span>}
                <span className="min-w-0">
                  <span className="tab-label">
                    {t.label}
                    {t.count !== undefined && (
                      <span className="ml-1.5 text-2xs num px-1.5 rounded-full bg-surface-hover text-gray-500 font-medium">{t.count}</span>
                    )}
                  </span>
                  {t.hint && <span className="tab-hint">{t.hint}</span>}
                </span>
              </>
            ) : (
              <>
                {t.Icon && <t.Icon size={16} aria-hidden />}
                {t.label}
                {t.count !== undefined && (
                  <span className="text-2xs num px-1.5 rounded-full bg-surface-hover text-gray-500">{t.count}</span>
                )}
              </>
            )}
          </button>
        );
      })}
    </div>
  );
}
