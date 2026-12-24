import { memo } from 'react';
import type { ReactNode } from 'react';
import {
  Area, AreaChart, CartesianGrid, Tooltip as ChartTooltip, XAxis, YAxis,
} from 'recharts';
import {
  ArrowRight, Banknote, Gift, Landmark, LineChart, PieChart, Receipt, Repeat, ShieldAlert,
  ListChecks, TrendingUp,
} from 'lucide-react';
import type { PortfolioContext } from '../../api/wealth';
import type { NetWorthSnapshot } from '../../api/planning';
import type { ScheduledInvestmentSummary } from '../../api/scheduledInvestments';
import type { CardResponse } from '../../api/card';
import type { ExpenseResponse, ExpenseSummary } from '../../api/expense';
import type { IncomeResponse, IncomeSummary } from '../../api/income';
import type { PortfolioSummary } from '../../types';
import type { TodaysActionsResponse } from '../../api/todaysActions';
import { Amount } from '../../components/shared/Amount';
import {
  Alert, Badge, Card, ChartFrame, ChartGradients, EmptyState, LoadFailure, MetricCard, ProgressBar, SkeletonText,
} from '../../components/shared';
import type { Tone } from '../../components/shared';
import { usePrivacyStore } from '../../store/privacyStore';
import { formatINR, formatINRCompact, formatPct } from '../../utils/currency';
import { CardThumb } from '../../components/wealth/CardFace';
import { CategoryGlyph } from '../../components/shared/CategoryGlyph';
import { axisProps, CHART, categoryColor, gridProps, tooltipItemStyle, tooltipLabelStyle, tooltipStyle } from '../../theme/chartTheme';
import { TYPE_LABEL, toRows } from '../transactions/ledgerRows';
import type { TxType } from '../transactions/ledgerRows';
import { buildAlerts, daysUntil, pickUpcomingSips, readChargesSummary, relativeDay, savingsRate } from './dashboardData';
import type { CardDue, DashboardAlert } from './dashboardData';
import type { LoadState } from './useLoad';

const MASK = '••••••';

const Money = ({ n }: { n: number }) => <Amount value={formatINR(n)} />;

const signed = (n: number) => `${n >= 0 ? '+' : '−'}${formatINR(Math.abs(n))}`;

/** A small tear-off calendar leaf for an ISO date. */
function DateTile({ iso }: { iso: string }) {
  const d = new Date(`${iso}T00:00:00`);
  if (Number.isNaN(d.getTime())) return <span className="icon-badge-violet icon-badge-sm"><Repeat size={16} aria-hidden /></span>;
  return (
    <span className="w-10 shrink-0 rounded-lg overflow-hidden border border-surface-border text-center bg-surface-card shadow-sm" aria-hidden>
      <span className="block text-[9px] font-bold uppercase tracking-wider text-white bg-gradient-to-r from-violet-500 to-fuchsia-500 py-px">
        {d.toLocaleDateString('en-IN', { month: 'short' })}
      </span>
      <span className="block text-sm font-bold text-ink leading-6">{d.getDate()}</span>
    </span>
  );
}

function ViewAll({ tab, label, onNavigate }: { tab: number; label: string; onNavigate: (tab: number) => void }) {
  return (
    <button type="button" onClick={() => onNavigate(tab)} className="btn-ghost btn-sm text-brand-light">
      {label} <ArrowRight size={16} aria-hidden />
    </button>
  );
}

/** Loading skeleton / failure / empty / content for one widget body. */
function Body<T>({ state, what, lines = 4, children }: {
  state: LoadState<T>; what: string; lines?: number; children: (data: T) => ReactNode;
}) {
  if (state.loading) return <SkeletonText lines={lines} />;
  if (state.error !== null || state.data === null) return <LoadFailure what={what} onRetry={state.reload} />;
  return <>{children(state.data)}</>;
}

/* ───────────────────────── Headline metrics ───────────────────────── */

