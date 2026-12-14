import { useState, useEffect, useCallback } from 'react';
import {
  Sparkles, TrendingUp, TrendingDown, Minus, ArrowUpRight,
  ArrowDownRight, RefreshCw, Loader2, Brain, Activity, ShieldCheck,
  ChevronDown, ChevronUp, HelpCircle,
} from 'lucide-react';
import { AnalystPanel } from '../../components/market/AnalystPanel';
import { RedeemedInvestments } from '../../components/wealth/RedeemedInvestments';
import { AdvisorChat } from '../../components/advisor/AdvisorChat';
import { StatTile } from '../../components/shared/StatTile';
import { LoadFailure } from '../../components/shared/LoadFailure';
import { useMaskedText } from '../../hooks/useMasked';
import { portfolioApi } from '../../api/portfolio';
import { recommendationApi, recommendationMfApi, isInsufficient, modelCallRecord, type ModelExecution } from '../../api/analyst';
import type { NextAction, MfNextAction } from '../../api/analyst';
import { aiApi } from '../../api/ai';
import { AiProvenance } from '../../components/ai/AiProvenance';
import { ResearchSection } from '../../components/research/ResearchPanel';
import { marketApi } from '../../api/market';
import type { PortfolioSummary, HoldingDto, AiResponse, MarketOverview } from '../../types';
import { PageHeader } from '../../components/shared/PageHeader';
import { clickable } from '../../components/shared/clickable';

const fmtPrice = (n: number) =>
  new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR', minimumFractionDigits: 2, maximumFractionDigits: 2 }).format(n);
const fmtINR = (n: number) =>
  new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR', maximumFractionDigits: 0 }).format(n || 0);

type ActionKind = NextAction | MfNextAction;

interface Action {
  holding: HoldingDto;
  kind: ActionKind;
  headline: string;
  reason: string;
  signal?: string;
  /** The rule's raw BUY/SELL/HOLD reading — shown as unvalidated when no call has a proven edge. */
  ruleOutput?: string;
  ruleEvidence?: string;
  modelLevels?: ModelExecution | null;
  modelRecord?: string | null;
  trend?: string;
  rsi?: number;
  confidenceScore?: number | null;
  taxImpact?: string | null;
  /** The fund engine's own working — what it looked at and why. Shown when the card is expanded. */
  fundDetail?: { positives: string[]; risks: string[]; factors: { name: string; reading?: string | null; note?: string | null }[]; basis: string };
}

const ACTION_META: Record<ActionKind, { label: string; cls: string; Icon: any }> = {
  ACCUMULATE:  { label: 'Accumulate',  cls: 'text-bull bg-bull/10 border-bull/30',       Icon: ArrowUpRight },
  CONTINUE:    { label: 'Continue',    cls: 'text-bull bg-bull/10 border-bull/30',       Icon: TrendingUp },
  BOOK_PROFIT: { label: 'Book Profit', cls: 'text-neutral bg-neutral/10 border-neutral/30', Icon: TrendingDown },
  EXIT:        { label: 'Exit',        cls: 'text-bear bg-bear/10 border-bear/30',       Icon: ArrowDownRight },
  REVIEW:      { label: 'Review',      cls: 'text-neutral bg-neutral/10 border-neutral/30', Icon: Activity },
  HOLD:        { label: 'Hold',        cls: 'text-gray-400 bg-surface-hover border-surface-border', Icon: Minus },
  // MF-specific next actions (from RecommendationEngine.recommendMf)
  CONTINUE_SIP:           { label: 'Continue SIP',  cls: 'text-bull bg-bull/10 border-bull/30',       Icon: TrendingUp },
  INCREASE_SIP:           { label: 'Increase SIP',  cls: 'text-bull bg-bull/10 border-bull/30',       Icon: ArrowUpRight },
  PAUSE_SIP:              { label: 'Pause SIP',     cls: 'text-neutral bg-neutral/10 border-neutral/30', Icon: Activity },
  REDIRECT_SIP:           { label: 'Redirect SIP',  cls: 'text-neutral bg-neutral/10 border-neutral/30', Icon: Activity },
  TOP_UP:                 { label: 'Top up',        cls: 'text-bull bg-bull/10 border-bull/30',       Icon: ArrowUpRight },
  PARTIAL_PROFIT_BOOKING: { label: 'Book Partial Profit', cls: 'text-neutral bg-neutral/10 border-neutral/30', Icon: TrendingDown },
  FULL_REDEMPTION:        { label: 'Redeem',        cls: 'text-bear bg-bear/10 border-bear/30',       Icon: ArrowDownRight },
  REBALANCE:              { label: 'Rebalance',     cls: 'text-neutral bg-neutral/10 border-neutral/30', Icon: Activity },
  SWITCH_FUND:            { label: 'Switch Fund',   cls: 'text-bear bg-bear/10 border-bear/30',       Icon: ArrowDownRight },
  // Not an action — the engine had nothing verifiable to work from, or the call failed.
  // Styled unlike Hold (dashed, unfilled, dimmer) so it can't be read as "nothing to do".
  AVOID:                  { label: 'Avoid adding',  cls: 'text-bear bg-bear/10 border-bear/30',       Icon: ArrowDownRight },
  NO_ACTIONABLE_SIGNAL:   { label: 'No signal',     cls: 'text-gray-400 bg-surface-hover border-surface-border', Icon: Minus },
  STALE_DATA:             { label: 'Stale data',    cls: 'text-amber-300 bg-transparent border-dashed border-amber-500/50', Icon: HelpCircle },
  INSUFFICIENT_DATA:      { label: 'No data',       cls: 'text-gray-600 bg-transparent border-dashed border-gray-700', Icon: HelpCircle },
};

