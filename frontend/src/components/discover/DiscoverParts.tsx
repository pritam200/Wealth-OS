import { useEffect, useState } from 'react';
import { createPortal } from 'react-dom';
import { AlertTriangle, ArrowDownRight, ArrowUpRight, HelpCircle, Minus, OctagonAlert, X } from 'lucide-react';
import { ModalShell } from '../shared/Dialog';
import { DecisionReport } from '../decision/DecisionReport';
import { RECOMMENDATION_META, TONE_CLASS, type InvestmentDecision, type Horizon, type Recommendation, type Tone } from '../../api/decision';
import type { RedFlag } from '../../api/discover';

const TONE_ICON: Record<Tone, typeof Minus> = { buy: ArrowUpRight, hold: Minus, sell: ArrowDownRight, none: HelpCircle };

export function LabelPill({ rec, confidence }: { rec: Recommendation; confidence?: string | null }) {
  const meta = RECOMMENDATION_META[rec];
  const Icon = TONE_ICON[meta.tone];
  return (
    <span className={`inline-flex items-center gap-1 text-2xs font-semibold px-1.5 py-0.5 rounded border whitespace-nowrap ${TONE_CLASS[meta.tone]}`}>
      <Icon size={16} aria-hidden />{meta.short}
      {confidence && rec !== 'INSUFFICIENT_DATA' && <span className="font-normal opacity-70">· {confidence.toLowerCase()}</span>}
    </span>
  );
}

/** Red flags with icon + words; compact mode shows a count and lists the reasons in the tooltip. */
export function RedFlags({ flags, compact }: { flags: RedFlag[]; compact?: boolean }) {
  if (flags.length === 0) return compact ? <span className="text-2xs text-gray-600">none</span> : null;
  const high = flags.some(f => f.severity === 'HIGH');
  const Icon = high ? OctagonAlert : AlertTriangle;
  if (compact) {
    return (
      <span title={flags.map(f => `• ${f.message}`).join('\n')}
        className={`inline-flex items-center gap-1 text-2xs whitespace-nowrap ${high ? 'text-bear' : 'text-neutral'}`}>
        <Icon size={16} aria-hidden />{flags.length} red flag{flags.length > 1 ? 's' : ''}
      </span>
    );
  }
  return (
    <ul className="space-y-0.5">
      {flags.map(f => {
        const I = f.severity === 'HIGH' ? OctagonAlert : AlertTriangle;
        return (
          <li key={f.code} className={`flex items-start gap-1 text-2xs ${f.severity === 'HIGH' ? 'text-bear' : 'text-neutral'}`}>
            <I size={16} className="shrink-0 mt-px" aria-label={f.severity === 'HIGH' ? 'Serious red flag' : 'Red flag'} />
            <span>{f.message}</span>
          </li>
        );
      })}
    </ul>
  );
}

/** Loads the full decision for one instrument and shows it in a modal; re-fetches on horizon change. */
export function DecisionLoader({ name, load, initialHorizon, onClose }: {
  name: string; load: (h: Horizon | undefined, signal: AbortSignal) => Promise<InvestmentDecision>;
  initialHorizon?: Horizon; onClose: () => void;
}) {
  const [horizon, setHorizon] = useState<Horizon | undefined>(initialHorizon);
  const [d, setD] = useState<InvestmentDecision | null>(null);
  const [err, setErr] = useState<string | null>(null);
  useEffect(() => {
    const ac = new AbortController();
    setErr(null);
    load(horizon, ac.signal).then(setD).catch(e => { if (!ac.signal.aborted) setErr(e?.response?.data?.message ?? 'Could not load the analysis.'); });
    return () => ac.abort();
  }, [horizon, load]);
  return createPortal(
    <ModalShell onClose={onClose} ariaLabel={`Investment decision: ${name}`} size="lg">
      <div className="flex flex-col flex-1 min-h-0">
        <div className="flex items-center justify-between gap-3 p-4 border-b border-surface-border">
          <h3 className="text-ink font-bold text-sm truncate">{name}</h3>
          <button aria-label="Close" onClick={onClose} className="btn-icon text-gray-500 hover:text-ink"><X size={20} /></button>
        </div>
        <div className="p-4 overflow-y-auto">
          {err ? <p className="text-xs text-bear">{err}</p>
            : d ? <DecisionReport d={d} onHorizonChange={setHorizon} />
            : <p className="text-xs text-gray-500">Analysing — fetching prices, fundamentals, filings and news…</p>}
        </div>
      </div>
    </ModalShell>,
    document.body,
  );
}
