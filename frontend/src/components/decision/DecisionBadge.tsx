import { useState } from 'react';
import { createPortal } from 'react-dom';
import { X, ArrowUpRight, ArrowDownRight, Minus, HelpCircle } from 'lucide-react';
import { ModalShell } from '../shared/Dialog';
import { DecisionReport } from './DecisionReport';
import { RECOMMENDATION_META, TONE_CLASS, type InvestmentDecision, type Horizon, type Tone } from '../../api/decision';

const TONE_ICON: Record<Tone, typeof Minus> = { buy: ArrowUpRight, hold: Minus, sell: ArrowDownRight, none: HelpCircle };

export function DecisionModal({ d, name, onClose, onHorizonChange }: {
  d: InvestmentDecision; name: string; onClose: () => void; onHorizonChange?: (h: Horizon) => void;
}) {
  return (
    <ModalShell onClose={onClose} ariaLabel={`Investment decision: ${name}`} size="lg">
      <div className="flex flex-col flex-1 min-h-0">
        <div className="flex items-center justify-between gap-3 p-4 border-b border-surface-border">
          <h3 className="text-ink font-bold text-sm truncate">{name}</h3>
          <button aria-label="Close" onClick={onClose} className="btn-icon text-gray-500 hover:text-ink"><X size={20} /></button>
        </div>
        <div className="p-4 overflow-y-auto"><DecisionReport d={d} onHorizonChange={onHorizonChange} /></div>
      </div>
    </ModalShell>
  );
}

/** Compact label for a table cell; opens the full report. */
export function DecisionBadge({ d, name, onHorizonChange }: { d: InvestmentDecision; name: string; onHorizonChange?: (h: Horizon) => void }) {
  const [open, setOpen] = useState(false);
  const meta = RECOMMENDATION_META[d.recommendation];
  const Icon = TONE_ICON[meta.tone];
  const why = d.holdJustification ?? (d.recommendation === 'INSUFFICIENT_DATA' ? d.summary : d.keyReasons[0] ?? d.summary);
  const conf = d.recommendation === 'INSUFFICIENT_DATA' ? '' : ` · ${d.confidence.toLowerCase()} confidence`;
  return (
    <>
      <button type="button" onClick={e => { e.stopPropagation(); setOpen(true); }}
        title={`${meta.label}${conf}\n${why}\n\nClick for the full analysis`}
        className={`inline-flex items-center gap-1 text-2xs font-semibold px-1.5 py-0.5 rounded border cursor-pointer hover:brightness-125 ${TONE_CLASS[meta.tone]}`}>
        <Icon size={16} /> {meta.short}
        {d.recommendation !== 'INSUFFICIENT_DATA' && <span className="font-normal opacity-70">· {d.confidence[0]}</span>}
      </button>
      {open && createPortal(<DecisionModal d={d} name={name} onClose={() => setOpen(false)} onHorizonChange={onHorizonChange} />, document.body)}
    </>
  );
}
