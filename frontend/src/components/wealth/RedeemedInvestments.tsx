import { useState, useEffect, useCallback } from 'react';
import { Landmark, ChevronDown, ChevronUp, Loader2, Sparkles } from 'lucide-react';
import { redemptionApi } from '../../api/redemption';
import type { MfRedemption, DeploymentPlan } from '../../api/redemption';
import { isProceedsInProgress, isSlabTaxedFund } from '../../api/redemption';
import { ProceedsStatusBadge } from './ProceedsStatusBadge';
import { useMaskedText } from '../../hooks/useMasked';
import { clickable } from '../../components/shared/clickable';
import { cx } from '../../components/shared/cx';

const fmtINR = (n: number) =>
  new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR', maximumFractionDigits: 0 }).format(n || 0);

function DeploymentPlanCard({ redemptionId }: { redemptionId: number }) {
  const maskText = useMaskedText();
  const [plan, setPlan] = useState<DeploymentPlan | null>(null);
  const [loading, setLoading] = useState(true);

  useEffect(() => {
    redemptionApi.getDeploymentPlan(redemptionId).then(r => setPlan(r.data)).catch(() => {}).finally(() => setLoading(false));
  }, [redemptionId]);

  if (loading) return <div className="flex items-center gap-2 text-xs text-gray-500 py-2"><Loader2 size={16} className="animate-spin" /> Building deployment plan…</div>;
  if (!plan) return null;

  return (
    <div className="mt-2 tint-surface tone-fuchsia p-2.5">
      <div className="flex items-center gap-1.5 text-2xs font-semibold text-tone-ink mb-2"><Sparkles size={16} aria-hidden /> Reinvestment plan</div>
      <div className="space-y-1.5">
        {plan.tranches.map((t, i) => (
          <div key={i} className="flex items-start justify-between gap-2 text-2xs">
            <div>
              <span className="text-ink font-medium">{t.label}</span>
              <span className="text-gray-500"> ({maskText(`${t.percentOfTotal.toFixed(0)}%`)})</span>
              <div className="text-gray-600">{t.trigger}</div>
            </div>
            <span className="text-gray-300 font-mono shrink-0">{maskText(fmtINR(t.amount))}</span>
          </div>
        ))}
      </div>
      {plan.suitableFunds.length > 0 && (
        <div className="text-2xs text-gray-600 mt-2">Suitable funds already in your portfolio: {plan.suitableFunds.join(', ')}</div>
      )}
      <p className="text-2xs text-gray-700 mt-1.5">{plan.basis}</p>
    </div>
  );
}

