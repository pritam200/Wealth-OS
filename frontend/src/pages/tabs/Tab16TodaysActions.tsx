import { useState, useCallback, useMemo, useEffect, useRef } from 'react';
import { createPortal } from 'react-dom';
import {
  TrendingUp, TrendingDown, Coins, PauseCircle, Eye, HelpCircle,
  RefreshCw, AlertTriangle, ChevronDown, ChevronUp, ShieldAlert,
  Check, Clock, X, StickyNote, Wallet, FileSearch, ListTodo, PiggyBank, ListChecks,
} from 'lucide-react';
import type {
  TodaysActionsResponse, BuyAction, SellReduceAction, HoldAction, WatchAction, NotAnalysed,
} from '../../api/todaysActions';
import { actionsApi } from '../../api/actions';
import type { ActionItem, ActionStatus, ActionType } from '../../api/actions';
import { useMaskedText } from '../../hooks/useMasked';
import { AssetAllocationRing } from '../../components/shared/AssetAllocationRing';
import { DecisionModal } from '../../components/decision/DecisionBadge';
import { InvestSavingsCard } from '../../components/wealth/InvestSavingsCard';
import { HORIZONS, type InvestmentDecision, type Confidence, type Horizon } from '../../api/decision';
import { useHorizonStore } from '../../store/horizonStore';
import { ScrollRegion, StickyToolbar, TabWorkspace } from '../../components/shared/Workspace';
import { Skeleton } from '../../components/shared/Skeleton';
import { useCachedQuery } from '../../data/useCachedQuery';
import { Q } from '../../data/queries';
import { setQueryData } from '../../data/queryCache';

const fmt = (n: number | null | undefined) =>
  n == null ? '—' : new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR', maximumFractionDigits: 0 }).format(n);
const fmtPct = (n: number | null | undefined) =>
  n == null ? '—' : `${n >= 0 ? '+' : ''}${n.toFixed(1)}%`;

const SNOOZE_DAYS = 7;
const isoInDays = (days: number) => {
  const d = new Date();
  d.setDate(d.getDate() + days);
  return d.toISOString().slice(0, 10);
};

/* ── Action triggers ────────────────────────────────────────────────────────────────────
   Execute records that the user placed the trade with their broker — it does NOT change any
   holding. The portfolio moves only when the resulting transaction is booked (manually or via
   the broker's email import), which is what keeps advice and the ledger independent.        */
function ActionTriggers({ resolved, onResolve, busy }: {
  resolved?: ActionItem; busy: boolean;
  onResolve: (status: ActionStatus, snoozedUntil?: string, note?: string) => void;
}) {
  const [noteOpen, setNoteOpen] = useState(false);
  const [noteText, setNoteText] = useState(resolved?.note ?? '');

  if (resolved && resolved.status !== 'PENDING') {
    const tone = resolved.status === 'EXECUTED' ? 'pill-bull'
      : resolved.status === 'SKIPPED' ? 'pill-muted' : 'pill-neutral';
    const label = resolved.status === 'EXECUTED' ? 'Done'
      : resolved.status === 'SKIPPED' ? 'Not doing it'
      : `Reminder on ${resolved.snoozedUntil ?? '—'}`;
    return (
      <div className="flex items-center gap-2 flex-wrap">
        <span className={tone}>
          {resolved.status === 'EXECUTED' && <Check size={16} />}
          {resolved.status === 'SNOOZED' && <Clock size={16} />}
          {label}
        </span>
        {resolved.note && <span className="text-2xs text-gray-500 italic truncate">“{resolved.note}”</span>}
        <button onClick={() => onResolve('PENDING')} disabled={busy}
                className="text-2xs text-gray-500 hover:text-gray-300 underline">
          Undo
        </button>
      </div>
    );
  }

  return (
    <div className="space-y-2">
      <div className="flex items-center gap-1.5 flex-wrap">
        <button onClick={() => onResolve('EXECUTED')} disabled={busy}
                className="inline-flex items-center gap-1 text-2xs font-semibold px-2.5 py-1 rounded-lg bg-bull/10 text-bull border border-bull/25 hover:bg-bull/20 transition-colors disabled:opacity-50">
          <Check size={16} /> I did this
        </button>
        <button onClick={() => onResolve('SNOOZED', isoInDays(SNOOZE_DAYS))} disabled={busy}
                className="inline-flex items-center gap-1 text-2xs font-semibold px-2.5 py-1 rounded-lg bg-neutral/10 text-neutral border border-neutral/25 hover:bg-neutral/20 transition-colors disabled:opacity-50">
          <Clock size={16} /> Remind me in {SNOOZE_DAYS} days
        </button>
        <button onClick={() => onResolve('SKIPPED')} disabled={busy}
                className="inline-flex items-center gap-1 text-2xs font-semibold px-2.5 py-1 rounded-lg bg-surface-hover text-gray-400 border border-surface-border hover:text-gray-200 transition-colors disabled:opacity-50">
          <X size={16} /> Not doing it
        </button>
        <button onClick={() => setNoteOpen(o => !o)} disabled={busy}
                className="inline-flex items-center gap-1 text-2xs font-medium px-2 py-1 rounded-lg text-gray-500 hover:text-gray-300 transition-colors">
          <StickyNote size={16} /> Add a note
        </button>
      </div>
      {noteOpen && (
        <div className="flex items-center gap-1.5">
          <input value={noteText} onChange={e => setNoteText(e.target.value)}
                 placeholder="Why you're taking (or not taking) this action"
                 className="input-field text-2xs py-1" style={{ minHeight: 28 }} />
          <button onClick={() => { onResolve('PENDING', undefined, noteText); setNoteOpen(false); }}
                  className="btn-secondary text-2xs py-1 px-2 shrink-0">Save</button>
        </div>
      )}
    </div>
  );
}

