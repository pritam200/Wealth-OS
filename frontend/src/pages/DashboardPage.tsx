import { useState, useCallback } from 'react';
import { Amount, MaskedSentence } from '../components/shared/Amount';
import { TrendingUp, PieChart, ArrowRight, Wallet, Landmark, ShieldCheck, Target, Receipt, CreditCard, Eye, EyeOff, AlertTriangle, RefreshCw, FileUp, Mail, Sparkles, Compass, Rocket } from 'lucide-react';
import { useCountUp } from '../hooks/useCountUp';
import { onboardingApi } from '../api/onboarding';
import { ProgressBar } from '../components/shared/Progress';
import { portfolioApi } from '../api/portfolio';
import type { IntegrityReport } from '../api/portfolio';
import { trackingApi } from '../api/tracking';
import type { TrackingSummary } from '../api/tracking';
import { wealthApi } from '../api/wealth';
import type { PortfolioContext } from '../api/wealth';
import type { ReconciliationIssue } from '../api/reconciliation';
import type { PortfolioSummary } from '../types';
import { NetWorthBar } from './tabs/Tab7RiskMatrix';
import { usePrivacyStore } from '../store/privacyStore';
import { useAuthStore } from '../store/authStore';
import { LoadFailure } from '../components/shared/LoadFailure';
import { SectionHeader } from '../components/shared/SectionHeader';
import { Skeleton } from '../components/shared/Skeleton';
import { SectionNav } from '../components/shared/SectionNav';
import { PAGE_ANCHORS } from '../navigation/anchors';
import { StatGrid, StatTile } from '../components/shared/StatTile';
import { cx } from '../components/shared/cx';
import type { Tone } from '../components/shared/cx';
import { formatINR } from '../utils/currency';
import { cardApi } from '../api/card';
import { DetectedCardsPrompt } from '../components/wealth/DetectedCardsPrompt';
import { expenseApi } from '../api/expense';
import { incomeApi } from '../api/income';
import { netWorthApi } from '../api/planning';
import { scheduledInvestmentsApi } from '../api/scheduledInvestments';
import { chargesApi } from '../api/charges';
import { useLoad } from './dashboard/useLoad';
import { useCachedQuery } from '../data/useCachedQuery';
import { Q } from '../data/queries';
import { cardDues, readChargesSummary } from './dashboard/dashboardData';
import { WelcomeSteps } from './dashboard/WelcomeSteps';
import {
  AlertsCard, BankingChargesCard, CardBenefitsCard, CashFlowCard, InsightsCard, KpiRow, PerformanceCard,
  RecentTransactionsCard, UpcomingSipsCard,
} from './dashboard/widgets';
import type { CashFlowData, RecentData } from './dashboard/widgets';

const ISSUE_LABELS: Record<string, string> = {
  UNVERIFIABLE_NAME: 'Unverified name',
  DUPLICATE_FOLIO: 'Duplicate folio',
  DUPLICATE_DISPLAY_NAME: 'Duplicate fund',
  DUPLICATE_SYMBOL: 'Duplicate position',
  DUPLICATE_ISIN: 'Same ISIN, two names',
};

/* Surfaces holdings that fail the automated data-integrity checks (mis-parsed statement
   text mistaken for a fund name, the same fund fragmented across symbols, the same stock
   counted twice across portfolios, etc.). DUPLICATE_SYMBOL is a literal, exact-match
   duplicate — safe to auto-merge with one click. Every other issue type still needs a
   human's own judgment (is this really a duplicate, or just a similarly-named fund?), so
   those stay manual via the holdings table's ✕ button. */
