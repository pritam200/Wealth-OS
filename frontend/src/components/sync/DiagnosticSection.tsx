import { useId, useState } from 'react';
import type { ReactNode } from 'react';
import { ChevronDown, ChevronRight } from 'lucide-react';

interface Props {
  title: string;
  Icon: React.ElementType;
  /** Shown beside the title, e.g. a count. */
  badge?: ReactNode;
  /** One line under the title, visible while collapsed. */
  summary?: ReactNode;
  defaultOpen?: boolean;
  /** Called the first time the section opens — for content that is only fetched on demand. */
  onFirstOpen?: () => void;
  children: ReactNode;
}

/** A titled, keyboard-operable collapsible block used for the settings and diagnostics lists. */
export function DiagnosticSection({ title, Icon, badge, summary, defaultOpen = false, onFirstOpen, children }: Props) {
  const [open, setOpen] = useState(defaultOpen);
  const [opened, setOpened] = useState(defaultOpen);
  const bodyId = useId();

  const toggle = () => {
    if (!open && !opened) { setOpened(true); onFirstOpen?.(); }
    setOpen(o => !o);
  };

  return (
    <section className="rounded-xl border border-surface-border bg-surface-card/40">
      <h3>
        <button onClick={toggle} aria-expanded={open} aria-controls={bodyId}
                className="w-full flex items-center gap-2.5 px-3 py-2.5 text-left rounded-xl focus-visible:outline focus-visible:outline-2 focus-visible:outline-brand">
          <Icon size={16} className="text-gray-500 shrink-0" />
          <span className="min-w-0 flex-1">
            <span className="flex items-center gap-2 flex-wrap">
              <span className="text-xs font-semibold text-ink">{title}</span>
              {badge}
            </span>
            {summary && <span className="block text-2xs text-gray-500 mt-0.5">{summary}</span>}
          </span>
          {open ? <ChevronDown size={16} className="text-gray-500 shrink-0" /> : <ChevronRight size={16} className="text-gray-500 shrink-0" />}
        </button>
      </h3>
      {open && <div id={bodyId} className="px-3 pb-3">{children}</div>}
    </section>
  );
}
