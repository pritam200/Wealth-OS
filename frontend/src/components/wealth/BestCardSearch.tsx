import { useEffect, useMemo, useState } from 'react';
import { Calculator, Sparkles, AlertTriangle, Trophy, ChevronDown, ChevronUp, Info, BellRing } from 'lucide-react';
import { cardApi } from '../../api/card';
import { rewardsApi } from '../../api/rewards';
import type { BestCardResponse, CardRanking, ForeignSpend, TransferPartner, ValuationMode } from '../../api/rewards';
import { useMaskedText, useMaskedSentence } from '../../hooks/useMasked';
import { Tabs } from '../shared/Tabs';
import { setRewardsPrefs, useRewardsPrefs } from './rewardsPrefs';
import { MilestoneDetails, MilestoneStrip } from './MilestoneBar';
import { CardThumb } from './CardFace';
import { categoryColor, categoryIcon } from '../../theme/chartTheme';

const fmt = (n: number | null | undefined) =>
  n == null ? '—' : new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR', maximumFractionDigits: 0 }).format(n);
const fmt2 = (n: number) =>
  new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR', maximumFractionDigits: 2 }).format(n);
const num = (n: number) => new Intl.NumberFormat('en-IN').format(n);

const QUICK_AMOUNTS = [1000, 5000, 10000, 25000];

const MODES = [
  { id: 'CASH_FLOOR', label: 'Guaranteed cash' },
  { id: 'BEST_AVAILABLE', label: 'Best available' },
  { id: 'USER_GOAL', label: 'My goal' },
] as const;

const MODE_HELP: Record<ValuationMode, string> = {
  CASH_FLOOR: 'Counts only points that pay money against your bill. No trip or purchase needed.',
  BEST_AVAILABLE: 'Counts the best route for each card, including airline transfers at the mile values you set.',
  USER_GOAL: 'Counts the route that matches your goal; a card without one shows its cash value.',
};

const BASE_GOALS = [
  { id: 'CASHBACK', label: 'Cashback' },
  { id: 'VOUCHERS', label: 'Vouchers' },
  { id: 'TRAVEL', label: 'Travel bookings' },
  { id: 'AIRLINE', label: 'Airline miles' },
  { id: 'HOTEL', label: 'Hotel points' },
];

/**
 * "Which card should I use?" Ranks the user's cards for a purchase by the value of the points it
 * earns (category multipliers, exclusions, caps) under the chosen redemption mode, with fees and any
 * milestone value counted. Every card shows the guaranteed cash value beside the optimistic one.
 */