function IntegrityBanner({ report, onMerged }: { report: IntegrityReport; onMerged: () => void }) {
  const [merging, setMerging] = useState(false);
  const [mergeResult, setMergeResult] = useState<string | null>(null);
  const fmt = (n: number) =>
    new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR', maximumFractionDigits: 0 }).format(n || 0);
  if (!report.issueCount) return null;

  const duplicateSymbolCount = report.issues.filter(i => i.type === 'DUPLICATE_SYMBOL' || i.type === 'DUPLICATE_ISIN').length;

  const mergeDuplicates = async () => {
    setMerging(true); setMergeResult(null);
    try {
      const { data } = await portfolioApi.mergeDuplicateSymbols();
      const skipped = data.skipped?.length ? ` Not merged: ${data.skipped.join('; ')}.` : '';
      setMergeResult(`Merged ${data.holdingsMerged} duplicate holding${data.holdingsMerged !== 1 ? 's' : ''} across ${data.groupsMerged} position${data.groupsMerged !== 1 ? 's' : ''}.${skipped}`);
      onMerged();
    } catch {
      setMergeResult('Merge failed — please try again.');
    } finally { setMerging(false); }
  };

  return (
    <div className="card border border-bear/30 bg-bear/5">
      <div className="flex items-start gap-3">
        <AlertTriangle size={20} className="text-bear shrink-0 mt-0.5" />
        <div className="flex-1 min-w-0">
          <div className="flex items-center justify-between gap-3 flex-wrap mb-1">
            <p className="text-sm font-semibold text-bear">
              {report.issueCount} data integrity issue{report.issueCount !== 1 ? 's' : ''} found in your holdings
            </p>
            {duplicateSymbolCount > 0 && (
              <button onClick={mergeDuplicates} disabled={merging}
                className="btn-primary text-2xs py-1 px-2.5 shrink-0">
                {merging ? 'Merging…' : `Merge ${duplicateSymbolCount} Duplicate${duplicateSymbolCount !== 1 ? 's' : ''}`}
              </button>
            )}
          </div>
          {mergeResult && <p className="text-2xs text-bull mb-1.5">{mergeResult}</p>}
          <p className="text-2xs text-gray-500 mb-2">
            "Duplicate position" and "Same ISIN" issues are the same stock/fund counted twice — safe to auto-merge above (combines quantity and average cost, keeps full transaction history). Every other issue below needs your own review — remove it from the Stocks / Mutual Funds holdings table using the ✕ button.
          </p>
          <div className="space-y-1">
            {report.issues.map(issue => (
              <div key={`${issue.holdingId}-${issue.type}`} className="flex items-center justify-between text-2xs bg-surface-hover/60 rounded px-2 py-1.5">
                <span className="text-gray-300 truncate">
                  <span className="text-bear font-medium">{ISSUE_LABELS[issue.type] ?? issue.type}</span>
                  {' — '}{issue.name || issue.symbol}
                </span>
                <span className="font-mono text-gray-400 shrink-0 ml-2"><Amount value={fmt(issue.currentValue)} /></span>
              </div>
            ))}
          </div>
        </div>
      </div>
    </div>
  );
}

/* Cards found in statement or payment emails but not saved yet — the same prompt as on Cards &
   Rewards, here so a new card is noticed without opening that tab. */
function NewCardsBanner() {
  const cards = useCachedQuery('/api/cards', () => cardApi.list().then(r => r.data));
  if (cards.error !== null) return <LoadFailure what="credit card suggestions" onRetry={() => { void cards.reload(); }} />;
  return <DetectedCardsPrompt cards={cards.data ?? []} onChanged={() => { void cards.reload(); }} />;
}

/* FD/RD/net-worth issues from the generalized reconciliation layer — same "flag it, never
   silently show a wrong number" pattern as IntegrityBanner above, for the domains that
   previously had no equivalent check at all. Manual review only; no auto-fix action here. */
