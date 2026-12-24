import { AlertTriangle, ListChecks, Route, Target } from 'lucide-react';
import { cardApi } from '../../api/card';
import type { CardVerdict, CardVerdictKind, OptimizerResult, ThresholdGap } from '../../api/card';
import { useCachedQuery } from '../../data/useCachedQuery';
import { useMaskedText, useMaskedSentence } from '../../hooks/useMasked';
import { ProgressBar } from '../shared/Progress';
import { CardThumb } from './CardFace';

const fmt = (n: number | null | undefined) =>
  n == null ? '—' : new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR', maximumFractionDigits: 0 }).format(n);

const VERDICT: Record<CardVerdictKind, { label: string; pill: string }> = {
  KEEP: { label: 'Keep', pill: 'pill-bull' },
  DOWNGRADE: { label: 'Downgrade', pill: 'pill-neutral' },
  UNDERUSED: { label: 'Underused', pill: 'pill-neutral' },
  CANCEL: { label: 'Cancel', pill: 'pill-bear' },
  UNKNOWN: { label: 'Not enough data', pill: 'pill-muted' },
};

const WINDOW: Record<string, string> = {
  CALENDAR_MONTH: 'month', STATEMENT_CYCLE: 'month', CALENDAR_QUARTER: 'quarter', OFFSET_QUARTER: 'quarter', CARD_YEAR: 'year',
};

/**
 * The yearly review: each card's verdict against the user's own spend (fee counted with GST), which card
 * each category should go on, and how far that plan leaves each card from its verified thresholds.
 */
export function CardYearReview() {
  const q = useCachedQuery<OptimizerResult>('/api/cards/optimizer', () => cardApi.optimizer().then(r => r.data));
  const maskText = useMaskedText();
  const maskSentence = useMaskedSentence();
  const data = q.data;

  return (
    <div className="card card-accent tone-amber">
      <h3 className="section-title">
        <span className="icon-badge icon-badge-sm" aria-hidden><ListChecks size={16} /></span> Yearly card review
      </h3>
      {!data && q.error == null && <p className="text-2xs text-gray-500">Working out your card verdicts…</p>}
      {q.error != null && !data && <p className="text-2xs text-bear" role="alert">Could not load the card review. Please try again.</p>}
      {data && data.portfolio.length === 0 && <p className="text-2xs text-gray-500">Add a card to see whether it pays for itself.</p>}
      {data && data.portfolio.length > 0 && (
        <>
          <p className="text-2xs text-gray-500 mb-3">
            From your last {data.spendWindow.days} days of spend, scaled to a year
            ({maskText(fmt(data.spendWindow.projectedAnnualSpend))}). Fees include 18% GST.
          </p>
          {data.uncategorisedPct >= 15 && (
            <div className="flex items-start gap-1.5 text-2xs text-neutral mb-3" role="note">
              <AlertTriangle size={16} className="shrink-0 mt-px" aria-hidden />
              <span>
                <span className="font-mono tabular-nums">{Math.round(data.uncategorisedPct)}%</span> of your card spend has no
                category, so no card gets credit for it. Categorise it in Expenses to complete these figures.
              </span>
            </div>
          )}

          <div className="space-y-2">
            {data.portfolio.map(v => <VerdictRow key={`${v.cardId}-${v.cardName}`} v={v} maskText={maskText} maskSentence={maskSentence} />)}
          </div>

          <div className="grid grid-cols-3 gap-2 mt-3 tint-surface p-2.5">
            <Total label="Rewards" value={maskText(fmt(data.totalProjectedRewards))} />
            <Total label="Fees with GST" value={maskText(fmt(data.totalAnnualFees))} />
            <Total label="Net" value={maskText(fmt(data.totalNetValue))} tone={data.totalNetValue >= 0 ? 'text-bull' : 'text-bear'} />
          </div>

          <SpendPlan data={data} maskText={maskText} />

          {data.caveats.filter(Boolean).length > 0 && (
            <ul className="mt-3 space-y-0.5 text-2xs text-gray-500 list-disc pl-4">
              {data.caveats.filter(Boolean).map(c => <li key={c}>{maskSentence(c)}</li>)}
            </ul>
          )}
        </>
      )}
    </div>
  );
}

function Total({ label, value, tone }: { label: string; value: string; tone?: string }) {
  return (
    <div>
      <div className="stat-label mb-0.5">{label}</div>
      <div className={`text-xs font-mono tabular-nums font-semibold ${tone ?? 'text-gray-200'}`}>{value}</div>
    </div>
  );
}