/** Opens everything behind an action: each dimension, the evidence, quality checks, plan and sources. */
function FullAnalysis({ decision, name }: { decision?: InvestmentDecision | null; name: string }) {
  const [open, setOpen] = useState(false);
  if (!decision) return null;
  return (
    <>
      <button onClick={() => setOpen(true)} className="inline-flex items-center gap-1 text-2xs text-brand-light hover:text-ink">
        <FileSearch size={16} /> See full analysis
      </button>
      {open && createPortal(<DecisionModal d={decision} name={name} onClose={() => setOpen(false)} />, document.body)}
    </>
  );
}

/** The decision's key reasons and risks as short bullets — the "why" at a glance. */
function WhyBullets({ decision }: { decision?: InvestmentDecision | null }) {
  const pos = decision?.keyReasons?.slice(1, 3) ?? [];
  const risks = decision?.risks?.slice(0, 2) ?? [];
  if (pos.length + risks.length === 0) return null;
  return (
    <ul className="space-y-0.5 mb-1.5">
      {pos.map((p, i) => <li key={`p${i}`} className="text-2xs text-gray-400 flex gap-1.5"><span className="text-bull">+</span>{p}</li>)}
      {risks.map((r, i) => <li key={`r${i}`} className="text-2xs text-gray-400 flex gap-1.5"><span className="text-bear">−</span>{r}</li>)}
    </ul>
  );
}

/* ── Collapsible section shell ── */
function Section({ title, subtitle, icon, count, tone, children, defaultOpen = true }: {
  title: string; subtitle?: string; icon: React.ReactNode; count: number; tone: string; children: React.ReactNode; defaultOpen?: boolean;
}) {
  const [open, setOpen] = useState(defaultOpen);
  if (count === 0) return null;
  return (
    <div className="card">
      <button onClick={() => setOpen(o => !o)} className="row-split w-full">
        <h3 className="section-title mb-0 flex items-center gap-2">
          {icon} {title}
          <span className={`text-2xs px-1.5 py-0.5 rounded-full font-mono ${tone}`}>{count}</span>
        </h3>
        {open ? <ChevronUp size={16} className="text-gray-500" /> : <ChevronDown size={16} className="text-gray-500" />}
      </button>
      {subtitle && <p className="text-xs text-gray-500 mt-1">{subtitle}</p>}
      {open && <div className="mt-4 space-y-2.5">{children}</div>}
    </div>
  );
}

