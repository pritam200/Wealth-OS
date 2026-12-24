import { useState, useEffect, useCallback } from 'react';
import {
  Sparkles, TrendingUp, TrendingDown, Minus, RefreshCw, Loader2, Brain, ShieldCheck,
  ChevronDown, ChevronUp, HelpCircle,
} from 'lucide-react';
import { RedeemedInvestments } from '../../components/wealth/RedeemedInvestments';
import { AdvisorChat } from '../../components/advisor/AdvisorChat';
import { StatTile } from '../../components/shared/StatTile';
import { LoadFailure } from '../../components/shared/LoadFailure';
import { useMaskedText } from '../../hooks/useMasked';
import { portfolioApi } from '../../api/portfolio';
import {
  decisionApi, RECOMMENDATION_META, TONE_CLASS, GRADE_META, HORIZONS,
  type InvestmentDecision, type Recommendation, type Horizon,
} from '../../api/decision';
import { useHorizonStore } from '../../store/horizonStore';
import { DecisionReport } from '../../components/decision/DecisionReport';
import { aiApi } from '../../api/ai';
import { AiProvenance } from '../../components/ai/AiProvenance';
import { ResearchSection } from '../../components/research/ResearchPanel';
import type { PortfolioSummary, HoldingDto, AiResponse } from '../../types';
import { PageHeader } from '../../components/shared/PageHeader';
import { clickable } from '../../components/shared/clickable';

const fmtINR = (n: number) =>
  new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR', maximumFractionDigits: 0 }).format(n || 0);

interface Action {
  holding: HoldingDto;
  /** Null when the decision service could not be reached — shown as not analysed, never as HOLD. */
  decision: InvestmentDecision | null;
}

const TONE_ICON = { buy: TrendingUp, hold: Minus, sell: TrendingDown, none: HelpCircle } as const;

// Most urgent first; holdings with no decision last, since there is nothing to act on.
const RANK: Record<Recommendation, number> = {
  SELL: 0, PARTIAL_SELL: 1, AVOID: 2, STRONG_BUY: 3, BUY: 4, HOLD: 5, INSUFFICIENT_DATA: 6,
};

