import { useCallback, useEffect, useState } from 'react';
import { Target } from 'lucide-react';
import { rebalancingApi, ASSET_CLASSES } from '../../api/rebalancing';
import type { AllocationPlanResponse, AllocationDrift, AssetClass, TargetMix } from '../../api/rebalancing';
import { useMaskedText, useMaskedSentence } from '../../hooks/useMasked';
import { LoadFailure } from '../shared/LoadFailure';
import { errorText } from '../../utils/dates';
import { TrimSuggestionRow } from './ConcentrationRiskCard';

const fmt = (n: number | null | undefined) =>
  n == null ? '—' : new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR', maximumFractionDigits: 0 }).format(n);
const LABEL: Record<AssetClass, string> = { EQUITY: 'Equity', DEBT: 'Debt', GOLD: 'Gold', CASH: 'Cash', OTHER: 'Other' };

function DriftRow({ d }: { d: AllocationDrift }) {
  const maskText = useMaskedText();
  return (
    <div className="grid grid-cols-[4.5rem_1fr_auto] items-center gap-2 text-2xs">
      <span className="text-gray-400">{LABEL[d.assetClass]}</span>
      <div className="relative h-2 bg-surface-hover rounded">
        <div className="absolute inset-y-0 left-0 rounded bg-brand/60" style={{ width: `${Math.min(100, d.actualPct)}%` }} />
        <div className="absolute inset-y-[-2px] w-px bg-gray-300" style={{ left: `${Math.min(100, d.targetPct)}%` }} title={`Target ${d.targetPct}%`} />
      </div>
      <span className={`font-mono ${d.outOfBand ? 'text-neutral' : 'text-gray-400'}`}>
        {d.actualPct.toFixed(1)}% / {d.targetPct}%{' '}
        <span className="text-gray-600">({d.driftPts > 0 ? '+' : ''}{d.driftPts.toFixed(1)} pts, band ±{d.bandPts}{d.outOfBand ? ', outside' : ''})</span>
        {d.gap !== 0 && <span className="text-gray-600"> {maskText(`${d.gap > 0 ? 'add' : 'reduce'} ${fmt(Math.abs(d.gap))}`)}</span>}
      </span>
    </div>
  );
}