// How complete and consistent the evidence is — not a probability of profit.
function ConfidenceBadge({ confidence }: { confidence: Confidence | null }) {
  if (confidence == null) return null;
  return <span className="pill-muted" title="How complete and consistent the evidence is — not a probability of profit">
    {confidence.toLowerCase()} confidence</span>;
}

function AssetTag({ assetType }: { assetType: string }) {
  const label = assetType === 'PORTFOLIO' ? 'Portfolio' : assetType === 'SUBSCRIPTION' ? 'Subscription' : assetType === 'MF' ? 'Fund' : 'Stock';
  return <span className="pill-muted">{label}</span>;
}

/* Queue card shell — neutral surface with a single coloured left rail for direction, so the
   action's meaning is legible without tinting the whole container. */
function QueueCard({ rail, dimmed, children }: { rail: string; dimmed?: boolean; children: React.ReactNode }) {
  return (
    <div className={`rounded-xl border border-surface-border bg-surface-hover/40 p-3 relative overflow-hidden transition-opacity ${dimmed ? 'opacity-55' : ''}`}>
      <span className="absolute left-0 top-0 bottom-0 w-[3px]" style={{ background: rail }} />
      <div className="pl-2">{children}</div>
    </div>
  );
}

function BuyCard({ a, resolved, onResolve, busy }: {
  a: BuyAction; resolved?: ActionItem; busy: boolean;
  onResolve: (s: ActionStatus, until?: string, note?: string) => void;
}) {
  const maskText = useMaskedText();
  return (
    <QueueCard rail="#10B981" dimmed={!!resolved && resolved.status !== 'PENDING'}>
      <div className="flex items-start justify-between gap-2 mb-1.5">
        <div className="min-w-0">
          <div className="flex items-center gap-2 flex-wrap">
            <span className="text-ink text-sm font-semibold truncate">{a.name}</span>
            <AssetTag assetType={a.assetType} />
            <span className="pill-bull">{a.decision.recommendation === 'STRONG_BUY' ? 'Strong buy' : 'Buy'}</span>
          </div>
          <div className="text-2xs text-gray-500 mt-0.5">
            Currently <span className="font-mono tabular-nums">{maskText(fmt(a.currentValue))}</span>
            {a.currentPercentOfEquity != null && <> · <span className="font-mono tabular-nums">{a.currentPercentOfEquity.toFixed(1)}%</span> of your {a.assetType === 'MF' ? 'MF' : 'stock'} book</>}
          </div>
        </div>
        <ConfidenceBadge confidence={a.confidence} />
      </div>
      <p className="text-xs text-gray-300 mb-1.5">{a.why}</p>
      <WhyBullets decision={a.decision} />
      {a.risk && (
        <div className="flex items-start gap-1.5 text-2xs text-gray-500 mb-2">
          <ShieldAlert size={16} className="shrink-0 mt-0.5 text-neutral" />
          <span>What could go wrong: {a.risk}</span>
        </div>
      )}
      <div className="text-2xs text-gray-600 border-t border-surface-border pt-1.5 mb-2 space-y-0.5">
        {a.suggestedAmount != null && a.suggestedAmount > 0 && (
          <p>Up to <span className="text-gray-300 font-mono tabular-nums">{maskText(fmt(a.suggestedAmount))}</span> — {a.sizingBasis}</p>
        )}
        {a.maxAddWithoutBreachingGuideline != null && (a.suggestedAmount == null || a.suggestedAmount <= 0) && (
          a.maxAddWithoutBreachingGuideline > 0
            ? <p>Room to add <span className="text-gray-300 font-mono tabular-nums">{maskText(fmt(a.maxAddWithoutBreachingGuideline))}</span> before this holding exceeds {a.guideline}. {a.sizingBasis}</p>
            : <p>Already at {a.guideline} — adding more concentrates risk in one name.</p>
        )}
        {a.decision.actionPlan?.entry && <p>How: {a.decision.actionPlan.entry}</p>}
        {a.dataAsOf && <p>Price data as of {a.dataAsOf}.</p>}
      </div>
      <div className="mb-2"><FullAnalysis decision={a.decision} name={a.name} /></div>
      <ActionTriggers resolved={resolved} onResolve={onResolve} busy={busy} />
    </QueueCard>
  );
}