function KpiRowImpl({ wealth, summaries, onNavigate }: {
  wealth: PortfolioContext;
  summaries: readonly PortfolioSummary[];
  onNavigate: (tab: number) => void;
}) {
  const investments = wealth.stocksValue + wealth.mfValue;
  const invested = wealth.equityInvested;
  const pnl = wealth.equityPnl;
  const pnlPct = wealth.equityPnlPercent;
  const dayChange = summaries.reduce((s, p) => s + (p.dayChange ?? 0), 0);
  const hasDay = summaries.some(p => p.dayChange != null);
  const withXirr = summaries.filter(p => p.xirr != null && p.currentValue > 0);
  const xirr = withXirr.length === 1 ? withXirr[0].xirr ?? null : null;

  return (
    <section aria-label="Key figures" className="grid grid-cols-[repeat(auto-fit,minmax(min(100%,10rem),1fr))] gap-2 sm:gap-3">
      <MetricCard
        label="Investments" Icon={TrendingUp} tone="brand" value={formatINR(investments)}
        sub={invested > 0 ? `Invested ${formatINR(invested)}` : 'Stocks + mutual funds'}
        onClick={() => onNavigate(13)}
      />
      <MetricCard
        label="Mutual funds" Icon={PieChart} tone="violet" value={formatINR(wealth.mfValue)}
        sub={(wealth.redemptionProceedsPending ?? 0) > 0
          ? `${wealth.mfCount} fund${wealth.mfCount === 1 ? '' : 's'} · ${formatINR(wealth.redemptionProceedsPending!)} proceeds pending`
          : `${wealth.mfCount} fund${wealth.mfCount === 1 ? '' : 's'}`}
        onClick={() => onNavigate(6)}
      />
      <MetricCard
        label="Stocks" Icon={LineChart} tone="blue" value={formatINR(wealth.stocksValue)}
        sub={`${wealth.stockCount} holding${wealth.stockCount === 1 ? '' : 's'}`}
        delta={hasDay ? { text: `${signed(dayChange)} today`, positive: dayChange === 0 ? null : dayChange > 0 } : undefined}
        onClick={() => onNavigate(13)}
      />
      <MetricCard
        label="Bank balances" Icon={Landmark} tone="teal" value={formatINR(wealth.cashValue ?? 0)}
        sub={(wealth.cashValue ?? 0) > 0 ? 'Savings & cash accounts' : 'No balances recorded'}
        onClick={() => onNavigate(8)}
      />
      <MetricCard
        label="Portfolio returns" Icon={TrendingUp} tone={pnl >= 0 ? 'bull' : 'bear'}
        value={invested > 0 ? signed(pnl) : '—'}
        delta={invested > 0 && pnlPct != null ? { text: formatPct(pnlPct), positive: pnl === 0 ? null : pnl >= 0 } : undefined}
        sub={xirr != null ? `XIRR ${formatPct(xirr)}` : invested > 0 ? 'Unrealised, equity' : 'Nothing invested yet'}
        onClick={() => onNavigate(13)}
      />
    </section>
  );
}
export const KpiRow = memo(KpiRowImpl);

/* ───────────────────────── Cash flow this month ───────────────────────── */

export interface CashFlowData { income: IncomeSummary; expenses: ExpenseSummary }