const HEADLINE: Record<ActionKind, string> = {
  ACCUMULATE: 'Add on strength', CONTINUE: 'Ride the trend', BOOK_PROFIT: 'Book partial profit',
  EXIT: 'Exit / cut losses', REVIEW: 'Review position', HOLD: 'Hold',
  CONTINUE_SIP: 'Keep the SIP running', INCREASE_SIP: 'Step up the SIP', PAUSE_SIP: 'Pause new contributions',
  REDIRECT_SIP: 'Send future SIP instalments to a stronger fund', TOP_UP: 'Add a lump sum (staggered)',
  PARTIAL_PROFIT_BOOKING: 'Book partial profit', FULL_REDEMPTION: 'Redeem', REBALANCE: 'Rebalance allocation',
  SWITCH_FUND: 'Switch to a better fund',
  AVOID: 'Avoid adding for now', NO_ACTIONABLE_SIGNAL: 'No validated signal', STALE_DATA: 'Price data is out of date',
  INSUFFICIENT_DATA: 'Not enough data to analyse',
};

// The single call every tab uses for BUY/HOLD/SELL + next action — same engine
// as the Research/Analyst panel and the Portfolio holdings badge, so this can
// never show a different verdict for the same stock than those tabs do.
async function decide(h: HoldingDto, totalMfPortfolioValue: number): Promise<Action> {
  if (h.symbol.endsWith('.MF')) {
    try {
      const { data } = await recommendationMfApi.get({
        symbol: h.symbol, fundName: h.name, schemeCode: h.amfiSchemeCode ?? undefined, buyDate: h.buyDate ?? undefined, xirr: h.xirr ?? undefined,
        investedValue: h.investedValue ?? 0, currentValue: h.currentValue ?? 0, quantity: h.quantity,
        totalMfPortfolioValue,
      });
      const kind = (isInsufficient(data) ? 'INSUFFICIENT_DATA' : data.nextAction) as ActionKind;
      return {
        holding: h, kind, headline: HEADLINE[kind] ?? 'Hold',
        reason: data.nextActionReason || [...(data.positives || []), ...(data.risks || [])].join(' ') || data.basis,
        confidenceScore: data.confidenceScore, taxImpact: data.taxImpact,
        fundDetail: { positives: data.positives ?? [], risks: data.risks ?? [], factors: data.factorBreakdown ?? [], basis: data.basis },
      };
    } catch {
      // The call failed, so we know nothing about this fund right now. Deriving a verdict
      // from P&L here ("in profit → CONTINUE_SIP") would be inventing a recommendation the
      // engine never made, and it would look identical to a real one.
      return { holding: h, kind: 'INSUFFICIENT_DATA', headline: HEADLINE.INSUFFICIENT_DATA,
        reason: 'Could not reach the recommendation service — no recommendation is shown rather than guessing one.' };
    }
  }
  try {
    const { data } = await recommendationApi.get(h.symbol, { name: h.name, pnlPercent: h.pnlPercent });
    const insufficient = isInsufficient(data);
    const kind = (insufficient ? 'INSUFFICIENT_DATA' : data.nextAction) as ActionKind;
    return {
      holding: h, kind, headline: HEADLINE[kind] ?? 'Hold',
      // Never the AI narrative: the reason must come from the engine's own verified inputs.
      reason: data.nextActionReason || data.basis,
      // Indicator context is only shown when it's real — on the INSUFFICIENT path the
      // rating is null and the trend is UNKNOWN.
      signal: data.rating === 'BUY' || data.rating === 'SELL' ? data.rating : undefined,
      ruleOutput: insufficient ? undefined : data.ruleOutput ?? undefined,
      ruleEvidence: data.signalValidation?.summary,
      modelLevels: insufficient ? undefined : data.modelExecution,
      modelRecord: insufficient ? undefined : modelCallRecord(data.ruleOutput, data.signalValidation),
      trend: insufficient ? undefined : data.fundamentals?.trend,
      rsi: insufficient ? undefined : data.fundamentals?.rsi ?? undefined,
      confidenceScore: data.confidenceScore,
    };
  } catch {
    return { holding: h, kind: 'INSUFFICIENT_DATA', headline: HEADLINE.INSUFFICIENT_DATA,
      reason: 'Could not reach the recommendation service — no recommendation is shown rather than guessing one.' };
  }
}