function ReconciliationBanner({ issues, onOpen }: { issues: ReconciliationIssue[]; onOpen?: () => void }) {
  if (!issues.length) return null;
  const highSeverity = issues.filter(i => i.severity === 'HIGH').length;
  return (
    <div className="card border border-neutral/30 bg-neutral/5">
      <div className="flex items-start gap-3">
        <AlertTriangle size={20} className="text-neutral shrink-0 mt-0.5" />
        <div className="flex-1 min-w-0">
          <p className="text-sm font-semibold text-neutral mb-1.5">
            {issues.length} reconciliation issue{issues.length !== 1 ? 's' : ''} found
            {highSeverity > 0 ? ` (${highSeverity} high priority)` : ''}
          </p>
          <div className="space-y-1">
            {issues.map((issue, i) => (
              <div key={`${issue.domain}-${issue.type}-${issue.referenceId}-${i}`}
                className="text-2xs bg-surface-hover/60 rounded px-2 py-1.5 text-gray-300">
                <span className={issue.severity === 'HIGH' ? 'text-bear font-medium' : 'text-neutral font-medium'}>
                  {issue.domain}
                </span>
                {' — '}<MaskedSentence text={issue.description} />
              </div>
            ))}
          </div>
          {onOpen && (
            <button onClick={onOpen} className="text-2xs text-neutral underline mt-2">Open the Reconciliation Center</button>
          )}
        </div>
      </div>
    </div>
  );
}

// The hero used to switch to compact notation above ₹1 crore while <NetWorthBar/>, rendered
// directly below it, printed the same figure in full — the one net worth appearing twice on one
// screen as two different-looking numbers. Both now use the shared whole-rupee formatter.
const fmtINR = formatINR;

interface LinkCard { id: number; label: string; desc: string; Icon: typeof TrendingUp; tone: Tone }

// Each tile wears its module's hue, matching the sidebar and that page's own hero.
const LINK_CARDS: LinkCard[] = [
  { id: 13, label: 'Stocks',            desc: 'Holdings, BUY/SELL/HOLD signals & technicals', Icon: TrendingUp, tone: 'blue' },
  { id: 6,  label: 'Mutual Funds',      desc: 'SIP guidance, redemptions & benchmarks',       Icon: PieChart,   tone: 'violet' },
  { id: 8,  label: 'Wealth Tools',      desc: 'FDs, loans, other assets & calculators',       Icon: Landmark,   tone: 'teal' },
  { id: 12, label: 'Planning',          desc: 'Goals, reminders & tax view',                  Icon: Target,     tone: 'orange' },
  { id: 10, label: 'Income & Expenses', desc: 'Cash flow and monthly spend',                  Icon: Receipt,    tone: 'green' },
  { id: 11, label: 'Cards & Rewards',   desc: 'Credit cards and benefit tracking',            Icon: CreditCard, tone: 'amber' },
];

/** First-ever load only: the same shape as the page (hero + KPI row + two cards), so nothing jumps when data lands. */
function DashboardSkeleton() {
  return (
    <div className="space-y-6" role="status" aria-busy="true" aria-label="Loading dashboard">
      <div className="flex items-center gap-3">
        <Skeleton className="w-11 h-11 rounded-xl2" />
        <div className="space-y-2"><Skeleton className="h-5 w-40" /><Skeleton className="h-3 w-64 max-w-full" /></div>
      </div>
      <Skeleton className="h-40 rounded-card" />
      <div className="flex gap-3 overflow-hidden">{Array.from({ length: 4 }, (_, i) => <Skeleton key={i} className="h-[88px] flex-1 min-w-[11rem] rounded-card" />)}</div>
      <div className="grid gap-4 md:grid-cols-2"><Skeleton className="h-64 rounded-card" /><Skeleton className="h-64 rounded-card" /></div>
    </div>
  );
}

interface QuickAction { id: number; label: string; Icon: typeof TrendingUp; tone: Tone }

// Shortcuts to the things people do most; each opens the page where it happens.
const QUICK_ACTIONS: QuickAction[] = [
  { id: 10, label: 'Add expense', Icon: Receipt, tone: 'rose' },
  { id: 25, label: 'Upload statement', Icon: FileUp, tone: 'sky' },
  { id: 11, label: 'Best card to use', Icon: CreditCard, tone: 'amber' },
  { id: 15, label: 'Sync email', Icon: Mail, tone: 'teal' },
  { id: 12, label: 'Goals', Icon: Target, tone: 'orange' },
  { id: 32, label: 'Discover', Icon: Compass, tone: 'violet' },
  { id: 13, label: 'My stocks', Icon: TrendingUp, tone: 'blue' },
  { id: 9, label: 'Ask AI', Icon: Sparkles, tone: 'fuchsia' },
];