function CashFlowCardImpl({ state, monthLabel, onNavigate }: { state: LoadState<CashFlowData>; monthLabel: string; onNavigate: (tab: number) => void }) {
  return (
    <Card title="Income & expenses" description={monthLabel} Icon={Banknote} iconTone="bull" actions={<ViewAll tab={10} label="Details" onNavigate={onNavigate} />}>
      <Body state={state} what="this month's income and expenses" lines={5}>
        {({ income, expenses }) => {
          const rate = savingsRate(income.total, expenses.total);
          const max = Math.max(income.total, expenses.total, 1);
          const top = Object.entries(expenses.byCategory ?? {}).filter(([, v]) => v > 0).sort((a, b) => b[1] - a[1]).slice(0, 4);
          if (income.total === 0 && expenses.total === 0) {
            return <EmptyState illustration="ledger" illustrationSize="sm" title="Nothing recorded this month" description="Income and spending appear here once statements or emails are imported, or you add them by hand." />;
          }
          return (
            <div className="space-y-4">
              <div className="space-y-3">
                <div>
                  <div className="flex items-baseline justify-between text-xs mb-1"><span className="text-gray-400">Income</span><span className="font-mono font-semibold text-bull"><Money n={income.total} /></span></div>
                  <ProgressBar value={income.total} max={max} tone="bull" label="Income this month" />
                </div>
                <div>
                  <div className="flex items-baseline justify-between text-xs mb-1"><span className="text-gray-400">Expenses</span><span className="font-mono font-semibold text-bear"><Money n={expenses.total} /></span></div>
                  <ProgressBar value={expenses.total} max={max} tone="bear" label="Expenses this month" />
                </div>
              </div>
              <div className="flex items-center justify-between tint-surface tone-green px-3 py-2 text-xs">
                <span className="text-gray-400">Saved this month</span>
                <span className="font-mono font-semibold text-ink"><Amount value={signed(income.total - expenses.total)} />{rate !== null && <span className="text-gray-500 font-normal"> · <Amount value={`${rate}%`} /></span>}</span>
              </div>
              {top.length > 0 && (
                <ul className="space-y-2.5" aria-label="Top spending categories">
                  {top.map(([cat, v]) => (
                    <li key={cat} className="flex items-center gap-3 text-xs min-w-0">
                      <CategoryGlyph category={cat} />
                      <div className="flex-1 min-w-0">
                        <div className="flex items-baseline justify-between gap-2">
                          <span className="text-ink font-medium truncate">{cat}</span>
                          <span className="font-mono text-ink shrink-0"><Money n={v} /></span>
                        </div>
                        <div className="h-1.5 mt-1 rounded-full bg-surface-muted overflow-hidden">
                          <div className="h-full rounded-full" style={{ width: `${Math.max(4, (v / Math.max(expenses.total, 1)) * 100)}%`, background: categoryColor(cat) }} />
                        </div>
                      </div>
                    </li>
                  ))}
                </ul>
              )}
            </div>
          );
        }}
      </Body>
    </Card>
  );
}
export const CashFlowCard = memo(CashFlowCardImpl);

/* ───────────────────────── Net worth trend ───────────────────────── */

function PerformanceCardImpl({ state, onNavigate }: { state: LoadState<NetWorthSnapshot[]>; onNavigate: (tab: number) => void }) {
  const masked = usePrivacyStore(s => s.masked);
  return (
    <Card title="Net worth over time" description="Daily snapshots of assets and net worth" Icon={LineChart} iconTone="brand" actions={<ViewAll tab={7} label="Net worth" onNavigate={onNavigate} />}>
      <Body state={state} what="the net worth history" lines={6}>
        {series => {
          const pts = [...series].sort((a, b) => a.snapshotDate.localeCompare(b.snapshotDate)).slice(-90);
          if (pts.length < 2) {
            return <ChartFrame empty height={220} ariaLabel="Net worth history" emptyTitle="History builds up over time" emptyDescription="A point is saved each day you open the app. Come back tomorrow for the first trend line."><AreaChart data={[]} /></ChartFrame>;
          }
          const first = pts[0].netWorth;
          const last = pts[pts.length - 1].netWorth;
          const change = last - first;
          return (
            <div>
              <div className="flex flex-wrap items-baseline gap-x-3 gap-y-0.5 mb-2">
                <span className="text-money-lg font-bold num text-ink"><Money n={last} /></span>
                <span className={`text-xs font-semibold font-mono ${change >= 0 ? 'text-bull' : 'text-bear'}`}><Amount value={`${signed(change)} since ${pts[0].snapshotDate}`} /></span>
              </div>
              <ChartFrame height={200} ariaLabel={`Net worth from ${pts[0].snapshotDate} to ${pts[pts.length - 1].snapshotDate}`}>
                <AreaChart data={pts} margin={{ top: 6, right: 8, left: 0, bottom: 0 }}>
                  <ChartGradients id="dash-nw" color={CHART.sec} to={CHART.secTo} opacity={0.4} />
                  <CartesianGrid {...gridProps} />
                  <XAxis dataKey="snapshotDate" {...axisProps} tickFormatter={(d: string) => d.slice(5)} minTickGap={32} />
                  <YAxis {...axisProps} width={52} domain={['auto', 'auto']} tickFormatter={(v: number) => (masked ? '' : formatINRCompact(v))} />
                  <ChartTooltip
                    contentStyle={tooltipStyle} itemStyle={tooltipItemStyle} labelStyle={tooltipLabelStyle}
                    formatter={(v) => (masked ? MASK : formatINR(Number(v ?? 0)))}
                  />
                  <Area type="monotone" dataKey="netWorth" name="Net worth" stroke={CHART.sec} strokeWidth={2.5} fill="url(#dash-nw-area)" activeDot={{ r: 5, strokeWidth: 2, stroke: CHART.card }} />
                </AreaChart>
              </ChartFrame>
            </div>
          );
        }}
      </Body>
    </Card>
  );
}
export const PerformanceCard = memo(PerformanceCardImpl);