function SellCard({ a, resolved, onResolve, busy }: {
  a: SellReduceAction; resolved?: ActionItem; busy: boolean;
  onResolve: (s: ActionStatus, until?: string, note?: string) => void;
}) {
  const maskText = useMaskedText();
  const actionLabel = a.action === 'FULL_EXIT' ? 'Sell' : 'Partial sell';
  return (
    <QueueCard rail="#EF4444" dimmed={!!resolved && resolved.status !== 'PENDING'}>
      <div className="flex items-start justify-between gap-2 mb-1.5">
        <div className="min-w-0">
          <div className="flex items-center gap-2 flex-wrap">
            <span className="text-ink text-sm font-semibold truncate">{a.name}</span>
            <AssetTag assetType={a.assetType} />
            <span className="pill-bear">{actionLabel}</span>
          </div>
          <div className="text-2xs text-gray-500 mt-0.5 font-mono tabular-nums">
            {maskText(fmt(a.currentValue))} · {fmtPct(a.pnlPercent)}
          </div>
        </div>
        <ConfidenceBadge confidence={a.confidence} />
      </div>
      <p className="text-xs text-gray-300 mb-1.5">{a.why}</p>
      <WhyBullets decision={a.decision} />
      {a.sizing && <p className="text-2xs text-gray-400 mb-1.5">How much: {a.sizing}</p>}
      {a.taxImpact && (
        <div className="text-2xs text-neutral bg-neutral/5 border border-neutral/20 rounded px-2 py-1 mb-2">{a.taxImpact}</div>
      )}
      <div className="mb-2"><FullAnalysis decision={a.decision} name={a.name} /></div>
      <ActionTriggers resolved={resolved} onResolve={onResolve} busy={busy} />
    </QueueCard>
  );
}

function HoldCard({ a }: { a: HoldAction }) {
  const maskText = useMaskedText();
  return (
    <div className="rounded-xl border border-surface-border bg-surface-hover/40 p-2.5 flex items-center justify-between gap-3">
      <div className="min-w-0">
        <div className="flex items-center gap-2">
          <span className="text-ink text-xs font-medium truncate">{a.name}</span>
          <AssetTag assetType={a.assetType} />
        </div>
        <p className="text-2xs text-gray-500">{a.why}</p>
        <FullAnalysis decision={a.decision} name={a.name} />
      </div>
      <div className="text-right shrink-0 text-2xs text-gray-500 font-mono tabular-nums">
        {maskText(fmt(a.currentValue))}<br />{fmtPct(a.pnlPercent)}
      </div>
    </div>
  );
}

function WatchCard({ a }: { a: WatchAction }) {
  return (
    <div className="rounded-xl border border-surface-border bg-surface-hover/40 p-2.5">
      <div className="flex items-center gap-2 mb-0.5 flex-wrap">
        <span className="text-ink text-xs font-medium truncate">{a.name}</span>
        <AssetTag assetType={a.assetType} />
        <span className="pill-info">Keep an eye on</span>
      </div>
      <p className="text-2xs text-gray-400 mb-1">{a.why}</p>
      <p className="text-2xs text-brand-light mb-1">What to look for: {a.condition}</p>
      <FullAnalysis decision={a.decision} name={a.name ?? 'Portfolio'} />
    </div>
  );
}