function QuickActions({ onNavigate }: { onNavigate: (tabId: number) => void }) {
  return (
    <nav aria-label="Quick actions" className="card !p-2">
      <ul className="grid grid-cols-4 lg:grid-cols-8 gap-1">
        {QUICK_ACTIONS.map(({ id, label, Icon, tone }) => (
          <li key={label}>
            <button type="button" onClick={() => onNavigate(id)} className={cx('qa-tile w-full', `tone-${tone}`)}>
              <span className="qa-icon" aria-hidden><Icon size={24} /></span>
              <span className="leading-tight">{label}</span>
            </button>
          </li>
        ))}
      </ul>
    </nav>
  );
}

/** How many data sources are current. Shown until every one is; a failed check simply hides it. */
function SetupNudge({ onNavigate }: { onNavigate: (tabId: number) => void }) {
  const q = useCachedQuery('/api/onboarding/checklist', () => onboardingApi.checklist().then(r => r.data));
  const d = q.data;
  if (!d || d.total === 0 || d.current >= d.total) return null;
  return (
    <button type="button" onClick={() => onNavigate(24)}
      className="card card-interactive tone-orange w-full text-left flex items-center gap-4">
      <span className="chip-icon chip-icon-lg shrink-0" aria-hidden><Rocket size={20} /></span>
      <span className="flex-1 min-w-0">
        <span className="flex items-baseline justify-between gap-2">
          <span className="text-sm font-semibold text-ink">Finish setting up</span>
          <span className="text-xs font-mono text-gray-400">{d.current} of {d.total} sources up to date</span>
        </span>
        <ProgressBar value={d.current} max={d.total} tone="orange" label="Sources up to date" className="mt-2" />
        <span className="block text-xs text-gray-500 mt-1.5">Each source you connect makes every figure here more complete.</span>
      </span>
      <ArrowRight size={20} aria-hidden className="text-tone-ink shrink-0" />
    </button>
  );
}

function greeting(now: Date, name: string | undefined): string {
  const h = now.getHours();
  const part = h < 12 ? 'Good morning' : h < 17 ? 'Good afternoon' : 'Good evening';
  const first = name?.trim().split(/\s+/)[0];
  return first ? `${part}, ${first}` : part;
}

// Light fills that stay legible on the green hero; each asset class keeps one hue.
const ALLOCATION: { key: 'equityPercent' | 'debtPercent' | 'cashPercent' | 'otherPercent'; label: string; color: string }[] = [
  { key: 'equityPercent', label: 'Equity', color: '#A7F3D0' },
  { key: 'debtPercent', label: 'Debt', color: '#93C5FD' },
  { key: 'cashPercent', label: 'Cash', color: '#FDE68A' },
  { key: 'otherPercent', label: 'Other', color: '#E9D5FF' },
];

/** Where the assets sit. The bar is drawn only when figures are shown, so hidden mode leaks no proportions. */
function AllocationStrip({ wealth, masked }: { wealth: PortfolioContext; masked: boolean }) {
  const parts = ALLOCATION.map(a => ({ ...a, pct: wealth[a.key] ?? null })).filter(a => a.pct !== null && a.pct > 0) as
    { key: string; label: string; color: string; pct: number }[];
  if (!parts.length || !(wealth.totalAssets > 0)) return null;
  return (
    <div className="mt-5">
      {!masked && (
        <div className="flex h-2.5 rounded-full overflow-hidden bg-white/15 gap-0.5" role="img"
          aria-label={`Assets: ${parts.map(p => `${p.label} ${p.pct.toFixed(0)}%`).join(', ')}`}>
          {parts.map(p => <span key={p.key} style={{ width: `${p.pct}%`, background: p.color }} />)}
        </div>
      )}
      <ul className="flex flex-wrap gap-x-4 gap-y-1 mt-2 text-xs text-white/90">
        {parts.map(p => (
          <li key={p.key} className="flex items-center gap-1.5">
            <span className="w-2 h-2 rounded-full" style={{ background: p.color }} aria-hidden />
            {p.label} <span className="font-mono font-semibold text-white"><Amount value={`${p.pct.toFixed(0)}%`} /></span>
          </li>
        ))}
      </ul>
    </div>
  );
}