// The same decision engine the holdings badges and Today's Actions use, so a holding can never
// read one way here and another way elsewhere.
async function decide(h: HoldingDto, horizon: Horizon | null): Promise<Action> {
  try {
    const { data } = h.symbol.endsWith('.MF')
      ? await decisionApi.fund({ symbol: h.symbol, fundName: h.name, schemeCode: h.amfiSchemeCode ?? undefined, horizon: horizon ?? undefined })
      : await decisionApi.stock(h.symbol, horizon ?? undefined);
    return { holding: h, decision: data };
  } catch {
    return { holding: h, decision: null };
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
  const [expanded, setExpanded] = useState<number | null>(null);
  const horizon = useHorizonStore(st => st.horizon);
  const setHorizon = useHorizonStore(st => st.setHorizon);

  const load = useCallback(async () => {
    setLoading(true);
    setLoadFailed(false);
    try {
      // Every portfolio, not just the largest — a holding in a second portfolio row still needs advice.
      const { data: sum } = await portfolioApi.getCombinedSummary();
      if (!sum.holdings?.length) { setSummary(null); setActions([]); setLoading(false); return; }
      setSummary(sum);

      const acts = await Promise.all((sum.holdings ?? []).map(h => decide(h, horizon)));
      const rank = (a: Action) => a.decision ? RANK[a.decision.recommendation] : 7;
      acts.sort((a, b) => rank(a) - rank(b));
      setActions(acts);
    } catch { setLoadFailed(true); } finally { setLoading(false); }
  }, [horizon]);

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

  const count = (...recs: Recommendation[]) => actions.filter(a => a.decision && recs.includes(a.decision.recommendation)).length;
  const buyCount = count('STRONG_BUY', 'BUY');
  const holdCount = count('HOLD');
  const sellCount = count('PARTIAL_SELL', 'SELL', 'AVOID');
  // Counted separately and never folded into an actionable bucket — these holdings have no
  // decision at all, so rolling them into Hold would overstate what the engine has vouched for.
  const noDataCount = actions.length - buyCount - holdCount - sellCount;

  return (
    <div className="space-y-5">
      <PageHeader art="ai" Icon={Brain} title="AI Advisor" subtitle="A rule-based decision for each holding with the evidence behind it, plus AI research and review kept separate as opinion"
        actions={(
          <div className="flex items-center gap-2">
            <label className="flex items-center gap-1.5 text-xs text-gray-500">
              Horizon
              <select aria-label="Investment horizon" className="input-field py-1 text-xs w-auto"
                      value={horizon ?? ''} onChange={e => setHorizon(e.target.value as Horizon)}>
                {!horizon && <option value="">Not chosen (3–5 yrs assumed)</option>}
                {HORIZONS.map(h => <option key={h.value} value={h.value}>{h.label}</option>)}
              </select>
            </label>
            <button onClick={load} className="btn-secondary flex items-center gap-1.5 text-sm">
              <RefreshCw size={16} className={loading ? 'animate-spin' : ''} /> Refresh
            </button>
          </div>
        )} />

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
            <StatTile label="Buy / Add" value={String(buyCount)} Icon={TrendingUp} tone="bull" sensitive={false} />
            <StatTile label="Hold" value={String(holdCount)} Icon={Minus} tone="neutral" sensitive={false} />
            <StatTile label="Reduce / Sell" value={String(sellCount)} Icon={TrendingDown} tone="bear" sensitive={false} />
            {noDataCount > 0 && (
              <StatTile label="No decision" value={String(noDataCount)} Icon={HelpCircle} tone="neutral"
                sub="Insufficient data — do not decide yet" sensitive={false} />
            )}
          </div>

          {/* AI review */}
          <div className="card-elevated">
            <div className="row-split mb-3">
              <div className="flex items-center gap-2.5">
                <div className="icon-badge-brand"><Sparkles size={16} /></div>
                <h3 className="font-bold text-ink text-sm">AI Portfolio Review</h3>
                <span className="text-[10px] uppercase tracking-wide px-1 rounded border text-violet-300/90 border-violet-400/30">Opinion</span>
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
                const d = a.decision;
                const meta = d ? RECOMMENDATION_META[d.recommendation] : RECOMMENDATION_META.INSUFFICIENT_DATA;
                const Icon = TONE_ICON[meta.tone];
                const isStock = !(a.holding.symbol ?? '').endsWith('.MF');
                const open = expanded === a.holding.id;
                const why = !d ? 'Could not reach the decision service — no recommendation is shown rather than guessing one.'
                  : d.holdJustification ?? d.keyReasons[0] ?? d.summary;
                return (
                  <div key={a.holding.id} className={`card py-3 ${open ? 'md:col-span-2' : ''}`}>
                    <div className="cursor-pointer" {...clickable(() => setExpanded(open ? null : a.holding.id), open)}>
                      <div className="flex items-start justify-between mb-1.5">
                        <div className="min-w-0">
                          <div className="font-mono text-ink text-sm font-semibold">{a.holding.symbol.replace('.NS', '').replace('.MF', '')}</div>
                          <div className="text-2xs text-gray-600 truncate max-w-[180px]">{a.holding.name}</div>
                        </div>
                        <span className={`text-2xs font-semibold px-2 py-0.5 rounded border flex items-center gap-1 shrink-0 ${TONE_CLASS[meta.tone]}`}>
                          <Icon size={16} /> {meta.short}
                        </span>
                      </div>
                      <div className="flex items-center gap-3 mb-1.5 text-2xs flex-wrap">
                        <span className="text-gray-500">Value <span className="text-gray-300 font-mono">{maskText(fmtINR(a.holding.currentValue))}</span></span>
                        <span className={a.holding.pnlPercent >= 0 ? 'text-bull' : 'text-bear'}>
                          {maskText(`${a.holding.pnlPercent >= 0 ? '+' : ''}${a.holding.pnlPercent?.toFixed(1)}%`)}
                        </span>
                        {d && d.recommendation !== 'INSUFFICIENT_DATA' && <span className="text-gray-500">{d.confidence.toLowerCase()} confidence</span>}
                        {d && <span className={`px-1 rounded border ${GRADE_META[d.dataQuality].cls}`}>{GRADE_META[d.dataQuality].label}</span>}
                        {d?.priceDate && <span className="text-gray-600">data as of {d.priceDate}</span>}
                      </div>
                      <p className="text-xs text-gray-400 leading-snug">{why}</p>
                      <div className="text-2xs text-brand mt-1.5 flex items-center gap-1">
                        {open ? <ChevronUp size={16} /> : <ChevronDown size={16} />}
                        {open ? 'Hide full analysis' : 'Why? Full analysis, data quality and sources'}
                      </div>
                    </div>
                    {open && (
                      <div className="mt-3 pt-3 border-t border-surface-border/40 space-y-4">
                        {d && <DecisionReport d={d} onHorizonChange={setHorizon} />}
                        <div>
                          <div className="flex items-center gap-1.5 mb-1.5 text-2xs text-gray-500">
                            <span className="text-[10px] uppercase tracking-wide px-1 rounded border text-violet-300/90 border-violet-400/30">Opinion</span>
                            AI research is commentary. It does not feed the decision above.
                          </div>
                          <ResearchSection subject={isStock ? { kind: 'stock', symbol: a.holding.symbol, name: a.holding.name } : { kind: 'fund', symbol: a.holding.symbol }}
                            title={isStock ? 'AI Research' : 'AI fund research'} />
                        </div>
                      </div>
                    )}
                  </div>
                );
              })}
            </div>
            <p className="text-2xs text-gray-700 mt-3">Decisions combine fundamentals, valuation, technicals and risk (stocks) or category-relative performance, risk-adjusted return and cost (funds), weighted by your horizon. Informational, not financial advice.</p>
          </div>
        </>
      )}

      <AdvisorChat />

      {/* Mutual Fund Reinvestment Tracker */}
      <RedeemedInvestments />
    </div>
  );
}