/* ── Main page ── */
export function Tab16TodaysActions() {
  const maskText = useMaskedText();
  // The queue is always recomputed from live data; only the user's dispositions are stored, so a
  // stale recommendation is never served from the database. Both are cached: a revisit paints the
  // last checklist at once and refreshes it behind the page.
  const actionsQ = useCachedQuery(Q.todaysActions.key, Q.todaysActions.fetch);
  const recordedQ = useCachedQuery<ActionItem[]>(Q.actionsToday.key, Q.actionsToday.fetch as () => Promise<ActionItem[]>);
  const data: TodaysActionsResponse | null = actionsQ.data;
  const recorded = recordedQ.data;
  const resolutions: ActionItem[] = useMemo(() => recorded ?? [], [recorded]);
  const loading = actionsQ.isLoading;
  const refreshing = actionsQ.isFetching || recordedQ.isFetching;
  const [busyKey, setBusyKey] = useState<string | null>(null);
  const [saveError, setSaveError] = useState('');
  const error = saveError || (actionsQ.error !== null ? 'Could not load today’s actions — the recommendation service may be unavailable.' : '');
  const reloadActions = actionsQ.reload;
  const reloadRecorded = recordedQ.reload;
  const horizon = useHorizonStore(st => st.horizon);
  const setHorizon = useHorizonStore(st => st.setHorizon);
  const shownHorizon = useRef(horizon);
  useEffect(() => {
    if (shownHorizon.current === horizon) return;
    shownHorizon.current = horizon;
    void reloadActions();
  }, [horizon, reloadActions]);
  const load = useCallback(() => { setSaveError(''); void reloadActions(); void reloadRecorded(); }, [reloadActions, reloadRecorded]);

  const resolvedFor = useMemo(() => {
    const map = new Map<string, ActionItem>();
    for (const r of resolutions) map.set(`${r.actionType}:${r.symbol}`, r);
    return map;
  }, [resolutions]);

  const resolve = useCallback(async (
    actionType: ActionType, symbol: string, name: string | undefined, assetType: string | undefined,
    amount: number | null | undefined, status: ActionStatus, snoozedUntil?: string, note?: string,
  ) => {
    const key = `${actionType}:${symbol}`;
    setBusyKey(key);
    try {
      const { data: saved } = await actionsApi.record({
        actionType, symbol, name, assetType,
        amount: amount ?? undefined, status, snoozedUntil, note,
      });
      setQueryData<ActionItem[]>(Q.actionsToday.key, prev => {
        const rest = (prev ?? []).filter(p => `${p.actionType}:${p.symbol}` !== key);
        return [...rest, saved];
      });
    } catch {
      setSaveError('Could not save that action — please try again.');
    } finally { setBusyKey(null); }
  }, []);

  const pendingCount = useMemo(() => {
    if (!data) return 0;
    const actionable = [
      ...data.buy.map(a => `BUY:${a.symbol}`),
      ...data.sellReduce.map(a => `REDUCE:${a.symbol}`),
    ];
    return actionable.filter(k => {
      const r = resolvedFor.get(k);
      return !r || r.status === 'PENDING';
    }).length;
  }, [data, resolvedFor]);

  const glanceOf = (d: TodaysActionsResponse) => [
    { label: 'to do', count: pendingCount, tone: 'text-brand-light', target: 'do-today' },
    { label: 'to watch', count: d.watch.length, tone: 'text-neutral', target: 'watch' },
    { label: 'no change', count: d.hold.length, tone: 'text-gray-300', target: 'hold' },
    { label: 'unchecked', count: d.notAnalysed.length, tone: 'text-gray-500', target: 'not-analysed' },
  ].filter(g => g.count > 0);
  const jump = (id: string) => document.getElementById(id)?.scrollIntoView({ behavior: 'smooth', block: 'start' });

  return (
    <TabWorkspace fill="xl">
      <StickyToolbar
        Icon={ListChecks}
        title="Action Checklist"
        filters={data ? (
          <div role="group" aria-label="Jump to a list" className="flex items-center gap-2">
            {glanceOf(data).map(g => (
              <button key={g.label} type="button" onClick={() => jump(g.target)}
                className="shrink-0 inline-flex items-center gap-1.5 min-h-[36px] px-3 rounded-full border border-surface-border bg-surface-card text-xs font-semibold text-gray-400 hover:text-ink hover:bg-surface-hover whitespace-nowrap">
                <span className={`font-mono ${g.tone}`}>{g.count}</span> {g.label}
              </button>
            ))}
          </div>
        ) : undefined}
        actions={
          <div className="flex items-center gap-2">
          <label className="flex items-center gap-1.5 text-xs text-gray-500">
            Horizon
            <select aria-label="Investment horizon" className="input-field py-1 text-xs w-auto"
                    value={horizon ?? ''} onChange={e => setHorizon(e.target.value as Horizon)}>
              {!horizon && <option value="">Not chosen (3–5 years assumed)</option>}
              {HORIZONS.map(h => <option key={h.value} value={h.value}>{h.label}</option>)}
            </select>
          </label>
          <button onClick={load} className="btn-secondary flex items-center gap-1.5 text-xs" disabled={loading || refreshing}>
            <RefreshCw size={16} className={loading || refreshing ? 'animate-spin' : ''} /> Refresh
          </button>
          </div>
        }
      />

      {loading && (
        <div className="grid grid-cols-1 xl:grid-cols-3 gap-4 xl:flex-1 xl:min-h-0" role="status" aria-busy="true" aria-label="Loading checklist">
          {[...Array(3)].map((_, i) => <Skeleton key={i} className="h-40 xl:h-full rounded-card" />)}
        </div>
      )}

      {!loading && error && (
        <div className="card border-bear/30 flex items-center gap-2 text-sm text-bear shrink-0">
          <AlertTriangle size={16} /> {error}
        </div>
      )}

      {!loading && data && (() => {
        const doToday = data.buy.length + data.sellReduce.length;
        return (
        <>
          <div className="card shrink-0 !py-2.5">
            <p className="text-sm text-gray-300">
              {pendingCount > 0
                ? <>You have <b className="text-ink">{pendingCount}</b> thing{pendingCount === 1 ? '' : 's'} to decide today. Each one says what to do, why, and how much — open <span className="text-brand-light">See full analysis</span> for everything behind it.</>
                : 'Nothing needs doing today. Your holdings are listed below with the reason each one needs no change.'}
            </p>
            {data.horizonAssumed && (
              <p className="text-2xs text-neutral mt-1">No horizon chosen, so every decision assumes 3–5 years. Pick yours above — a short horizon weighs price trend more, a long one weighs business quality more.</p>
            )}
          </div>

          <div className="grid grid-cols-1 md:grid-cols-2 xl:grid-cols-3 gap-4 xl:flex-1 xl:min-h-0 xl:grid-rows-[minmax(0,1fr)]">
            <ScrollRegion label="Do today" from="xl" className="space-y-4">
              <div id="do-today" className="card scroll-mt-2">
                <h3 className="section-title mb-0 flex items-center gap-2"><ListTodo size={16} className="text-brand-light" /> Do today</h3>
                <p className="text-xs text-gray-500 mt-1">Mark each one when you have done it with your broker — nothing here changes your holdings by itself.</p>
                {doToday === 0
                  ? <p className="text-xs text-gray-500 mt-3">Nothing to buy or sell today.</p>
                  : (
                    <div className="mt-4 space-y-4">
                      {data.sellReduce.length > 0 && (
                        <div className="space-y-2.5">
                          <div className="text-2xs uppercase tracking-wide text-bear flex items-center gap-1.5"><TrendingDown size={16} /> Sell or trim</div>
                          {data.sellReduce.map(a => (
                            <SellCard key={a.symbol} a={a}
                                      resolved={resolvedFor.get(`REDUCE:${a.symbol}`)}
                                      busy={busyKey === `REDUCE:${a.symbol}`}
                                      onResolve={(s, until, note) => resolve('REDUCE', a.symbol, a.name, a.assetType, a.currentValue, s, until, note)} />
                          ))}
                        </div>
                      )}
                      {data.buy.length > 0 && (
                        <div className="space-y-2.5">
                          <div className="text-2xs uppercase tracking-wide text-bull flex items-center gap-1.5"><TrendingUp size={16} /> Add to what you hold</div>
                          {data.buy.map(a => (
                            <BuyCard key={a.symbol} a={a}
                                     resolved={resolvedFor.get(`BUY:${a.symbol}`)}
                                     busy={busyKey === `BUY:${a.symbol}`}
                                     onResolve={(s, until, note) => resolve('BUY', a.symbol, a.name, a.assetType, a.maxAddWithoutBreachingGuideline, s, until, note)} />
                          ))}
                        </div>
                      )}
                    </div>
                  )}
              </div>
            </ScrollRegion>

            <ScrollRegion label="New money and holdings" from="xl" className="space-y-4">
              <div id="new-money">
                <div className="flex items-center gap-2 px-1 mb-2 text-xs text-gray-500"><PiggyBank size={16} className="text-brand-light" /> Want to invest new money today? Enter the amount — the split also suggests new funds you don't hold yet.</div>
                <InvestSavingsCard />
              </div>

              <div id="watch">
                <Section title="Keep an eye on" subtitle="Nothing to do yet — each says what would change that."
                         icon={<Eye size={16} className="text-brand-light" />}
                         count={data.watch.length} tone="bg-brand/15 text-brand-light" defaultOpen={false}>
                  {data.watch.map((a, i) => <WatchCard key={a.symbol ?? `pf-${i}`} a={a} />)}
                </Section>
              </div>

              <div id="hold">
                <Section title="Hold" subtitle="Each one says why holding is the right call — HOLD is never a default."
                         icon={<PauseCircle size={16} className="text-gray-400" />}
                         count={data.hold.length} tone="bg-surface-hover text-gray-400" defaultOpen={false}>
                  {data.hold.map(a => <HoldCard key={a.symbol} a={a} />)}
                </Section>
              </div>
            </ScrollRegion>

            <ScrollRegion label="Portfolio snapshot" from="xl" className="space-y-4 md:col-span-2 xl:col-span-1">
              <div className="card">
                <h3 className="section-title"><Wallet size={16} className="text-brand-light" /> Net Worth</h3>
                <div className="stat-value-hero mb-1">{maskText(fmt(data.portfolioContext.netWorth))}</div>
                <div className="text-2xs text-gray-500 mb-4">
                  Assets <span className="font-mono tabular-nums text-gray-300">{maskText(fmt(data.portfolioContext.totalAssets))}</span>
                  {data.portfolioContext.loansOutstanding > 0 && <> · loans <span className="font-mono tabular-nums text-bear">{maskText(fmt(data.portfolioContext.loansOutstanding))}</span></>}
                </div>
                <div className="grid grid-cols-2 gap-2">
                  <div className="card-flat">
                    <div className="stat-label mb-0.5">Return on investments</div>
                    <div className={`text-sm font-mono tabular-nums font-semibold ${data.portfolioContext.equityPnl >= 0 ? 'text-bull' : 'text-bear'}`}>
                      {fmtPct(data.portfolioContext.equityPnlPercent)}
                    </div>
                  </div>
                  <div className="card-flat">
                    <div className="stat-label mb-0.5">Holdings checked</div>
                    <div className="text-sm font-mono tabular-nums font-semibold text-gray-200">
                      {data.buy.length + data.sellReduce.length + data.hold.length + data.watch.length}
                    </div>
                  </div>
                </div>
              </div>

              <div className="card">
                <h3 className="section-title"><Coins size={16} className="text-brand-light" /> Where your money is</h3>
                <AssetAllocationRing wealth={data.portfolioContext} />
              </div>

              {data.notAnalysed.length > 0 && (
                <div id="not-analysed" className="card">
                  <h3 className="section-title">
                    <HelpCircle size={16} className="text-neutral" /> Could not be checked
                    <span className="pill-neutral">{data.notAnalysed.length}</span>
                  </h3>
                  <div className="space-y-1.5">
                    {data.notAnalysed.map((a: NotAnalysed) => (
                      <div key={a.symbol} className="text-2xs">
                        <span className="text-gray-300">{a.name}</span>
                        <p className="text-gray-600">{a.reason}</p>
                        <FullAnalysis decision={a.decision} name={a.name} />
                      </div>
                    ))}
                  </div>
                </div>
              )}

              <p className="text-2xs text-gray-600 px-1">{data.scopeNote}</p>
              {data.portfolioContext.dataGaps.length > 0 && (
                <div className="text-2xs text-gray-500 px-1 space-y-0.5">
                  {data.portfolioContext.dataGaps.map((g, i) => <p key={i}>• {g}</p>)}
                </div>
              )}
            </ScrollRegion>
          </div>

          {data.buy.length + data.sellReduce.length + data.hold.length + data.watch.length + data.notAnalysed.length === 0 && (
            <div className="card text-center py-12 text-gray-600">
              <p className="text-sm">No holdings to look at yet.</p>
              <p className="text-xs mt-2">Add stocks or mutual funds under Stocks / Mutual Funds to see today's checklist.</p>
            </div>
          )}
        </>
        );
      })()}
    </TabWorkspace>
  );
}