export function BestCardSearch() {
  const maskText = useMaskedText();
  const maskSentence = useMaskedSentence();
  const prefs = useRewardsPrefs();
  const [categories, setCategories] = useState<string[]>([]);
  const [partners, setPartners] = useState<TransferPartner[]>([]);
  const [category, setCategory] = useState('');
  const [merchant, setMerchant] = useState('');
  const [amount, setAmount] = useState('10000');
  const [channel, setChannel] = useState<'ANY' | 'ONLINE' | 'OFFLINE'>('ANY');
  const [date, setDate] = useState('');
  const [foreignSpend, setForeignSpend] = useState<ForeignSpend>('NONE');
  const [response, setResponse] = useState<BestCardResponse | null>(null);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState('');
  const [showValues, setShowValues] = useState(false);
  const [open, setOpen] = useState<number | null>(null);

  useEffect(() => {
    cardApi.categories()
      .then(r => { setCategories(r.data); if (r.data.length > 0) setCategory(r.data[0]); })
      .catch(() => setCategories([]));
    rewardsApi.partners().then(r => setPartners(r.data)).catch(() => setPartners([]));
  }, []);

  const goals = useMemo(() => [
    ...BASE_GOALS,
    ...partners.filter(p => p.kind === 'AIRLINE').map(p => ({ id: `PARTNER:${p.partnerKey}`, label: p.partnerName })),
  ], [partners]);

  const run = async () => {
    const amt = Number(amount);
    if (!category || !Number.isFinite(amt) || amt <= 0) {
      setError('Pick a category and enter an amount greater than zero.');
      return;
    }
    setLoading(true); setError(''); setResponse(null); setOpen(null);
    try {
      const { data } = await rewardsApi.bestCard({
        amount: amt, category, merchant: merchant.trim() || undefined,
        online: channel === 'ANY' ? undefined : channel === 'ONLINE',
        date: date || undefined,
        foreignSpend: foreignSpend === 'NONE' ? undefined : foreignSpend,
        mode: prefs.mode, goal: prefs.mode === 'USER_GOAL' ? prefs.goal : undefined,
        partnerValues: Object.keys(prefs.partnerValues).length ? prefs.partnerValues : undefined,
      });
      setResponse(data);
    } catch {
      setError('Could not work out a recommendation. Please try again.');
    } finally {
      setLoading(false);
    }
  };

  // Re-run on mode, goal or partner-value changes so the toggle never shows stale rankings.
  const prefsKey = JSON.stringify(prefs);
  useEffect(() => {
    if (response) void run();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [prefsKey]);

  const eligible = (response?.rankings ?? []).filter(r => r.eligible);
  const ineligible = (response?.rankings ?? []).filter(r => !r.eligible);
  const best = eligible[0];
  const partnerRows = response?.partnerAssumptions ? Object.values(response.partnerAssumptions) : partners;

  return (
    <div className="card-elevated">
      <div className="flex items-center gap-2.5 mb-4">
        <span className="chip-icon w-10 h-10 rounded-xl tone-bull" aria-hidden>
          <Calculator size={20} />
        </span>
        <div>
          <h3 className="text-base font-bold text-ink">Which card should I use?</h3>
          <p className="text-2xs text-gray-500">Ranks your cards by what the points are worth, not just how many you earn</p>
        </div>
      </div>

      <p className="stat-label mb-1.5" id="bc-category-label">What are you buying?</p>
      {categories.length === 0
        ? <p className="text-2xs text-gray-500 mb-3">No spend categories could be loaded.</p>
        : (
          <div role="radiogroup" aria-labelledby="bc-category-label" className="grid grid-cols-3 sm:grid-cols-4 lg:grid-cols-6 gap-2 mb-3">
            {categories.map(c => {
              const Icon = categoryIcon(c);
              const on = c === category;
              return (
                <button key={c} type="button" role="radio" aria-checked={on} onClick={() => setCategory(c)}
                  className={`group flex flex-col items-center gap-1.5 rounded-xl border px-2 py-2.5 text-2xs font-medium transition-all ${
                    on ? 'border-brand/50 bg-brand/10 text-ink shadow-sm ring-1 ring-brand/20'
                       : 'border-surface-border bg-surface-card text-gray-500 hover:text-ink hover:border-brand/30 hover:-translate-y-px'}`}>
                  <span className="inline-flex items-center justify-center w-9 h-9 rounded-lg transition-transform group-hover:scale-105"
                    style={{ color: on ? '#fff' : categoryColor(c), background: on ? 'linear-gradient(135deg, rgb(var(--green-from)), rgb(var(--green-to)))' : `color-mix(in srgb, ${categoryColor(c)} 14%, transparent)` }}
                    aria-hidden>
                    <Icon size={20} />
                  </span>
                  <span className="text-center leading-tight">{c}</span>
                </button>
              );
            })}
          </div>
        )}

      <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-5 gap-2.5 mb-2.5">
        <div>
          <label className="stat-label block mb-1" htmlFor="bc-merchant">Merchant <span className="text-gray-600">(optional)</span></label>
          <input id="bc-merchant" value={merchant} onChange={e => setMerchant(e.target.value)}
                 placeholder="e.g. Myntra" className="input-field" />
        </div>
        <div>
          <label className="stat-label block mb-1" htmlFor="bc-amount">Amount</label>
          <input id="bc-amount" value={amount} onChange={e => setAmount(e.target.value)} inputMode="numeric"
                 placeholder="10000" className="input-field font-mono tabular-nums" />
        </div>
        <div>
          <label className="stat-label block mb-1" htmlFor="bc-channel">Paid</label>
          <select id="bc-channel" value={channel} onChange={e => setChannel(e.target.value as typeof channel)} className="input-field">
            <option value="ANY">Online or in store</option>
            <option value="ONLINE">Online</option>
            <option value="OFFLINE">In store</option>
          </select>
        </div>
        <div>
          <label className="stat-label block mb-1" htmlFor="bc-date">Date <span className="text-gray-600">(optional)</span></label>
          <input id="bc-date" type="date" value={date} onChange={e => setDate(e.target.value)} className="input-field" />
        </div>
        <div>
          <label className="stat-label block mb-1" htmlFor="bc-currency">Currency</label>
          <select id="bc-currency" value={foreignSpend} onChange={e => setForeignSpend(e.target.value as ForeignSpend)} className="input-field">
            <option value="NONE">₹ in India</option>
            <option value="FOREIGN_CURRENCY">Foreign currency</option>
            <option value="DCC">₹ abroad (DCC)</option>
          </select>
        </div>
      </div>

      <div className="flex items-center gap-1.5 flex-wrap mb-3">
        {QUICK_AMOUNTS.map(a => (
          <button key={a} onClick={() => setAmount(String(a))}
                  className={`text-2xs font-mono tabular-nums px-2 py-1 rounded-lg border transition-colors ${
                    amount === String(a)
                      ? 'bg-brand/15 text-brand-light border-brand/30'
                      : 'bg-surface-hover text-gray-400 border-surface-border hover:text-gray-200'}`}>
            {fmt(a)}
          </button>
        ))}
      </div>

      <div className="rounded-xl border border-surface-border bg-surface-hover/30 p-2.5 mb-3">
        <div className="flex items-center gap-2 flex-wrap">
          <span className="stat-label">Value points as</span>
          <Tabs ariaLabel="How to value reward points" items={MODES.map(m => ({ id: m.id, label: m.label }))}
                value={prefs.mode} onChange={id => setRewardsPrefs({ mode: id as ValuationMode })} />
          {prefs.mode === 'USER_GOAL' && (
            <select aria-label="Redemption goal" value={prefs.goal} onChange={e => setRewardsPrefs({ goal: e.target.value })}
                    className="input-field w-auto">
              {goals.map(g => <option key={g.id} value={g.id}>{g.label}</option>)}
            </select>
          )}
        </div>
        <p className="text-2xs text-gray-500 mt-1.5">{MODE_HELP[prefs.mode]}</p>

        <button type="button" onClick={() => setShowValues(v => !v)}
                className="mt-1.5 text-2xs text-brand-light inline-flex items-center gap-1" aria-expanded={showValues}>
          {showValues ? <ChevronUp size={16} /> : <ChevronDown size={16} />} Airline mile values (estimates you can change)
        </button>
        {showValues && (
          <div className="mt-2 grid grid-cols-1 sm:grid-cols-3 gap-2">
            {partnerRows.map(p => {
              const mine = prefs.partnerValues[p.partnerKey];
              return (
                <div key={p.partnerKey}>
                  <label className="stat-label block mb-1" htmlFor={`pv-${p.partnerKey}`}>
                    {p.partnerName} · ₹ per {p.unitName}
                  </label>
                  <input id={`pv-${p.partnerKey}`} inputMode="decimal" className="input-field font-mono tabular-nums"
                         placeholder={p.assumedInrPerUnit == null ? 'Set a value' : String(p.assumedInrPerUnit)} value={mine ?? ''}
                         onChange={e => {
                           const next = { ...prefs.partnerValues };
                           const v = Number(e.target.value);
                           if (e.target.value === '' || !Number.isFinite(v) || v < 0) delete next[p.partnerKey];
                           else next[p.partnerKey] = v;
                           setRewardsPrefs({ partnerValues: next });
                         }} />
                  <p className="text-2xs text-gray-600 mt-0.5">
                    {mine != null
                      ? 'Your value.'
                      : p.assumedInrPerUnit == null
                        ? 'Placeholder: no value is assumed, so this route is left out until you set one.'
                        : 'Default is an estimate, not an issuer figure.'}
                  </p>
                </div>
              );
            })}
          </div>
        )}
      </div>

      <div className="flex justify-end mb-3">
        <button onClick={run} disabled={loading} className="btn-primary text-xs">
          {loading ? 'Working…' : <><Sparkles size={16} /> Find best card</>}
        </button>
      </div>

      {error && (
        <div className="flex items-center gap-2 text-2xs text-bear mb-3" role="alert">
          <AlertTriangle size={16} /> {error}
        </div>
      )}

      {response && response.rankings.length === 0 && (
        <p className="text-xs text-gray-500 py-3">Add a card below to see how it ranks.</p>
      )}

      {response && best && (
        <>
          <RankingRow r={best} headline open={open === best.cardId} onToggle={() => setOpen(open === best.cardId ? null : best.cardId)}
                      maskText={maskText} maskSentence={maskSentence} />
          <div className="space-y-1.5 mt-2">
            {eligible.slice(1).map(r => (
              <RankingRow key={r.cardId} r={r} gap={best.netValue - r.netValue} open={open === r.cardId}
                          onToggle={() => setOpen(open === r.cardId ? null : r.cardId)}
                          maskText={maskText} maskSentence={maskSentence} />
            ))}
          </div>

          {ineligible.length > 0 && (
            <p className="text-2xs text-gray-600 mt-2.5">
              {ineligible.length} card{ineligible.length === 1 ? '' : 's'} excluded:{' '}
              {ineligible.map(r => r.ineligibilityNote || r.cardName).join('; ')}
            </p>
          )}

          <div className="mt-3 flex items-start gap-1.5 text-2xs text-gray-500">
            <Info size={16} className="shrink-0 mt-px" />
            <ul className="space-y-0.5">
              {response.assumptions.map(a => <li key={a}>{a}</li>)}
            </ul>
          </div>
        </>
      )}
    </div>
  );
}

interface RowProps {
  r: CardRanking;
  headline?: boolean;
  gap?: number;
  open: boolean;
  onToggle: () => void;
  maskText: (v: string | number) => string;
  maskSentence: (t: string | null | undefined) => string;
}

function RankingRow({ r, headline, gap, open, onToggle, maskText, maskSentence }: RowProps) {
  const program = r.valuationBasis === 'PROGRAM';
  const body = (
    <>
      <div className="flex items-start justify-between gap-3 flex-wrap">
        <div className="flex items-start gap-3 min-w-0">
          <CardThumb name={r.cardName} issuer={r.issuer} network={r.network} className="mt-0.5" />
          <div className="min-w-0">
            <div className="flex items-center gap-2 mb-1 flex-wrap">
              {headline
                ? <span className="badge-solid-bull"><Trophy size={16} aria-hidden /> Use this</span>
                : <span className="text-2xs font-mono tabular-nums text-gray-600">#{r.rank}</span>}
              <span className={`${headline ? 'text-ink font-semibold text-sm' : 'text-xs text-gray-300'} truncate`}>
                {r.cardName}{r.lastFour ? ` ·· ${r.lastFour}` : ''}
              </span>
              {r.variantAssumed && <span className="pill-neutral">Variant assumed</span>}
              {!program && <span className="pill-muted">Saved rate</span>}
            </div>
            <p className="text-2xs text-gray-400">
              {program
                ? <>
                    {r.pointsEarned != null && <><span className="font-mono tabular-nums">{r.pointsEarned === 0 ? 'No' : `${r.pointsEstimated ? '≈' : ''}${num(r.pointsEarned)}`}</span> {r.currencyName?.toLowerCase() ?? 'points'}{r.earnRule ? ` · ${r.earnRule}` : ''}</>}
                  </>
                : r.earnRule}
            </p>
            {r.route && (
              <p className="text-2xs text-gray-500 mt-0.5">
                Redeem: {maskSentence(r.route.description)}{r.route.estimate ? ' (estimate)' : ''}
              </p>
            )}
            {program && r.cashFloorRoute && (
              <p className="text-2xs text-gray-600 mt-0.5">
                Guaranteed cash value <span className="font-mono tabular-nums">{maskText(fmt2(r.cashFloorValue))}</span>
                {' '}(<span className="font-mono tabular-nums">{r.cashFloorPct.toFixed(2)}%</span>)
              </p>
            )}
          </div>
        </div>
        <div className="text-right shrink-0">
          <div className="stat-label mb-0.5">Worth</div>
          <div className={`font-mono tabular-nums font-bold ${headline ? 'text-xl text-bull' : 'text-sm text-gray-200'}`}>
            {maskText(fmt2(r.netValue))}
          </div>
          <div className="text-2xs text-gray-500 font-mono tabular-nums">{r.effectivePct.toFixed(2)}% effective</div>
          {r.friction > 0 && (
            <div className="text-2xs text-gray-500 font-mono tabular-nums">after {maskText(fmt2(r.friction))} fees</div>
          )}
          {gap != null && gap > 0.005 && (
            <div className="text-2xs text-bear font-mono tabular-nums">−{maskText(fmt2(gap))}</div>
          )}
        </div>
      </div>
      {r.why && <p className="text-xs text-gray-300 mt-1.5">{maskSentence(r.why)}</p>}
      {r.reminders.length > 0 && (
        <ul className="mt-2 space-y-1" aria-label="Reminders for this purchase">
          {r.reminders.map(m => (
            <li key={m} className="flex items-start gap-1.5 text-2xs text-gold-light">
              <BellRing size={16} className="shrink-0 mt-px" aria-hidden /> <span>{maskSentence(m)}</span>
            </li>
          ))}
        </ul>
      )}
      <MilestoneStrip milestones={r.milestones} />
      {(r.caveats.length > 0 || r.milestones.length > 0 || r.frictionNotes.length > 0) && (
        <button type="button" onClick={onToggle} aria-expanded={open}
                className="mt-1.5 text-2xs text-brand-light inline-flex items-center gap-1">
          {open ? <ChevronUp size={16} /> : <ChevronDown size={16} />}
          {r.caveats.length + r.frictionNotes.length} note{r.caveats.length + r.frictionNotes.length === 1 ? '' : 's'}
          {r.milestones.length > 0 && ` · ${r.milestones.length} milestone${r.milestones.length === 1 ? '' : 's'}`}
        </button>
      )}
      {open && (
        <>
          <ul className="mt-1.5 space-y-1 text-2xs text-gray-400 list-disc pl-4">
            {r.frictionNotes.map(c => <li key={c}>{maskSentence(c)}</li>)}
            {r.caveats.map(c => <li key={c}>{maskSentence(c)}</li>)}
            {r.milestoneValue > 0 && <li>Includes {maskText(fmt2(r.milestoneValue))} of conditional milestone value.</li>}
          </ul>
          <MilestoneDetails milestones={r.milestones} />
        </>
      )}
    </>
  );
  return headline
    ? <div className="rounded-2xl border border-bull/30 bg-gradient-to-br from-bull/10 via-bull/[0.04] to-transparent p-4 shadow-sm">{body}</div>
    : <div className="rounded-xl border border-surface-border bg-surface-card px-3 py-2.5 hover:border-brand/25 transition-colors">{body}</div>;
}
