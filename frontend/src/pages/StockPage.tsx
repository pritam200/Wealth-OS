import { useEffect, useState } from 'react';
import { useParams } from 'react-router-dom';
import { CHART, tooltipStyle } from '../theme/chartTheme';
import { marketApi } from '../api/market';
import { recommendationApi, isInsufficient, NON_CALL_LABEL, PENDING_RETRY_MS } from '../api/analyst';
import type { AnalystAssessment } from '../api/analyst';
import { AiCopilot } from '../components/ai/AiCopilot';
import { AnalysisDetails } from '../components/market/AnalysisDetails';
import { ValuationCard } from '../components/market/ValuationCard';
import { ResearchPanel } from '../components/research/ResearchPanel';
import { useResearch } from '../components/research/useResearch';
import type { QuoteDto, TechnicalAnalysis, PriceHistory, NewsItem } from '../types';
import { TrendingUp, TrendingDown, ExternalLink, HelpCircle, RotateCw, Loader2 } from 'lucide-react';
import { AreaChart, Area, XAxis, YAxis, Tooltip, ResponsiveContainer, ReferenceLine } from 'recharts';
import { format, subDays } from 'date-fns';

const fmt = (n: number) => n == null || Number.isNaN(n) ? '—' :
  new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR', maximumFractionDigits: 2 }).format(n);

// Indicators are null whenever they couldn't be computed from real stored history —
// formatting a null through Intl would print a confident "₹0.00" that isn't a measurement.
const fmtOr = (n: number | null | undefined) => (n == null || Number.isNaN(n) ? '—' : fmt(n));
const numOr = (n: number | null | undefined, digits: number) => (n == null || Number.isNaN(n) ? '—' : n.toFixed(digits));
const pctOr = (fraction: number | null | undefined, digits = 2) =>
  fraction == null || Number.isNaN(fraction) ? '—' : `${(fraction * 100).toFixed(digits)}%`;
const fmtCrore = (n: number | null | undefined) => {
  if (n == null || Number.isNaN(n)) return '—';
  const abs = Math.abs(n);
  if (abs >= 1e12) return `₹${(n / 1e12).toFixed(2)} L Cr`;
  if (abs >= 1e7) return `₹${(n / 1e7).toFixed(2)} Cr`;
  if (abs >= 1e5) return `₹${(n / 1e5).toFixed(2)} L`;
  return fmt(n);
};

// The verdict shown here comes from the centralized RecommendationEngine (the same call
// AnalystPanel and HoldingTrendBadge make), never from the raw 4-vote technical signal —
// that's what used to let this page say BUY while every other tab said BOOK PROFIT for the
// very same stock.
const VERDICT_TONE: Record<string, string> = {
  ACCUMULATE:  'bg-bull/15 text-bull border-bull/30',
  CONTINUE:    'bg-bull/15 text-bull border-bull/30',
  BOOK_PROFIT: 'bg-neutral/15 text-neutral border-neutral/30',
  EXIT:        'bg-bear/15 text-bear border-bear/30',
  REVIEW:      'bg-neutral/15 text-neutral border-neutral/30',
  HOLD:        'bg-gray-900 text-gray-400 border-surface-border',
  AVOID:       'bg-bear/15 text-bear border-bear/30',
  REBALANCE:   'bg-neutral/15 text-neutral border-neutral/30',
  NO_ACTIONABLE_SIGNAL: 'bg-gray-900 text-gray-400 border-surface-border',
  STALE_DATA:  'bg-transparent text-amber-300 border-dashed border-amber-500/50',
};
const verdictLabel = (a: string) => NON_CALL_LABEL[a] ?? a.replace(/_/g, ' ');

const PRICE_TYPE_LABEL: Record<string, string> = {
  DELAYED_INTRADAY: 'Delayed intraday price',
  LAST_TRADED: 'Last traded (market closed)',
  UNKNOWN: 'Price (timestamp unknown)',
  STORED_CLOSE: 'Live quote unavailable — last stored daily close',
};

const RANGES = [
  { label: '1W', days: 7 },
  { label: '1M', days: 30 },
  { label: '3M', days: 90 },
  { label: '6M', days: 180 },
  { label: '1Y', days: 365 },
];