/* ───────────────────────── Upcoming SIPs ───────────────────────── */

function UpcomingSipsCardImpl({ state, onNavigate }: { state: LoadState<ScheduledInvestmentSummary[]>; onNavigate: (tab: number) => void }) {
  return (
    <Card title="Upcoming SIPs" description="Next scheduled investments" Icon={Repeat} iconTone="violet" actions={<ViewAll tab={12} label="Schedules" onNavigate={onNavigate} />}>
      <Body state={state} what="your SIP schedules" lines={4}>
        {items => {
          const upcoming = pickUpcomingSips(items);
          if (upcoming.length === 0) {
            return <EmptyState illustration="growth" illustrationSize="sm" title="No upcoming SIPs" description="Active SIPs and recurring deposits with a next debit date will be listed here." />;
          }
          const total = upcoming.reduce((s, u) => s + u.amount, 0);
          return (
            <div>
              <ul className="divide-y divide-surface-border">
                {upcoming.map(u => (
                  <li key={u.key} className="flex items-center gap-3 py-2.5 min-w-0">
                    <DateTile iso={u.date} />
                    <div className="min-w-0 flex-1">
                      <p className="text-sm font-medium text-ink truncate">{u.label}</p>
                      <p className="text-xs text-gray-500 truncate">{u.date} · {relativeDay(u.days)}</p>
                    </div>
                    <span className="font-mono text-sm font-semibold text-ink shrink-0"><Money n={u.amount} /></span>
                  </li>
                ))}
              </ul>
              <p className="mt-2 text-xs text-gray-500">Next {upcoming.length}: <span className="font-mono text-ink"><Money n={total} /></span></p>
            </div>
          );
        }}
      </Body>
    </Card>
  );
}
export const UpcomingSipsCard = memo(UpcomingSipsCardImpl);

/* ───────────────────────── Recent transactions ───────────────────────── */

export interface RecentData { expenses: ExpenseResponse[]; incomes: IncomeResponse[] }

const TYPE_TONE: Record<TxType, Tone> = { INCOME: 'bull', EXPENSE: 'bear', INVESTMENT: 'brand', TRANSFER: 'muted', CHARGE: 'neutral' };