export function Tab9AiAdvisor() {
  const maskText = useMaskedText();
  const [summary, setSummary] = useState<PortfolioSummary | null>(null);
  const [actions, setActions] = useState<Action[]>([]);
  const [loading, setLoading] = useState(true);
  const [loadFailed, setLoadFailed] = useState(false);
  const [aiReview, setAiReview] = useState<AiResponse | null>(null);
  const [aiLoading, setAiLoading] = useState(false);
  const [aiError, setAiError] = useState<string | null>(null);
  const [market, setMarket] = useState<MarketOverview | null>(null);
  const [expanded, setExpanded] = useState<number | null>(null);
  // Bumped per symbol when its research completes, so the analyst panel above it reloads.
  const [researched, setResearched] = useState<Record<string, number>>({});

  const load = useCallback(async () => {
    setLoading(true);
    setLoadFailed(false);
    try {
      // Every portfolio, not just the largest — a holding in a second portfolio row still needs advice.
      const { data: sum } = await portfolioApi.getCombinedSummary();
      if (!sum.holdings?.length) { setSummary(null); setActions([]); setLoading(false); return; }
      setSummary(sum);

      const totalMfPortfolioValue = sum.mfCurrentValue ?? 0;
      const acts = await Promise.all((sum.holdings ?? []).map(h => decide(h, totalMfPortfolioValue)));
      // priority order for display — most urgent first
      const rank: Record<ActionKind, number> = {
        EXIT: 0, FULL_REDEMPTION: 0,
        BOOK_PROFIT: 1, PARTIAL_PROFIT_BOOKING: 1,
        REVIEW: 2, REBALANCE: 2, SWITCH_FUND: 2,
        ACCUMULATE: 3, INCREASE_SIP: 3,
        CONTINUE: 4, CONTINUE_SIP: 4,
        PAUSE_SIP: 4.5, REDIRECT_SIP: 2, TOP_UP: 3,
        HOLD: 5, AVOID: 3.5, NO_ACTIONABLE_SIGNAL: 5.5, STALE_DATA: 5.8,
        // Least urgent — there's nothing to act on, because there was nothing to analyse.
        INSUFFICIENT_DATA: 6,
      };
      acts.sort((a, b) => rank[a.kind] - rank[b.kind]);
      setActions(acts);
    } catch { setLoadFailed(true); } finally { setLoading(false); }
    marketApi.getOverview().then(r => setMarket(r.data)).catch(() => {});
  }, []);

  useEffect(() => { load(); }, [load]);

  const runAiReview = async () => {
    if (!summary) return;
    setAiLoading(true);
    setAiError(null);
    try { const { data } = await aiApi.portfolioReview(summary.portfolioId); setAiReview(data); }
    catch (err: any) {
      setAiError(err?.response?.data?.message || 'AI review service is currently unavailable. Please verify your configured AI provider and try again.');
    } finally { setAiLoading(false); }
  };

  const counts = actions.reduce((m, a) => { m[a.kind] = (m[a.kind] ?? 0) + 1; return m; }, {} as Record<string, number>);
  const exitCount = (counts.EXIT ?? 0) + (counts.BOOK_PROFIT ?? 0) + (counts.FULL_REDEMPTION ?? 0) + (counts.PARTIAL_PROFIT_BOOKING ?? 0);
  const continueCount = (counts.CONTINUE ?? 0) + (counts.ACCUMULATE ?? 0) + (counts.CONTINUE_SIP ?? 0) + (counts.INCREASE_SIP ?? 0) + (counts.TOP_UP ?? 0);
  const reviewCount = (counts.REVIEW ?? 0) + (counts.REBALANCE ?? 0) + (counts.SWITCH_FUND ?? 0) + (counts.PAUSE_SIP ?? 0) + (counts.REDIRECT_SIP ?? 0);
  // Counted separately and never folded into an actionable bucket — these holdings have no
  // verdict at all, so rolling them into "Continue / Add" would overstate how much of the
  // portfolio the engine has actually vouched for.
  const noDataCount = counts.INSUFFICIENT_DATA ?? 0;

  return (
    <div className="space-y-5">
      <div className="flex items-start justify-between gap-3 flex-wrap">
        <PageHeader art="ai" Icon={Brain} title="AI Advisor" subtitle="Research each holding — the verdict, the full analysis behind it, and an AI review of the portfolio" />
        <button onClick={load} className="btn-secondary flex items-center gap-1.5 text-sm">
          <RefreshCw size={20} className={loading ? 'animate-spin' : ''} /> Refresh
        </button>
      </div>

      {/* Market pulse */}
      {market && (
        <div className="flex flex-wrap gap-3">
          {[
            ['NIFTY 50', market.nifty50], ['SENSEX', market.sensex], ['BANK NIFTY', market.bankNifty],
          ].map(([label, idx]: any) => idx && (
            <div key={label} className="card py-2 px-3 flex items-center gap-3">
              <span className="text-2xs text-gray-500 uppercase tracking-wider">{label}</span>
              <span className="text-sm font-mono text-ink">{idx.value?.toLocaleString('en-IN')}</span>
              <span className={`text-xs font-mono ${idx.changePercent >= 0 ? 'text-bull' : 'text-bear'}`}>
                {idx.changePercent >= 0 ? '+' : ''}{idx.changePercent?.toFixed(2)}%
              </span>
            </div>
          ))}
        </div>
      )}

      {loading ? (
        <div className="card h-40 flex items-center justify-center text-gray-500"><Loader2 className="animate-spin mr-2" size={16} /> Analysing your portfolio…</div>
      ) : loadFailed ? (
        <LoadFailure what="your portfolio analysis" onRetry={load} />
      ) : !summary || !actions.length ? (
        <div className="card text-center py-12 text-gray-500">
          <Brain size={24} className="mx-auto mb-3 opacity-20" />
          <p className="text-sm">No holdings to analyse yet.</p>
          <p className="text-xs mt-1">Add stocks &amp; mutual funds, then come back for daily actions.</p>
        </div>
      ) : (
        <>
          {/* Summary strip */}
          <div className={`grid gap-3 ${noDataCount ? 'grid-cols-2 md:grid-cols-4' : 'grid-cols-3'}`}>
            <StatTile label="Continue / Add" value={String(continueCount)} Icon={TrendingUp} tone="bull" sensitive={false} />
            <StatTile label="Review" value={String(reviewCount)} Icon={Activity} tone="neutral" sensitive={false} />
            <StatTile label="Exit / Book" value={String(exitCount)} Icon={TrendingDown} tone="bear" sensitive={false} />
            {noDataCount > 0 && (
              <StatTile label="Not analysed" value={String(noDataCount)} Icon={HelpCircle} tone="neutral"
                sub="No verdict — insufficient data" sensitive={false} />
            )}
          </div>

          {/* AI review */}
          <div className="card-elevated">
            <div className="row-split mb-3">
              <div className="flex items-center gap-2.5">
                <div className="icon-badge-brand"><Sparkles size={16} /></div>
                <h3 className="font-bold text-ink text-sm">AI Portfolio Review</h3>
              </div>
              {!aiReview && (
                <button onClick={runAiReview} disabled={aiLoading} className="btn-primary text-xs py-1.5 px-3 flex items-center gap-1.5">
                  {aiLoading ? <><Loader2 size={16} className="animate-spin" /> Thinking…</> : <><Brain size={16} /> Generate</>}
                </button>
              )}
            </div>
            {aiReview ? (
              <div className="space-y-3">
                <p className="text-sm text-gray-300 leading-relaxed">{aiReview.summary}</p>
                {aiReview.risks?.length > 0 && (
                  <div>
                    <div className="text-2xs uppercase tracking-wider text-bear mb-1">Risks</div>
                    <ul className="space-y-1">{aiReview.risks.map((r, i) => <li key={i} className="text-xs text-gray-400 flex gap-1.5"><span className="text-bear">▸</span>{r}</li>)}</ul>
                  </div>
                )}
                {aiReview.opportunities?.length > 0 && (
                  <div>
                    <div className="text-2xs uppercase tracking-wider text-bull mb-1">Opportunities</div>
                    <ul className="space-y-1">{aiReview.opportunities.map((r, i) => <li key={i} className="text-xs text-gray-400 flex gap-1.5"><span className="text-bull">▸</span>{r}</li>)}</ul>
                  </div>
                )}
                <AiProvenance data={aiReview} />
              </div>
            ) : aiError ? (
              <div className="rounded-lg border border-bear/30 bg-bear/5 p-3 text-xs text-bear">{aiError}</div>
            ) : (
              <p className="text-xs text-gray-600">Generate an AI-written review of your whole portfolio — strengths, risks and opportunities.</p>
            )}
          </div>

          {/* Per-holding actions */}
          <div>
            <h3 className="section-title"><div className="icon-badge-bull"><ShieldCheck size={16} /></div> Verdict for each holding</h3>
            <div className="grid grid-cols-1 md:grid-cols-2 gap-3">
              {actions.map(a => {
                const meta = ACTION_META[a.kind] ?? ACTION_META.HOLD;
                const Icon = meta.Icon;
                const isStock = !(a.holding.symbol ?? '').endsWith('.MF');
                const open = expanded === a.holding.id;
                return (
                  <div key={a.holding.id} className={`card py-3 ${open ? 'md:col-span-2' : ''}`}>
                    <div className="cursor-pointer" {...clickable(() => setExpanded(open ? null : a.holding.id), open)}>
                      <div className="flex items-start justify-between mb-1.5">
                        <div className="min-w-0">
                          <div className="font-mono text-ink text-sm font-semibold">{a.holding.symbol.replace('.NS', '').replace('.MF', '')}</div>
                          <div className="text-2xs text-gray-600 truncate max-w-[180px]">{a.holding.name}</div>
                        </div>
                        <span className={`text-2xs font-semibold px-2 py-0.5 rounded border flex items-center gap-1 shrink-0 ${meta.cls}`}>
                          <Icon size={16} /> {meta.label}
                        </span>
                      </div>
                      <div className="flex items-center gap-3 mb-1.5 text-2xs flex-wrap">
                        <span className="text-gray-500">Value <span className="text-gray-300 font-mono">{maskText(fmtINR(a.holding.currentValue))}</span></span>
                        <span className={a.holding.pnlPercent >= 0 ? 'text-bull' : 'text-bear'}>
                          {maskText(`${a.holding.pnlPercent >= 0 ? '+' : ''}${a.holding.pnlPercent?.toFixed(1)}%`)}
                        </span>
                        {a.signal && <span className="text-gray-600">Validated {a.signal}{a.confidenceScore != null ? ` · ${a.confidenceScore}% historical hit rate` : ''}</span>}
                        {a.trend && <span className="text-gray-600">{a.trend.replace(/_/g, ' ').toLowerCase()}</span>}
                        {a.rsi != null && <span className="text-gray-600">RSI {a.rsi.toFixed(0)}</span>}
                      </div>
                      {isStock && a.ruleOutput && ['BUY', 'SELL', 'HOLD'].includes(a.ruleOutput) && (
                        <div className="mb-1.5 rounded border border-surface-border/60 px-2 py-1.5 text-2xs" title={a.ruleEvidence}>
                          <div className="flex items-center gap-1.5 flex-wrap">
                            <span className="text-gray-500">Model call</span>
                            <span className={`font-semibold ${a.ruleOutput === 'BUY' ? 'text-bull' : a.ruleOutput === 'SELL' ? 'text-bear' : 'text-gray-300'}`}>{a.ruleOutput}</span>
                            {a.signal
                              ? <span className="px-1 rounded bg-bull/10 text-bull border border-bull/30">Validated</span>
                              : <span className="px-1 rounded text-amber-300/90 border border-dashed border-amber-500/50">Unvalidated</span>}
                            {a.modelRecord && <span className="text-gray-600">· {a.modelRecord}</span>}
                          </div>
                          {a.modelLevels && (
                            <div className="mt-1 font-mono text-gray-400">
                              Entry {fmtPrice(a.modelLevels.entryLow)}–{fmtPrice(a.modelLevels.entryHigh)} · Stop {fmtPrice(a.modelLevels.stopLoss)} · Target {fmtPrice(a.modelLevels.takeProfit)}
                              {a.modelLevels.riskRewardRatio != null && <span className="text-gray-600"> · R:R {a.modelLevels.riskRewardRatio}</span>}
                            </div>
                          )}
                        </div>
                      )}
                      <p className="text-xs text-gray-400 leading-snug"><span className="text-ink font-medium">{a.headline}.</span> {a.reason}</p>
                      {a.taxImpact && <p className="text-2xs text-neutral/90 mt-1">{a.taxImpact}</p>}
                      <div className="text-2xs text-brand mt-1.5 flex items-center gap-1">
                        {open ? <ChevronUp size={16} /> : <ChevronDown size={16} />}
                        {open ? 'Hide full analysis' : isStock ? 'Why? Full analysis and research' : 'Fund research'}
                      </div>
                    </div>
                    {open && (
                      <div className="mt-3 pt-3 border-t border-surface-border/40 space-y-3">
                        {isStock && <AnalystPanel symbol={a.holding.symbol} name={a.holding.name} reloadKey={researched[a.holding.symbol]} />}
                        {a.fundDetail && (
                          <div className="space-y-2 text-xs">
                            {a.fundDetail.factors.map((f, i) => (
                              <div key={i} className="text-gray-400"><span className="text-ink font-medium">{f.name}</span>{f.reading ? ` · ${f.reading}` : ''}{f.note ? ` — ${f.note}` : ''}</div>
                            ))}
                            {a.fundDetail.positives.map((r, i) => <div key={`p${i}`} className="text-gray-400 flex gap-1.5"><span className="text-bull">▸</span>{r}</div>)}
                            {a.fundDetail.risks.map((r, i) => <div key={`r${i}`} className="text-gray-400 flex gap-1.5"><span className="text-bear">▸</span>{r}</div>)}
                            <p className="text-2xs text-gray-600">{a.fundDetail.basis}</p>
                          </div>
                        )}
                        <ResearchSection subject={isStock ? { kind: 'stock', symbol: a.holding.symbol, name: a.holding.name } : { kind: 'fund', symbol: a.holding.symbol }}
                          title={isStock ? 'AI Research' : 'AI fund research'}
                          onResult={() => setResearched(m => ({ ...m, [a.holding.symbol]: (m[a.holding.symbol] ?? 0) + 1 }))} />
                      </div>
                    )}
                  </div>
                );
              })}
            </div>
            <p className="text-2xs text-gray-700 mt-3">Signals are generated from technical indicators and are informational, not financial advice.</p>
          </div>
        </>
      )}

      <AdvisorChat />

      {/* Mutual Fund Reinvestment Tracker */}
      <RedeemedInvestments />
    </div>
  );
}