export function StockPage() {
  const { symbol } = useParams<{ symbol: string }>();
  const [quote, setQuote] = useState<QuoteDto | null>(null);
  const [tech, setTech] = useState<TechnicalAnalysis | null>(null);
  const [assessment, setAssessment] = useState<AnalystAssessment | null>(null);
  const [verdictFailed, setVerdictFailed] = useState(false);
  const [verdictAttempt, setVerdictAttempt] = useState(0);
  const [history, setHistory] = useState<PriceHistory[]>([]);
  const [news, setNews] = useState<NewsItem[]>([]);
  const [range, setRange] = useState(RANGES[1]);
  const [loading, setLoading] = useState(true);
  // Bumped when research completes: the recommendation reads stored research, so it reloads then.
  const [researched, setResearched] = useState(0);
  const research = useResearch(symbol ? { kind: 'stock', symbol } : null, () => setResearched(n => n + 1));

  useEffect(() => {
    if (!symbol) return;
    setLoading(true);
    // Settled, not all-or-nothing: a live-quote outage must not hide the stored-history analysis.
    Promise.allSettled([
      marketApi.getQuote(symbol),
      marketApi.getTechnicals(symbol),
      marketApi.getStockNews(symbol),
    ]).then(([qr, tr, nr]) => {
      setQuote(qr.status === 'fulfilled' ? qr.value.data : null);
      setTech(tr.status === 'fulfilled' ? tr.value.data : null);
      setNews(nr.status === 'fulfilled' ? nr.value.data?.content ?? [] : []);
    }).finally(() => setLoading(false));
  }, [symbol]);

  // Kept separate from the Promise.all above so a recommendation outage can't blank the
  // whole page, and so a slow engine call doesn't hold up the quote/chart render.
  useEffect(() => { setAssessment(null); setVerdictAttempt(0); }, [symbol]);

  useEffect(() => {
    if (!symbol) return;
    let alive = true;
    let retry: ReturnType<typeof setTimeout> | undefined;
    setVerdictFailed(false);
    recommendationApi.get(symbol)
      .then(r => {
        if (!alive) return;
        setAssessment(r.data);
        // History still downloading: ask again on a back-off rather than leaving "Insufficient data" up.
        if (r.data.historyPending && verdictAttempt < PENDING_RETRY_MS.length) {
          retry = setTimeout(() => { if (alive) setVerdictAttempt(n => n + 1); }, PENDING_RETRY_MS[verdictAttempt]);
        }
      })
      .catch(() => { if (alive) setVerdictFailed(true); });
    return () => { alive = false; if (retry) clearTimeout(retry); };
  }, [symbol, verdictAttempt, researched]);

  useEffect(() => {
    if (!symbol) return;
    const to = format(new Date(), 'yyyy-MM-dd');
    const from = format(subDays(new Date(), range.days), 'yyyy-MM-dd');
    marketApi.getHistory(symbol, from, to)
      .then(r => setHistory(r.data ?? []))
      .catch(() => setHistory([]));
  }, [symbol, range]);

  if (loading) return (
    <div className="space-y-4">
      {[...Array(3)].map((_, i) => (
        <div key={i} className="card animate-pulse h-32 bg-surface-hover" />
      ))}
    </div>
  );

  if (!quote && !(tech && tech.price != null)) return <div className="card text-gray-500 text-center py-16">Stock not found</div>;

  // Live quote unavailable: show the last validated daily close, labelled as such — never a
  // blank or zero price, and no day-change figures we don't have.
  const liveQuote = !!quote;
  const q: QuoteDto = quote ?? {
    symbol: tech!.symbol, name: assessment?.displayName ?? tech!.symbol, currentPrice: tech!.price!,
    previousClose: NaN, open: NaN, high: NaN, low: NaN, volume: NaN, change: NaN, changePercent: NaN,
    weekHigh52: tech!.high52w ?? NaN, weekLow52: tech!.low52w ?? NaN, marketCap: NaN, pe: NaN, sector: '',
    lastUpdated: '', priceType: 'STORED_CLOSE', marketTime: null, source: tech!.source,
  };

  const isPositive = liveQuote ? q.changePercent >= 0 : true;
  const chartColor = isPositive ? CHART.bull : CHART.bear;

  const chartData = history.map(h => ({
    date: h.date,
    close: h.close,
    label: format(new Date(h.date), 'd MMM'),
  }));

  const minClose = Math.min(...chartData.map(d => d.close)) * 0.995;
  const maxClose = Math.max(...chartData.map(d => d.close)) * 1.005;

  return (
    <div className="space-y-6">
      {/* Header */}
      <div className="card">
        <div className="flex items-start justify-between flex-wrap gap-4">
          <div>
            <h1 className="text-3xl font-bold font-mono text-ink">{q.symbol}</h1>
            <p className="text-gray-400 mt-1">{q.name}</p>
            {q.sector && (
              <span className="text-xs bg-brand/10 text-brand border border-brand/20 px-2 py-0.5 rounded-full mt-2 inline-block">
                {q.sector}
              </span>
            )}
          </div>
          <div className="text-right">
            <div className="text-4xl font-bold text-ink">{fmt(q.currentPrice)}</div>
            {q.change != null && !Number.isNaN(q.change) && q.changePercent != null && (
              <div className={`flex items-center gap-1 justify-end mt-1 ${isPositive ? 'text-bull' : 'text-bear'}`}>
                {isPositive ? <TrendingUp size={16} /> : <TrendingDown size={16} />}
                <span className="font-medium">
                  {isPositive ? '+' : ''}{fmt(q.change)} ({isPositive ? '+' : ''}{q.changePercent.toFixed(2)}%)
                </span>
              </div>
            )}
            <div className="text-2xs text-gray-600 mt-1">
              {PRICE_TYPE_LABEL[q.priceType ?? ''] ?? 'Price'}
              {q.marketTime ? ` · ${format(new Date(q.marketTime), 'd MMM yyyy, HH:mm')}` : ''}
              {!liveQuote && tech?.lastBarDate ? ` of ${tech.lastBarDate}` : ''}
              {q.source ? ` · ${q.source}` : ''}
            </div>
          </div>
        </div>

        <div className="grid grid-cols-4 gap-4 mt-6 pt-4 border-t border-surface-border">
          {[
            { label: 'Open', value: fmt(q.open) },
            { label: 'High', value: fmt(q.high) },
            { label: 'Low', value: fmt(q.low) },
            { label: 'Prev Close', value: fmt(q.previousClose) },
          ].map(i => (
            <div key={i.label}>
              <div className="stat-label">{i.label}</div>
              <div className="text-ink font-medium mt-1">{i.value}</div>
            </div>
          ))}
        </div>

        {/* 52W + Valuation Strip */}
        <div className="grid grid-cols-2 sm:grid-cols-6 gap-4 mt-4 pt-4 border-t border-surface-border">
          <div>
            <div className="stat-label">52W High</div>
            <div className="text-bull font-medium mt-1">{fmt(q.weekHigh52)}</div>
          </div>
          <div>
            <div className="stat-label">52W Low</div>
            <div className="text-bear font-medium mt-1">{fmt(q.weekLow52)}</div>
          </div>
          <div>
            <div className="stat-label">Market Cap</div>
            <div className="text-ink font-medium mt-1">{fmtCrore(q.marketCap)}</div>
          </div>
          <div>
            <div className="stat-label">P/E Ratio</div>
            <div className="text-ink font-medium mt-1">{numOr(q.pe, 1)}</div>
          </div>
          <div>
            <div className="stat-label">P/B Ratio</div>
            <div className="text-ink font-medium mt-1">{numOr(q.pb, 2)}</div>
          </div>
          <div>
            <div className="stat-label">Div Yield</div>
            <div className="text-ink font-medium mt-1">{pctOr(q.dividendYield)}</div>
          </div>
        </div>
      </div>

      {/* Fundamentals & Cash Flow */}
      {(q.pb != null || q.roe != null || q.totalRevenue != null || q.eps != null || q.debtToEquity != null || q.dividendYield != null) && (
        <div className="card">
          <div className="flex items-start justify-between gap-2 mb-4 flex-wrap">
            <div>
              <h2 className="font-semibold text-ink">Fundamentals &amp; Cash Flow</h2>
              <p className="text-2xs text-gray-600 mt-0.5">
                {q.industry ? `${q.industry} · ` : ''}
                {q.mostRecentQuarter ? `MRQ ${q.mostRecentQuarter}` : ''}
                {q.lastFiscalYearEnd ? `${q.mostRecentQuarter ? ' · ' : ''}FY ended ${q.lastFiscalYearEnd}` : ''}
                {q.financialCurrency ? ` · ${q.financialCurrency}` : ''}
              </p>
            </div>
            {q.fundamentalsUpdatedAt && (
              <span className="text-2xs text-gray-600">
                Updated {format(new Date(q.fundamentalsUpdatedAt), 'd MMM yyyy')}
              </span>
            )}
          </div>
          <div className="grid grid-cols-2 sm:grid-cols-4 lg:grid-cols-6 gap-3">
            {[
              { label: 'EPS (TTM)', value: q.eps == null ? '—' : `₹${q.eps.toFixed(2)}` },
              { label: 'ROE', value: pctOr(q.roe, 1) },
              { label: 'Gross Margin', value: pctOr(q.grossMargin, 1) },
              { label: 'Operating Margin', value: pctOr(q.operatingMargin, 1) },
              { label: 'Net Profit Margin', value: pctOr(q.profitMargin, 1) },
              { label: 'Revenue Growth', value: pctOr(q.revenueGrowth, 1) },
              { label: 'Earnings Growth', value: pctOr(q.earningsGrowth, 1) },
              { label: 'Debt / Equity', value: q.debtToEquity == null ? '—' : `${q.debtToEquity.toFixed(2)}×` },
              { label: 'Current Ratio', value: numOr(q.currentRatio, 2) },
              { label: 'Revenue (TTM)', value: fmtCrore(q.totalRevenue) },
              { label: 'EBITDA', value: fmtCrore(q.ebitda) },
              { label: 'Operating Cash Flow', value: fmtCrore(q.operatingCashflow) },
              { label: 'Free Cash Flow', value: fmtCrore(q.freeCashflow) },
              { label: 'Total Cash', value: fmtCrore(q.totalCash) },
              { label: 'Total Debt', value: fmtCrore(q.totalDebt) },
            ].map(item => (
              <div key={item.label} className="bg-surface-hover rounded-lg p-3">
                <div className="stat-label">{item.label}</div>
                <div className="text-ink font-medium font-mono text-sm mt-1">{item.value}</div>
              </div>
            ))}
          </div>
          <p className="text-2xs text-gray-600 mt-3">
            Values marked — were not published by Yahoo Finance for this ticker (never substituted with zero).
          </p>
        </div>
      )}

      {symbol && <ValuationCard symbol={symbol} />}

      {/* Price Chart */}
      <div className="card">
        <div className="row-split mb-4">
          <h2 className="font-semibold text-ink">Price History</h2>
          <div className="flex gap-1">
            {RANGES.map(r => (
              <button
                key={r.label}
                onClick={() => setRange(r)}
                className={`px-3 py-1 rounded text-xs font-medium transition-all ${
                  range.label === r.label
                    ? 'bg-brand-dark text-white'
                    : 'text-gray-500 hover:text-ink hover:bg-surface-hover'
                }`}
              >
                {r.label}
              </button>
            ))}
          </div>
        </div>

        {chartData.length > 0 ? (
          <ResponsiveContainer width="100%" height={260}>
            <AreaChart data={chartData} margin={{ top: 4, right: 8, left: 4, bottom: 4 }}>
              <defs>
                <linearGradient id="chartGrad" x1="0" y1="0" x2="0" y2="1">
                  <stop offset="5%" stopColor={chartColor} stopOpacity={0.25} />
                  <stop offset="95%" stopColor={chartColor} stopOpacity={0} />
                </linearGradient>
              </defs>
              <XAxis
                dataKey="label"
                tick={{ fill: CHART.text, fontSize: 11 }}
                axisLine={false}
                tickLine={false}
                padding={{ left: 18, right: 12 }}
                interval="preserveStartEnd"
              />
              <YAxis
                domain={[minClose, maxClose]}
                tick={{ fill: CHART.text, fontSize: 11 }}
                axisLine={false}
                tickLine={false}
                tickFormatter={v => `₹${v.toLocaleString('en-IN')}`}
                width={80}
              />
              <Tooltip
                contentStyle={tooltipStyle}
                labelStyle={{ color: CHART.muted }}
                itemStyle={{ color: CHART.ink }}
                formatter={(v) => [fmt(Number(v ?? 0)), 'Close']}
              />
              {tech?.support && <ReferenceLine y={tech.support} stroke={CHART.bull} strokeDasharray="4 4" strokeOpacity={0.7} label={{ value: 'Support', fill: CHART.bull, fontSize: 10 }} />}
              {tech?.resistance && <ReferenceLine y={tech.resistance} stroke={CHART.bear} strokeDasharray="4 4" strokeOpacity={0.7} label={{ value: 'Resistance', fill: CHART.bear, fontSize: 10 }} />}
              <Area type="monotone" dataKey="close" stroke={chartColor} strokeWidth={2} fill="url(#chartGrad)" dot={false} />
            </AreaChart>
          </ResponsiveContainer>
        ) : (
          <div className="h-48 flex items-center justify-center text-gray-600 text-sm">
            Price history not available
          </div>
        )}
      </div>

      <div className="grid grid-cols-1 lg:grid-cols-2 gap-6">
        {/* Technical Analysis */}
        {tech && (
          <div className="card">
            <div className="flex items-start justify-between gap-3 mb-6">
              <div>
                <h2 className="font-semibold text-ink">Technical Analysis</h2>
                <p className="text-2xs text-gray-600 mt-0.5">Indicator values below · verdict from the recommendation engine</p>
              </div>
              <EngineVerdict a={assessment} failed={verdictFailed}
                pending={!!assessment?.historyPending && verdictAttempt < PENDING_RETRY_MS.length}
                onRetry={() => setVerdictAttempt(n => n + 1)} />
            </div>

            {assessment?.nextActionReason && (
              <p className="text-xs text-gray-400 leading-snug mb-4 -mt-2">{assessment.nextActionReason}</p>
            )}

            <div className="grid grid-cols-2 gap-3 mb-4">
              {[
                { label: 'RSI (14)', value: numOr(tech.rsi, 1),
                  cls: tech.rsi == null ? 'text-gray-600' : tech.rsi < 30 ? 'text-bull' : tech.rsi > 70 ? 'text-bear' : 'text-ink' },
                { label: 'MACD', value: numOr(tech.macd, 2),
                  cls: tech.macd == null ? 'text-gray-600' : tech.macd > 0 ? 'text-bull' : 'text-bear' },
                { label: 'Trend', value: tech.trend?.replace(/_/g, ' ') ?? '—',
                  cls: tech.trend?.includes('UP') ? 'text-bull' : tech.trend?.includes('DOWN') ? 'text-bear' : 'text-neutral' },
                { label: 'ATR (14, ₹ per day)', value: tech.atr == null ? '—' : `${fmt(tech.atr)}${tech.atrPct != null ? ` · ${tech.atrPct.toFixed(2)}%` : ''}`, cls: tech.atr == null ? 'text-gray-600' : 'text-ink' },
              ].map(i => (
                <div key={i.label} className="bg-surface-hover rounded-lg p-3">
                  <div className="stat-label">{i.label}</div>
                  <div className={`font-semibold mt-1 ${i.cls}`}>{i.value}</div>
                </div>
              ))}
            </div>

            <div className="space-y-2 pt-2 border-t border-surface-border">
              {[
                { label: 'SMA 20 / 50 / 200', value: `${fmtOr(tech.sma20)} · ${fmtOr(tech.sma50)} · ${fmtOr(tech.sma200)}` },
                { label: 'Bollinger Bands', value: `${fmtOr(tech.bollingerLower)} – ${fmtOr(tech.bollingerUpper)}` },
                { label: 'Support / Resistance', value: `${tech.support == null ? 'no reliable level' : fmt(tech.support)} / ${tech.resistance == null ? 'no reliable level' : fmt(tech.resistance)}` },
                { label: 'Volatility (daily / annualised)', value: tech.dailyVolatilityPct == null ? '—' : `${tech.dailyVolatilityPct.toFixed(2)}% / ${tech.annualizedVolatilityPct?.toFixed(1)}%` },
              ].map(i => (
                <div key={i.label} className="flex justify-between text-sm">
                  <span className="text-gray-500">{i.label}</span>
                  <span className="text-gray-300 font-mono text-xs">{i.value}</span>
                </div>
              ))}
            </div>

            <p className="text-2xs text-gray-600 mt-3">
              Daily bars to {tech.lastBarDate ?? '—'} · {tech.source ?? 'unknown source'}
              {tech.stale ? ' · stale' : ''}{tech.seriesStatus === 'DATA_QUALITY_WARNING' ? ' · data-quality warning' : ''}
            </p>
            {tech.dataQuality === 'PARTIAL' && (
              <p className="text-2xs text-gray-600 mt-3 pt-2 border-t border-surface-border/60">
                Based on {tech.barsAvailable ?? '<200'} days of stored history — the 200-day
                average and long-term trend filter aren't available yet.
              </p>
            )}
          </div>
        )}

        {/* News for this stock */}
        <div className="card">
          <h2 className="font-semibold text-ink mb-4">Related News</h2>
          <div className="space-y-3 overflow-y-auto max-h-72">
            {news.length === 0 ? (
              <p className="text-gray-600 text-sm text-center py-8">No related news</p>
            ) : news.map(item => (
              <a
                key={item.id}
                href={item.url}
                target="_blank"
                rel="noopener noreferrer"
                className="block p-3 rounded-lg hover:bg-surface-hover transition-colors group"
              >
                <div className="flex items-start gap-2">
                  <p className="text-sm text-gray-300 group-hover:text-ink line-clamp-2 flex-1">{item.title}</p>
                  <ExternalLink size={16} className="text-gray-600 shrink-0 mt-0.5" />
                </div>
                <div className="flex gap-2 mt-1">
                  <span className="text-xs text-gray-600">{item.source}</span>
                  <span className={`text-xs px-1.5 py-0.5 rounded ${
                    item.sentiment === 'POSITIVE' ? 'badge-bull' :
                    item.sentiment === 'NEGATIVE' ? 'badge-bear' : 'badge-neutral'
                  }`}>{item.sentiment}</span>
                </div>
              </a>
            ))}
          </div>
        </div>
      </div>

      <ResearchPanel state={research} />

      <AnalysisDetails symbol={symbol!} tech={tech} assessment={assessment} research={research.result} />

      {/* AI Analysis */}
      <AiCopilot />
    </div>
  );
}