function RecentTransactionsCardImpl({ state, onNavigate }: { state: LoadState<RecentData>; onNavigate: (tab: number) => void }) {
  return (
    <Card title="Recent transactions" description="Latest income and spending" Icon={Receipt} iconTone="sky" actions={<ViewAll tab={30} label="All transactions" onNavigate={onNavigate} />}>
      <Body state={state} what="recent transactions" lines={5}>
        {({ expenses, incomes }) => {
          const seen = new Set<string>();
          const rows = toRows(expenses, incomes, () => null)
            .filter(r => !seen.has(r.key) && !!seen.add(r.key))
            .sort((a, b) => b.date.localeCompare(a.date) || b.id - a.id)
            .slice(0, 6);
          if (rows.length === 0) {
            return <EmptyState illustration="ledger" illustrationSize="sm" title="No transactions yet" description="Import a statement or sync your email to see activity here." />;
          }
          return (
            <ul className="divide-y divide-surface-border">
              {rows.map(r => (
                <li key={r.key} className="flex items-center gap-3 py-2.5 min-w-0">
                  <CategoryGlyph category={r.category} color={r.signedAmount >= 0 ? CHART.bull : undefined} />
                  <div className="min-w-0 flex-1">
                    <p className="text-sm font-medium text-ink truncate">{r.merchant || r.description}</p>
                    <p className="text-xs text-gray-500 truncate">{r.date} · {r.category}</p>
                  </div>
                  <Badge tone={r.isRefund ? 'bull' : TYPE_TONE[r.type]} className="hidden min-[420px]:inline-flex">{r.isRefund ? 'Refund' : TYPE_LABEL[r.type]}</Badge>
                  <span className={`font-mono text-sm font-semibold shrink-0 ${r.signedAmount >= 0 ? 'text-bull' : 'text-ink'}`}><Amount value={signed(r.signedAmount)} /></span>
                </li>
              ))}
            </ul>
          );
        }}
      </Body>
    </Card>
  );
}
export const RecentTransactionsCard = memo(RecentTransactionsCardImpl);

/* ───────────────────────── Banking charges ───────────────────────── */

function BankingChargesCardImpl({ state, onNavigate }: { state: LoadState<unknown>; onNavigate: (tab: number) => void }) {
  const actions = <ViewAll tab={26} label="Details" onNavigate={onNavigate} />;
  if (state.loading) return <Card title="Banking charges" Icon={ShieldAlert} iconTone="neutral"><SkeletonText lines={4} /></Card>;
  if (state.error === 404 || (state.error === null && !readChargesSummary(state.data))) {
    return (
      <Card title="Banking charges" Icon={ShieldAlert} iconTone="neutral">
        <EmptyState illustration="offline" illustrationSize="sm" title="Banking charges are not available yet" description="Fees and GST found on your statements will be summarised here once the charges service is running." />
      </Card>
    );
  }
  if (state.error !== null) {
    return <Card title="Banking charges" Icon={ShieldAlert} iconTone="neutral"><LoadFailure what="banking charges" onRetry={state.reload} /></Card>;
  }
  const v = readChargesSummary(state.data)!;
  const top = v.categories.slice(0, 4);
  const max = top[0]?.amount ?? 1;
  return (
    <Card title="Banking charges" description="Fees, penalties and GST" Icon={ShieldAlert} iconTone="neutral" actions={actions}>
      <div className="grid grid-cols-2 gap-3 mb-4">
        <div className="tint-surface px-3 py-2"><p className="stat-label">This month</p><p className="text-money-md num text-ink"><Money n={v.month} /></p></div>
        <div className="tint-surface px-3 py-2"><p className="stat-label">This year</p><p className="text-money-md num text-ink"><Money n={v.year} /></p></div>
      </div>
      {top.length > 0 ? (
        <ul className="space-y-2" aria-label="Charges by category">
          {top.map(c => (
            <li key={c.label}>
              <div className="flex items-center justify-between text-xs mb-1 min-w-0"><span className="text-gray-400 truncate">{c.label}</span><span className="font-mono text-ink shrink-0"><Money n={c.amount} /></span></div>
              <ProgressBar value={c.amount} max={max} tone="neutral" label={c.label} height="sm" />
            </li>
          ))}
        </ul>
      ) : <p className="text-xs text-gray-500">No charges recorded for this period.</p>}
      {v.flagged > 0 && (
        <Alert tone="warning" className="mt-4" action={<button type="button" className="btn-secondary btn-sm" onClick={() => onNavigate(26)}>Review</button>}>
          {v.flagged} charge{v.flagged === 1 ? '' : 's'} flagged as unusual or avoidable.
        </Alert>
      )}
    </Card>
  );
}
export const BankingChargesCard = memo(BankingChargesCardImpl);