function RedemptionCard({ r, onReinvested }: { r: MfRedemption; onReinvested: () => void }) {
  const maskText = useMaskedText();
  const [open, setOpen] = useState(false);
  const [amount, setAmount] = useState('');
  const [targetFund, setTargetFund] = useState('');
  const [saving, setSaving] = useState(false);
  const inProgress = isProceedsInProgress(r);

  const recordReinvestment = async () => {
    if (!amount) return;
    setSaving(true);
    try {
      await redemptionApi.recordReinvestment(r.id, { amount: Number(amount), targetFund: targetFund || undefined });
      setAmount(''); setTargetFund('');
      onReinvested();
    } catch {} finally { setSaving(false); }
  };

  return (
    <div className={cx(
      'relative rounded-lg border border-surface-border bg-surface-card pl-4 pr-3 py-2.5 transition-shadow hover:shadow-md',
      'before:absolute before:left-0 before:top-2 before:bottom-2 before:w-1 before:rounded-full',
      inProgress ? 'before:bg-neutral-vivid' : r.status === 'COMPLETED' ? 'before:bg-bull-vivid' : 'before:bg-sec',
    )}>
      <div className="flex items-center justify-between gap-3 cursor-pointer" {...clickable(() => setOpen(o => !o), open)}>
        <div className="min-w-0">
          <div className="text-ink text-sm font-semibold truncate max-w-[min(100%,28rem)]">{r.fundName ?? r.symbol}</div>
          <div className="text-2xs text-gray-500 mt-0.5">
            Redeemed {r.redemptionDate} · {r.gainType} · {maskText(fmtINR(r.redeemedAmount))}
            {!inProgress && r.status === 'ACTIVE' && <span className="text-neutral"> · {maskText(fmtINR(r.cashRemaining))} left to reinvest</span>}
            {!inProgress && r.status === 'COMPLETED' && <span className="text-bull"> · fully reinvested</span>}
          </div>
          <div className="mt-1.5"><ProceedsStatusBadge r={r} /></div>
        </div>
        {open ? <ChevronUp size={16} className="text-gray-500 shrink-0" /> : <ChevronDown size={16} className="text-gray-500 shrink-0" />}
      </div>
      {open && (
        <div className="mt-2 space-y-2">
          <div className="grid grid-cols-2 gap-2 text-2xs">
            <div className={cx('tint-surface p-2', r.capitalGain >= 0 ? 'tone-bull' : 'tone-bear')}><div className="stat-label text-2xs">Capital Gain</div><div className={`text-money-sm num font-semibold ${r.capitalGain >= 0 ? 'text-bull' : 'text-bear'}`}>{maskText(fmtINR(r.capitalGain))}</div></div>
            <div className="tint-surface tone-amber p-2"><div className="stat-label text-2xs">{isSlabTaxedFund(r.taxTreatment) && r.gainType === 'STCG' ? 'Estimated Tax (at most)' : 'Estimated Tax'}</div><div className="text-money-sm num font-semibold text-ink">{maskText(fmtINR(r.estimatedTax))}</div>{isSlabTaxedFund(r.taxTreatment) && <div className="text-2xs text-gray-600 mt-0.5">{r.gainType === 'STCG' ? 'Debt-type fund: taxed at your slab, priced here at 30%' : 'Non-equity fund: 12.5%, no ₹1.25L exemption'}</div>}</div>
          </div>
          {r.reinvestments.length > 0 && (
            <div className="space-y-1">
              <div className="stat-label text-2xs">Reinvestment history</div>
              {r.reinvestments.map(re => (
                <div key={re.id} className="flex justify-between text-2xs text-gray-400">
                  <span>{re.date}{re.targetFund ? ` · ${re.targetFund}` : ''}</span>
                  <span className="font-mono text-ink">{maskText(fmtINR(re.amount))}</span>
                </div>
              ))}
            </div>
          )}
          {r.status === 'ACTIVE' && <DeploymentPlanCard redemptionId={r.id} />}
          {r.status === 'ACTIVE' && (
            <div className="flex items-center gap-1.5 flex-wrap">
              <input type="number" value={amount} onChange={e => setAmount(e.target.value)} placeholder="Amount" className="input-field text-xs w-24 py-1" />
              <input value={targetFund} onChange={e => setTargetFund(e.target.value)} placeholder="Fund (optional)" className="input-field text-xs w-32 py-1" />
              <button onClick={recordReinvestment} disabled={saving || !amount} className="btn-primary text-xs py-1 px-3">
                {saving ? 'Saving…' : 'Record reinvestment'}
              </button>
            </div>
          )}
        </div>
      )}
    </div>
  );
}

// Tracks mutual funds after they've been redeemed — capital gains/tax, and stays active
// until the full amount has been reinvested, with a staged deployment plan.
export function RedeemedInvestments({ showEmpty = false }: { showEmpty?: boolean }) {
  const [redemptions, setRedemptions] = useState<MfRedemption[] | null>(null);

  const load = useCallback(() => {
    redemptionApi.list().then(r => setRedemptions(r.data)).catch(() => setRedemptions([]));
  }, []);

  useEffect(() => { load(); }, [load]);

  if (!redemptions) return null;
  if (redemptions.length === 0) {
    // Inside its own "Redemption & Reinvestment Tracker" section an empty list rendered nothing,
    // which read as the feature having been removed rather than as "nothing redeemed yet".
    return showEmpty ? (
      <p className="text-xs text-gray-500 py-3">
        No redemptions recorded yet. When you sell units with <b>Sell</b> on a fund, or import a detailed CAS that
        contains redemptions, the money appears here until it is fully reinvested, with a staged plan for putting it back to work.
      </p>
    ) : null;
  }

  return (
    <div className="card tone-amber">
      <div className="flex items-center gap-2.5 mb-3">
        <span className="icon-badge icon-badge-sm" aria-hidden><Landmark size={16} /></span>
        <h3 className="font-semibold text-ink text-sm">Redeemed Investments</h3>
        <span className="badge-tone !h-5 !px-2 num">{redemptions.length}</span>
      </div>
      <div className="space-y-2">
        {redemptions.map(r => <RedemptionCard key={r.id} r={r} onReinvested={load} />)}
      </div>
    </div>
  );
}