/** The user's own target mix, drift against 5/25 bands, and how new money (or a sale) would close it. */
export function TargetMixCard() {
  const maskText = useMaskedText();
  const maskSentence = useMaskedSentence();
  const [plan, setPlan] = useState<AllocationPlanResponse | null>(null);
  const [failed, setFailed] = useState(false);
  const [editing, setEditing] = useState(false);
  const [draft, setDraft] = useState<Record<AssetClass, string>>({ EQUITY: '', DEBT: '', GOLD: '', CASH: '', OTHER: '' });
  const [saveError, setSaveError] = useState<string | null>(null);
  const [newMoney, setNewMoney] = useState('');
  const [appliedMoney, setAppliedMoney] = useState<number | undefined>(undefined);

  const load = useCallback(() => {
    setFailed(false);
    rebalancingApi.getPlan(appliedMoney).then(r => setPlan(r.data)).catch(() => setFailed(true));
  }, [appliedMoney]);
  useEffect(() => { load(); }, [load]);

  const startEdit = () => {
    const t: TargetMix = plan?.targets ?? {};
    setDraft(Object.fromEntries(ASSET_CLASSES.map(c => [c, t[c] != null ? String(t[c]) : ''])) as Record<AssetClass, string>);
    setSaveError(null);
    setEditing(true);
  };
  const draftTotal = ASSET_CLASSES.reduce((s, c) => s + (Number(draft[c]) || 0), 0);
  const save = () => {
    const body: TargetMix = {};
    for (const c of ASSET_CLASSES) if (draft[c].trim() !== '' && Number(draft[c]) > 0) body[c] = Number(draft[c]);
    rebalancingApi.saveTargets(body)
      .then(() => { setEditing(false); load(); })
      .catch(e => setSaveError(errorText(e, 'Could not save the target mix.')));
  };

  return (
    <div className="card">
      <div className="flex items-center gap-2.5 mb-3">
        <div className="icon-badge-brand"><Target size={16} /></div>
        <div className="flex-1">
          <h3 className="font-bold text-ink text-sm">Target mix</h3>
          <p className="text-gray-500 text-2xs">Your own allocation target. A class is flagged only once it drifts past the smaller of 5 points or 25% of its target.</p>
        </div>
        {!editing && <button onClick={startEdit} className="btn-ghost text-2xs">{plan?.targetsSet ? 'Edit' : 'Set target'}</button>}
      </div>

      {editing && (
        <div className="bg-surface-hover rounded p-2.5 mb-3 space-y-2">
          <div className="grid grid-cols-2 md:grid-cols-5 gap-2">
            {ASSET_CLASSES.map(c => (
              <label key={c} className="text-2xs text-gray-500">
                {LABEL[c]} %
                <input type="number" min="0" max="100" step="0.5" value={draft[c]}
                       onChange={e => setDraft(d => ({ ...d, [c]: e.target.value }))} className="input-field text-2xs w-full mt-0.5" />
              </label>
            ))}
          </div>
          <div className="flex items-center gap-2">
            <span className={`text-2xs ${Math.abs(draftTotal - 100) < 0.01 ? 'text-gray-500' : 'text-neutral'}`}>Total {draftTotal}% (must be 100%)</span>
            <button onClick={save} disabled={Math.abs(draftTotal - 100) >= 0.01} className="btn-secondary text-2xs py-1 ml-auto disabled:opacity-50">Save</button>
            <button onClick={() => setEditing(false)} className="btn-ghost text-2xs">Cancel</button>
          </div>
          {saveError && <p className="text-2xs text-bear">{saveError}</p>}
        </div>
      )}

      {failed ? <LoadFailure what="your target mix" onRetry={load} /> : !plan ? (
        <div className="h-10 animate-pulse bg-surface-hover rounded" />
      ) : (
        <>
          {plan.targetsSet && (
            <>
              <div className="space-y-1.5 mb-3">{plan.drift.map(d => <DriftRow key={d.assetClass} d={d} />)}</div>
              <div className="flex flex-wrap items-center gap-2 mb-2">
                <input type="number" min="0" value={newMoney} onChange={e => setNewMoney(e.target.value)}
                       placeholder="New money to invest ₹" aria-label="New money to invest" className="input-field text-2xs flex-1 min-w-[10rem]" />
                <button onClick={() => { const n = Number(newMoney); setAppliedMoney(newMoney.trim() !== '' && n > 0 ? n : undefined); }}
                        className="btn-secondary text-2xs py-1">Plan it</button>
              </div>
              {plan.newMoney && plan.newMoney.amount > 0 && (
                <div className="bg-surface-hover rounded p-2.5 mb-3 text-2xs space-y-1">
                  <div className="text-gray-400">Where {maskText(fmt(plan.newMoney.amount))} would go:</div>
                  {ASSET_CLASSES.filter(c => (plan.newMoney!.split[c] ?? 0) > 0).map(c => (
                    <div key={c} className="flex justify-between"><span className="text-gray-500">{LABEL[c]}</span><span className="font-mono text-gray-300">{maskText(fmt(plan.newMoney!.split[c]))}</span></div>
                  ))}
                  <div className="text-gray-600 pt-1">
                    Afterwards: {plan.newMoney.after.map(d => `${LABEL[d.assetClass]} ${d.actualPct.toFixed(1)}%`).join(', ')}
                  </div>
                </div>
              )}
              {plan.sellAlternatives.length > 0 && (
                <div className="space-y-2 mb-3">
                  <div className="text-2xs text-gray-500">Or, selling instead (lowest tax per rupee first):</div>
                  {plan.sellAlternatives.map((s, i) => <TrimSuggestionRow key={i} s={s} />)}
                </div>
              )}
            </>
          )}
          {plan.unclassified.length > 0 && (
            <div className="text-2xs text-gray-600 mb-2">
              Left out of the mix: {plan.unclassified.map(u => `${u.name} (${maskText(fmt(u.value))}) — ${u.reason}`).join('; ')}
            </div>
          )}
          <ul className="space-y-1">
            {plan.notes.map((n, i) => <li key={i} className="text-2xs text-gray-500">{maskSentence(n)}</li>)}
          </ul>
        </>
      )}
    </div>
  );
}