// Landing page — net worth + allocation + quick links only, no recommendations of its own.
// Tab switching in this app is local state (see App.tsx AppShell), not routed — so navigation
// out of this page goes through the same onNavigate(tabId) callback the sidebar uses.
export function DashboardPage({ onNavigate }: { onNavigate: (tabId: number) => void }) {
  // Headline numbers: one cached query, so a revisit paints the last figures at once and refreshes behind them.
  const core = useCachedQuery('dashboard:core', async () => {
    const [{ data: summary }, { data: portfolios }, { data: wealth }] = await Promise.all([
      trackingApi.getSummary(), portfolioApi.list(), wealthApi.getSummary(),
    ]);
    let partial = false;
    let summaries: PortfolioSummary[] = [];
    if (portfolios.length) {
      summaries = (await Promise.all(
        portfolios.map(p => portfolioApi.getSummary(p.id).then(r => r.data).catch(() => { partial = true; return null; }))
      )).filter(Boolean) as PortfolioSummary[];
    }
    return { summary, wealth, summaries, partial };
  });
  // A failed check is reported as such, never as "no issues".
  const integrity = useCachedQuery(Q.integrity.key, Q.integrity.fetch);
  const recon = useCachedQuery(Q.reconciliation.key, Q.reconciliation.fetch);
  const summary: TrackingSummary | null = core.data?.summary ?? null;
  const wealth: PortfolioContext | null = core.data?.wealth ?? null;
  const summaries = core.data?.summaries ?? [];
  const holdingCount = summaries.flatMap(s => s.holdings ?? []).length;
  const partialHoldingsFailed = core.data?.partial ?? false;
  const integrityReport: IntegrityReport | null = integrity.data;
  const integrityFailed = integrity.error !== null;
  const reconFailed = recon.error !== null;
  const allIssues: ReconciliationIssue[] = recon.data?.issues ?? [];
  // Portfolio-domain issues surface via the integrity banner (with its own merge action) when it
  // loaded; if it didn't, they are shown with the rest instead of being dropped.
  const otherIssues = integrityFailed ? allIssues : allIssues.filter(i => i.domain !== 'PORTFOLIO');
  // Without this the hero rendered ₹0 as a statement of fact, under copy inviting the user to
  // "add holdings" — when the real situation is that we could not reach the server.
  const failed = core.error !== null;
  const loading = core.isLoading;
  // Shared with the Topbar's eye toggle — one privacy switch controls every screen.
  const masked = usePrivacyStore(s => s.masked);
  const toggleMasked = usePrivacyStore(s => s.toggle);
  const userName = useAuthStore(s => s.user?.name);

  const reloadCore = core.reload;
  const reloadIntegrity = integrity.reload;
  const reloadRecon = recon.reload;
  const load = useCallback(() => { void Promise.all([reloadCore(), reloadIntegrity(), reloadRecon()]); }, [reloadCore, reloadIntegrity, reloadRecon]);

  const netWorth = wealth?.netWorth ?? 0;
  const shownNetWorth = useCountUp(netWorth, { enabled: !masked && !failed });

  const now = new Date();
  const year = now.getFullYear();
  const month = now.getMonth() + 1;
  const prev = month === 1 ? { y: year - 1, m: 12 } : { y: year, m: month - 1 };
  const stamp = `${year}-${month}`;
  const cashFlow = useLoad<CashFlowData>(`dashboard:cashflow:${stamp}`, async () => {
    const [income, expenses] = await Promise.all([incomeApi.summary(year, month), expenseApi.summary(year, month)]);
    return { income: income.data, expenses: expenses.data };
  });
  const series = useLoad('dashboard:networth-series', () => netWorthApi.series().then(r => r.data));
  const sips = useLoad('dashboard:sips', () => scheduledInvestmentsApi.listAll().then(r => r.data));
  const recent = useLoad<RecentData>(`dashboard:recent:${stamp}`, async () => {
    const [e1, e2, i1, i2] = await Promise.all([
      expenseApi.list(year, month), expenseApi.list(prev.y, prev.m), incomeApi.list(year, month), incomeApi.list(prev.y, prev.m),
    ]);
    return { expenses: [...e1.data, ...e2.data], incomes: [...i1.data, ...i2.data] };
  });
  const charges = useLoad<unknown>(`dashboard:charges:${year}`, () => chargesApi.summary(year).then(r => r.data));
  const cards = useLoad('/api/cards', () => cardApi.list().then(r => r.data));
  const insights = useLoad(Q.todaysActions.key, Q.todaysActions.fetch);
  const monthLabel = now.toLocaleDateString('en-IN', { month: 'long', year: 'numeric' });
  const flaggedCharges = readChargesSummary(charges.data)?.flagged ?? 0;

  // A brand-new account: nothing owned, owed or tracked yet. It gets a guided start instead of a wall of empty widgets.
  const isNew = !failed && !!wealth && wealth.totalAssets === 0 && (wealth.totalLiabilities ?? wealth.loansOutstanding ?? 0) === 0
    && holdingCount === 0 && !cards.loading && cards.error === null && (cards.data?.length ?? 0) === 0;

  if (loading) return <DashboardSkeleton />;

  return (
    <div className="space-y-6">
      {/* ── Hero ── */}
      <div id="dash-networth" className="scroll-mt-anchor card-hero grid gap-6 lg:grid-cols-[minmax(0,1.35fr)_minmax(0,1fr)] items-center">
        <div>
          <div className="flex items-center justify-between gap-3 mb-3">
            <h2 className="text-base font-bold text-white">{greeting(now, userName)}</h2>
            <button type="button" onClick={load} aria-label="Refresh dashboard" title="Refresh" className="btn-icon"><RefreshCw size={20} aria-hidden /></button>
          </div>
          <div className="flex items-center gap-2 stat-label mb-2">
            <span className="inline-flex items-center justify-center w-6 h-6 rounded-md bg-white/20" aria-hidden><ShieldCheck size={16} /></span>
            Your net worth today
          </div>
          <div className="flex items-center gap-3">
            <div className="stat-value-hero">{failed ? '—' : masked ? '••••••' : fmtINR(Math.round(shownNetWorth))}</div>
            <button onClick={toggleMasked}
              aria-label={masked ? 'Show net worth' : 'Hide net worth'}
              title={masked ? 'Show net worth' : 'Hide net worth'}
              className="btn-icon shrink-0">
              {masked ? <Eye size={20} aria-hidden /> : <EyeOff size={20} aria-hidden />}
            </button>
          </div>
          <p className="text-xs text-white/90 mt-2">
            {failed
              ? 'Your figures could not be loaded — this is a connection problem, not an empty portfolio.'
              : holdingCount > 0
              ? `Across ${holdingCount} holding${holdingCount !== 1 ? 's' : ''} and your tracked assets & liabilities.`
              : isNew
              ? 'Nothing added yet. Follow the steps below and this fills in by itself.'
              : 'Add holdings under My Wealth to see your full picture here.'}
          </p>
          {!failed && wealth && <AllocationStrip wealth={wealth} masked={masked} />}
        </div>
        {!failed && wealth && (
          <StatGrid cols={3} className="hero-rows !grid-cols-1 min-[520px]:!grid-cols-3 lg:!grid-cols-1 !gap-2 min-[520px]:!gap-3 lg:!gap-2">
            <StatTile label="Total assets" value={fmtINR(wealth.totalAssets)} Icon={Wallet} tone="teal" />
            <StatTile label="Liabilities" value={fmtINR(wealth.totalLiabilities ?? wealth.loansOutstanding)} Icon={CreditCard} tone="rose" />
            <StatTile label="Holdings tracked" value={String(holdingCount)} Icon={TrendingUp} tone="green" sensitive={false} />
          </StatGrid>
        )}
      </div>

      {isNew && <WelcomeSteps hasCards={false} onNavigate={onNavigate} />}
      <QuickActions onNavigate={onNavigate} />
      {!isNew && <SetupNudge onNavigate={onNavigate} />}
      {integrityReport && <IntegrityBanner report={integrityReport} onMerged={load} />}
      <NewCardsBanner />
      {reconFailed
        ? <LoadFailure what="the data-integrity checks" onRetry={load} />
        : <ReconciliationBanner issues={otherIssues} onOpen={onNavigate ? () => onNavigate(22) : undefined} />}
      {partialHoldingsFailed && <LoadFailure what="some of your portfolio holdings" onRetry={load} />}
      {!isNew && (<>
      <SectionNav items={PAGE_ANCHORS[0]} />

      {failed || !wealth ? null : <KpiRow wealth={wealth} summaries={summaries} onNavigate={onNavigate} />}

      <div id="dash-cashflow" className="scroll-mt-anchor grid gap-4 grid-cols-[repeat(auto-fit,minmax(min(100%,24rem),1fr))]">
        <CashFlowCard state={cashFlow} monthLabel={monthLabel} onNavigate={onNavigate} />
        <PerformanceCard state={series} onNavigate={onNavigate} />
      </div>

      {failed
        ? <LoadFailure what="your net worth and holdings" onRetry={load} />
        : <NetWorthBar wealth={wealth} emi={summary?.totalMonthlyEmi ?? 0} />}

      <div id="dash-upcoming" className="scroll-mt-anchor grid gap-4 grid-cols-[repeat(auto-fit,minmax(min(100%,24rem),1fr))]">
        <UpcomingSipsCard state={sips} onNavigate={onNavigate} />
        <RecentTransactionsCard state={recent} onNavigate={onNavigate} />
      </div>

      <div id="dash-charges" className="scroll-mt-anchor grid gap-4 grid-cols-[repeat(auto-fit,minmax(min(100%,24rem),1fr))]">
        <BankingChargesCard state={charges} onNavigate={onNavigate} />
        <CardBenefitsCard state={cards} onNavigate={onNavigate} />
      </div>

      <div id="dash-alerts" className="scroll-mt-anchor grid gap-4 grid-cols-[repeat(auto-fit,minmax(min(100%,24rem),1fr))]">
        <AlertsCard
          dues={cardDues(cards.data ?? [], now)}
          flaggedCharges={flaggedCharges}
          reconciliationIssues={otherIssues.length}
          integrityIssues={integrityReport?.issueCount ?? 0}
          stalePrices={wealth?.holdingsStale ?? 0}
          loading={cards.loading}
          unchecked={[
            ...(cards.error !== null ? [{ label: 'card due dates', retry: cards.reload }] : []),
            ...(charges.error !== null && charges.error !== 404 ? [{ label: 'banking charge flags', retry: charges.reload }] : []),
          ]}
          onNavigate={onNavigate}
        />
        <InsightsCard state={insights} onNavigate={onNavigate} />
      </div>

      </>)}

      {/* ── Quick links — every module one tap away, no recommendation content duplicated here ── */}
      <section id="dash-modules" aria-labelledby="jump-to" className="scroll-mt-anchor">
        <SectionHeader title={<span id="jump-to">Jump to</span>} description="Every module is one click away" />
        <div className="grid grid-cols-1 md:grid-cols-2 lg:grid-cols-3 gap-4">
          {LINK_CARDS.map(({ id, label, desc, Icon, tone }) => (
            <button key={id} onClick={() => onNavigate(id)} className={cx('card card-interactive card-accent text-left group', `tone-${tone}`)}>
              <div className="flex items-center justify-between mb-3">
                <span className="chip-icon chip-icon-lg transition-transform duration-200 group-hover:scale-105" aria-hidden><Icon size={20} /></span>
                <ArrowRight size={16} aria-hidden className="text-gray-600 group-hover:text-tone-ink group-hover:translate-x-0.5 transition-all" />
              </div>
              <div className="font-semibold text-ink text-sm mb-0.5">{label}</div>
              <p className="text-xs text-gray-500">{desc}</p>
            </button>
          ))}
        </div>
      </section>
    </div>
  );
}