function VerdictRow({ v, maskText, maskSentence }: {
  v: CardVerdict; maskText: (s: string | number) => string; maskSentence: (s: string | null | undefined) => string;
}) {
  const meta = VERDICT[v.verdict] ?? VERDICT.UNKNOWN;
  const net = v.netValue ?? 0;
  return (
    <div className="tint-surface p-3">
      <div className="flex items-center justify-between gap-2 mb-1.5">
        <span className="flex items-center gap-2.5 min-w-0">
          <CardThumb name={v.cardName} />
          <span className="text-sm text-ink font-semibold truncate">{v.cardName}</span>
        </span>
        <span className={meta.pill}>{meta.label}</span>
      </div>
      <div className="grid grid-cols-3 gap-2 mb-1.5">
        <div>
          <div className="stat-label mb-0.5">Rewards a year</div>
          <div className="text-xs font-mono tabular-nums text-gray-200">{maskText(fmt(v.projectedAnnualRewards))}</div>
        </div>
        <div>
          <div className="stat-label mb-0.5">Fee with GST</div>
          <div className="text-xs font-mono tabular-nums text-gray-200">{fmt(v.annualFeeWithGst)}</div>
        </div>
        <div>
          <div className="stat-label mb-0.5">Net</div>
          <div className={`text-xs font-mono tabular-nums font-semibold ${net >= 0 ? 'text-bull' : 'text-bear'}`}>
            {net >= 0 ? '+' : ''}{maskText(fmt(net))}
          </div>
        </div>
      </div>
      {v.feeWaiverSpend != null && v.feeWaiverProgress != null && (
        <div className="mb-1.5">
          <ProgressBar value={Math.round(v.feeWaiverProgress * 100)} tone={v.feeWaiverProgress >= 1 ? 'bull' : 'neutral'}
                       label={`Progress to the ${fmt(v.feeWaiverSpend)} fee waiver`} height="sm" />
          <p className="text-2xs text-gray-500 mt-0.5">
            Fee waived at <span className="font-mono tabular-nums">{fmt(v.feeWaiverSpend)}</span> a year
            {' '}(<span className="font-mono tabular-nums">{Math.round(v.feeWaiverProgress * 100)}%</span> there on your spend)
          </p>
        </div>
      )}
      {v.verdictBasis && <p className="text-2xs text-gray-400">{maskSentence(v.verdictBasis)}</p>}
      <p className="text-2xs text-gray-600 mt-0.5">
        {v.rewardBasis === 'ISSUER_EARN_TABLE' ? "Valued from the issuer's earn table at guaranteed cash value." : 'Valued from the reward rates saved on the card.'}
      </p>
    </div>
  );
}

function SpendPlan({ data, maskText }: { data: OptimizerResult; maskText: (s: string | number) => string }) {
  const plan = data.allocation;
  if (!plan || (plan.rows.length === 0 && plan.thresholds.length === 0)) return null;
  const gaps = plan.thresholds.filter(t => !t.reached);
  const reached = plan.thresholds.filter(t => t.reached);
  return (
    <div className="mt-4">
      <h4 className="stat-label flex items-center gap-1.5 mb-2"><Route size={16} aria-hidden /> Where to put each kind of spend</h4>
      {plan.rows.length > 0 && (
        <div className="overflow-x-auto">
          <table className="w-full text-2xs">
            <thead>
              <tr className="text-left text-gray-500">
                <th className="font-medium py-1 pr-2">Category</th>
                <th className="font-medium py-1 pr-2 text-right">A year</th>
                <th className="font-medium py-1 pr-2">Use</th>
                <th className="font-medium py-1 text-right">Earns</th>
              </tr>
            </thead>
            <tbody>
              {plan.rows.map(r => (
                <tr key={r.category} className="border-t border-surface-border align-top">
                  <td className="py-1.5 pr-2 text-gray-300">{r.category}</td>
                  <td className="py-1.5 pr-2 text-right font-mono tabular-nums text-gray-400">{maskText(fmt(r.annualSpend))}</td>
                  <td className="py-1.5 pr-2">
                    {r.cardName
                      ? <>
                          <span className="text-gray-200">{r.cardName}</span>
                          {r.runnerUp && r.runnerUpValue != null && r.annualValue != null && (
                            <span className="block text-gray-600">
                              beats {r.runnerUp} by <span className="font-mono tabular-nums">{maskText(fmt(r.annualValue - r.runnerUpValue))}</span>
                            </span>
                          )}
                        </>
                      : <span className="text-gray-600">No card earns a stated reward here</span>}
                  </td>
                  <td className="py-1.5 text-right font-mono tabular-nums text-bull">
                    {r.annualValue == null ? '—' : maskText(fmt(r.annualValue))}
                    {r.effectivePct != null && <span className="block text-gray-500">{r.effectivePct.toFixed(2)}%</span>}
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}

      {plan.thresholds.length > 0 && (
        <>
          <h4 className="stat-label flex items-center gap-1.5 mt-3 mb-1.5"><Target size={16} aria-hidden /> Milestones and waivers on this plan</h4>
          <ul className="space-y-1.5">
            {[...gaps, ...reached].map(g => <GapRow key={`${g.cardId}-${g.milestoneKey}`} g={g} maskText={maskText} />)}
          </ul>
        </>
      )}
      {plan.notes.length > 0 && (
        <ul className="mt-2 space-y-0.5 text-2xs text-gray-600 list-disc pl-4">
          {plan.notes.map(n => <li key={n}>{n}</li>)}
        </ul>
      )}
    </div>
  );
}

function GapRow({ g, maskText }: { g: ThresholdGap; maskText: (s: string | number) => string }) {
  const per = WINDOW[g.window] ?? 'period';
  const pct = g.threshold > 0 ? Math.min(100, Math.round((g.plannedPerWindow / g.threshold) * 100)) : 0;
  return (
    <li className="tint-surface p-2.5">
      <div className="flex items-start justify-between gap-2">
        <div className="min-w-0">
          <p className="text-2xs text-gray-200 font-medium">{g.cardName} · {g.name}</p>
          <p className="text-2xs text-gray-500">
            <span className="font-mono tabular-nums">{fmt(g.threshold)}</span> a {per}
            {g.rewardLabel && <> → {g.rewardLabel}</>}
          </p>
        </div>
        <span className={g.reached ? 'pill-bull' : 'pill-neutral'}>
          {g.reached ? 'Reached' : <>{maskText(fmt(g.shortfall))} short</>}
        </span>
      </div>
      <div className="mt-1.5">
        <ProgressBar value={pct} tone={g.reached ? 'bull' : 'neutral'} height="sm"
                     label={`${g.name}: ${pct}% of the threshold on this plan`} />
      </div>
      <p className="text-2xs text-gray-600 mt-0.5">
        Plan puts <span className="font-mono tabular-nums">{maskText(fmt(g.plannedPerWindow))}</span> a {per} on this card.
      </p>
    </li>
  );
}