/* ───────────────────────── Card benefits ───────────────────────── */

function CardBenefitsCardImpl({ state, onNavigate }: { state: LoadState<CardResponse[]>; onNavigate: (tab: number) => void }) {
  return (
    <Card title="Card benefits" description="Rewards, dues and fees" Icon={Gift} iconTone="amber" actions={<ViewAll tab={11} label="Cards" onNavigate={onNavigate} />}>
      <Body state={state} what="your credit cards" lines={4}>
        {cards => {
          if (cards.length === 0) {
            return <EmptyState illustration="cards" illustrationSize="sm" title="No cards added" description="Add a credit card to track reward points, dues and the best card for each purchase." />;
          }
          const points = cards.reduce((s, c) => s + (c.pointsCashValue || 0), 0);
          return (
            <div className="space-y-3">
              <div className="tint-surface px-3 py-2 flex items-center justify-between text-xs">
                <span className="text-gray-400">Reward points worth</span>
                <span className="font-mono font-bold text-ink"><Money n={points} /></span>
              </div>
              <ul className="space-y-3">
                {cards.slice(0, 4).map(c => {
                  const util = c.creditLimit && c.currentDue ? Math.min(100, Math.round((c.currentDue / c.creditLimit) * 100)) : null;
                  const days = daysUntil(c.currentDueDate);
                  return (
                    <li key={c.id} className="min-w-0">
                      <div className="flex items-center gap-2 min-w-0">
                        <CardThumb name={c.name} issuer={c.issuer} network={c.network} />
                        <p className="text-sm font-medium text-ink truncate flex-1">{c.name}{c.lastFour && <span className="text-gray-500 font-normal"> ·· {c.lastFour}</span>}</p>
                        {c.annualFee > 0 && <Badge tone="muted" mono>Fee <Amount value={formatINR(c.annualFee)} /></Badge>}
                      </div>
                      <p className="text-xs text-gray-500 mt-1 truncate">
                        <Amount value={`${c.pointsBalance.toLocaleString('en-IN')} pts`} /> · {c.pointsCashValue != null ? <>worth <Money n={c.pointsCashValue} /></> : 'point value not set'}
                        {c.bestFor && <> · best for {c.bestFor}</>}
                      </p>
                      {util !== null && (
                        <div className="mt-1.5">
                          <ProgressBar value={util} tone={util > 60 ? 'bear' : util > 30 ? 'neutral' : 'bull'} label={`${c.name} utilisation`} height="sm" />
                          <p className="text-2xs text-gray-500 mt-0.5">Due <Money n={c.currentDue ?? 0} /> · {util}% of limit{days !== null && ` · ${relativeDay(days).toLowerCase()}`}</p>
                        </div>
                      )}
                    </li>
                  );
                })}
              </ul>
              {cards.length > 4 && <p className="text-xs text-gray-500">+ {cards.length - 4} more on the Cards page</p>}
            </div>
          );
        }}
      </Body>
    </Card>
  );
}
export const CardBenefitsCard = memo(CardBenefitsCardImpl);

/* ───────────────────────── Alerts ───────────────────────── */

