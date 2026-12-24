import { useState } from 'react';
import { ChevronDown, ChevronUp } from 'lucide-react';
import type { LearnedRule, ReviewRule } from '../../api/review';

const LEARNED_LABEL: Record<LearnedRule['type'], string> = {
  ALIAS: 'Name', DOC_KIND: 'Kind of email', FIELD: 'Correction',
};

interface Props {
  rules: ReviewRule[];
  /** What the importer learned from your edits and rejections. */
  learned?: LearnedRule[];
  onForget: (id: number) => void;
  onForgetLearned?: (type: string, id: number) => void;
}

/** Accepts and rejects the queue applies by itself, and what it learned from your corrections; forgetting one stops it applying. */
export function RememberedDecisions({ rules, learned = [], onForget, onForgetLearned }: Props) {
  const [open, setOpen] = useState(false);
  const activeLearned = learned.filter(l => l.status === 'ACTIVE');
  const total = rules.length + activeLearned.length;
  if (total === 0) return null;
  return (
    <div className="mt-4 border-t border-surface-border pt-2.5">
      <button onClick={() => setOpen(o => !o)} aria-expanded={open} className="btn-ghost text-2xs">
        Remembered decisions (<span className="font-mono tabular-nums">{total}</span>)
        {open ? <ChevronUp size={16} /> : <ChevronDown size={16} />}
      </button>
      {open && (
        <ul className="mt-2 space-y-1.5">
          {rules.map(r => (
            <li key={`rule-${r.id}`} className="flex items-start justify-between gap-2 text-2xs">
              <div className="min-w-0">
                <span className={r.decision === 'REJECT' ? 'text-bear' : 'text-bull'}>
                  {r.decision === 'REJECT' ? 'Not a transaction' : 'Accept'}
                </span>
                <span className="text-gray-400"> · {r.sender}</span>
                <div className="text-gray-600 truncate" title={`${r.subject ?? ''} — ${r.reviewReason ?? ''}`}>
                  {r.subject} — {r.reviewReason}
                </div>
              </div>
              <button onClick={() => onForget(r.id)} className="btn-ghost text-2xs shrink-0">Forget</button>
            </li>
          ))}
          {activeLearned.map(l => (
            <li key={`${l.type}-${l.id}`} className="flex items-start justify-between gap-2 text-2xs">
              <div className="min-w-0">
                <span className="text-brand">{LEARNED_LABEL[l.type]}</span>
                {!l.appliesNow && <span className="text-gray-600"> · waiting for one more confirmation</span>}
                <div className="text-gray-400 truncate" title={l.summary}>{l.summary}</div>
              </div>
              {onForgetLearned && (
                <button onClick={() => onForgetLearned(l.type, l.id)} className="btn-ghost text-2xs shrink-0">Forget</button>
              )}
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}