// The headline verdict for this page. Sourced from /api/recommendation/{symbol} so it is
// literally the same value AI Advisor, the Analyst panel and the holdings badge display.
// When the engine says it doesn't have enough data, this shows a neutral "Insufficient data"
// chip — never a fabricated BUY/HOLD/SELL.
// A failed request and a still-downloading history are shown as such, not as "unavailable".
function EngineVerdict({ a, failed, pending, onRetry }: { a: AnalystAssessment | null; failed: boolean; pending: boolean; onRetry: () => void }) {
  if (failed) {
    return (
      <button type="button" onClick={onRetry} title="The recommendation engine didn't respond — click to try again."
        className="inline-flex items-center gap-1 text-xs text-gray-500 hover:text-gray-300 shrink-0">
        <RotateCw size={16} /> Verdict failed to load · retry
      </button>
    );
  }
  if (pending) {
    return (
      <span className="inline-flex items-center gap-1 text-xs text-gray-500 shrink-0"
        title="Price history for this symbol is still downloading; the verdict appears once it's in.">
        <Loader2 size={16} className="animate-spin" /> Loading history…
      </span>
    );
  }
  if (!a) return <span className="inline-flex items-center gap-1 text-xs text-gray-600 shrink-0"><Loader2 size={16} className="animate-spin" /> Loading verdict…</span>;

  if (isInsufficient(a)) {
    return (
      <span
        title={a.nextActionReason ?? a.risks?.join(' · ') ?? 'Not enough stored price history to analyse this symbol.'}
        className="inline-flex items-center gap-1 text-xs font-medium px-2.5 py-1 rounded-full border border-dashed border-gray-700 text-gray-500 shrink-0"
      >
        <HelpCircle size={16} /> Insufficient data
      </span>
    );
  }

  return (
    <span
      title={a.nextActionReason ?? undefined}
      className={`inline-flex items-center gap-1 text-xs font-bold px-2.5 py-1 rounded-full border shrink-0 ${
        VERDICT_TONE[a.nextAction] ?? VERDICT_TONE.NO_ACTIONABLE_SIGNAL
      }`}
    >
      {verdictLabel(a.nextAction)}
      {a.confidenceScore != null && <span className="font-normal opacity-75">· {a.confidenceScore}% historical hit rate</span>}
    </span>
  );
}