function AlertsCardImpl({ dues, flaggedCharges, reconciliationIssues, integrityIssues, stalePrices, loading, unchecked = [], onNavigate }: {
  dues: readonly CardDue[]; flaggedCharges: number; reconciliationIssues: number; integrityIssues: number; stalePrices: number;
  loading: boolean;
  /** Checks that could not run (e.g. card dues). "All clear" is never claimed while any is listed. */
  unchecked?: readonly { label: string; retry: () => void }[];
  onNavigate: (tab: number) => void;
}) {
  const alerts: DashboardAlert[] = buildAlerts({ dues, flaggedCharges, reconciliationIssues, integrityIssues, stalePrices });
  const TONE = { danger: 'bear', warning: 'neutral', info: 'accent' } as const;
  return (
    <Card title="Financial alerts" description="What needs your attention" Icon={ShieldAlert} iconTone="bear">
      {loading ? <SkeletonText lines={3} /> : alerts.length === 0 && unchecked.length === 0 ? (
        <EmptyState illustration="inbox" illustrationSize="sm" title="All clear" description="No overdue payments, flagged charges or data issues right now." />
      ) : (
        <ul className="space-y-2">
          {unchecked.map(u => (
            <li key={u.label}>
              <LoadFailure what={u.label} onRetry={u.retry} />
            </li>
          ))}
          {alerts.map(a => (
            <li key={a.key}>
              <button
                type="button" disabled={a.tab === undefined} onClick={() => a.tab !== undefined && onNavigate(a.tab)}
                className="w-full flex items-center gap-3 rounded-lg border border-surface-border bg-surface-muted/60 px-3 py-2 text-left hover:border-sec/40 hover:bg-sec/5 hover:translate-x-0.5 transition-all"
              >
                <Badge tone={TONE[a.tone]} dot>{a.tone === 'danger' ? 'Urgent' : a.tone === 'warning' ? 'Review' : 'Note'}</Badge>
                <span className="text-sm text-ink min-w-0 flex-1 truncate">{a.title}</span>
                <ArrowRight size={16} className="text-gray-500 shrink-0" aria-hidden />
              </button>
            </li>
          ))}
        </ul>
      )}
    </Card>
  );
}
export const AlertsCard = memo(AlertsCardImpl);

/* ───────────────────────── Portfolio actions ───────────────────────── */

interface Insight { key: string; label: string; text: string; tag: string }

function insightsFrom(r: TodaysActionsResponse): Insight[] {
  const out: Insight[] = [];
  for (const s of r.sellReduce ?? []) out.push({ key: `s-${s.symbol}`, label: s.name, tag: s.action === 'FULL_EXIT' ? 'Sell' : 'Partial sell', text: s.why });
  for (const b of r.buy ?? []) out.push({ key: `b-${b.symbol}`, label: b.name, tag: 'Buy', text: b.why });
  for (const w of r.watch ?? []) out.push({ key: `w-${w.symbol ?? w.name}`, label: w.name, tag: 'Watch', text: w.why });
  return out.filter(i => i.text).slice(0, 3);
}

function InsightsCardImpl({ state, onNavigate }: { state: LoadState<TodaysActionsResponse>; onNavigate: (tab: number) => void }) {
  return (
    <Card
      title="Portfolio actions" description="Rule-based decisions on your holdings — not AI opinion" Icon={ListChecks} iconTone="violet"
      actions={<ViewAll tab={16} label="All actions" onNavigate={onNavigate} />}
      className="border-ai/25"
    >
      <Body state={state} what="portfolio actions" lines={4}>
        {r => {
          const items = insightsFrom(r);
          if (items.length === 0) {
            return <EmptyState illustration="inbox" illustrationSize="sm" title="Nothing to act on today" description={r.scopeNote || 'Nothing in your portfolio currently calls for action.'} />;
          }
          return (
            <ul className="space-y-3">
              {items.map(i => (
                <li key={i.key} className="tint-surface tone-fuchsia px-3 py-2.5 min-w-0">
                  <div className="flex items-center gap-2 mb-1 min-w-0">
                    <Badge tone="violet">{i.tag}</Badge>
                    <span className="text-sm font-semibold text-ink truncate">{i.label}</span>
                  </div>
                  <p className="text-xs text-gray-400 leading-relaxed line-clamp-3">{i.text}</p>
                </li>
              ))}
            </ul>
          );
        }}
      </Body>
    </Card>
  );
}
export const InsightsCard = memo(InsightsCardImpl);
