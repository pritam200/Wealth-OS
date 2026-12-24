import { useEffect, useState } from 'react';
import { TrendingUp, TrendingDown, Minus, Sparkles, Newspaper, Gauge, Loader2, HelpCircle, RotateCw } from 'lucide-react';
import { analystApi, hitRateLabel, isInsufficient, NON_CALL_LABEL, PENDING_RETRY_MS } from '../../api/analyst';
import type { AnalystAssessment } from '../../api/analyst';
import { ViewPill } from '../research/ResearchPanel';
import { HoldingTrendBadge } from '../wealth/HoldingTrendBadge';

const fmt = (n: number | null | undefined) =>
  n == null ? '—' : new Intl.NumberFormat('en-IN', { maximumFractionDigits: 0 }).format(n);
const fmtCr = (n: number | null | undefined) =>
  n == null ? '—' : n >= 1e7 ? `₹${(n / 1e7).toFixed(0)} Cr` : `₹${fmt(n)}`;

// The technical signal is evidence, so its chip stays muted; the decision badge below is the verdict.
const SIGNAL: Record<string, { cls: string; Icon: any }> = {
  BUY:  { cls: 'text-bull border-bull/30 bg-bull/5', Icon: TrendingUp },
  NO_ACTIONABLE_SIGNAL: { cls: 'text-gray-300 border-surface-border bg-surface-hover', Icon: Minus },
  NOT_RATED: { cls: 'text-gray-400 border-dashed border-gray-700 bg-transparent', Icon: HelpCircle },
  STALE_DATA: { cls: 'text-amber-300 border-dashed border-amber-500/50 bg-transparent', Icon: HelpCircle },
  SELL: { cls: 'text-bear border-bear/30 bg-bear/5', Icon: TrendingDown },
};


/** {@code reloadKey} changes when research for this stock completes, so the research note and the action gate reload. */
export function AnalystPanel({ symbol, name, reloadKey }: { symbol: string; name?: string; reloadKey?: number }) {
  const [a, setA] = useState<AnalystAssessment | null>(null);
  const [loading, setLoading] = useState(true);
  const [failed, setFailed] = useState(false);
  // Bumped by "Try again", and on a back-off while the price history is still downloading.
  const [attempt, setAttempt] = useState(0);

  useEffect(() => { setA(null); setAttempt(0); }, [symbol]);

  useEffect(() => {
    let alive = true;
    let retry: ReturnType<typeof setTimeout> | undefined;
    setLoading(true);
    setFailed(false);
    analystApi.assess(symbol, name)
      .then(r => {
        if (!alive) return;
        setA(r.data);
        if (r.data.historyPending && attempt < PENDING_RETRY_MS.length) {
          retry = setTimeout(() => { if (alive) setAttempt(n => n + 1); }, PENDING_RETRY_MS[attempt]);
        }
      })
      .catch(() => { if (alive) setFailed(true); })
      .finally(() => { if (alive) setLoading(false); });
    return () => { alive = false; if (retry) clearTimeout(retry); };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [symbol, attempt, reloadKey]);

  if (loading && !a) return <div className="card h-32 flex items-center justify-center text-gray-500"><Loader2 size={16} className="animate-spin mr-2" /> Running analysis…</div>;
  if (failed) {
    return (
      <div className="card h-32 flex flex-col items-center justify-center gap-2 text-gray-500 text-xs">
        <span>The analysis couldn't be loaded.</span>
        <button type="button" onClick={() => setAttempt(n => n + 1)} className="btn-ghost inline-flex items-center gap-1 text-xs">
          <RotateCw size={16} /> Try again
        </button>
      </div>
    );
  }
  if (!a) return null;
  if (a.historyPending && attempt < PENDING_RETRY_MS.length) {
    return <div className="card h-32 flex items-center justify-center text-gray-500 text-xs"><Loader2 size={16} className="animate-spin mr-2" /> Downloading price history for {a.displayName ?? symbol} — the analysis appears once it's in…</div>;
  }

  // The signal rule reads BUY/SELL only when validated on this stock's own history; otherwise a
  // labelled non-call. Funds carry no signal, so they fall back to the NOT_RATED rating.
  const insufficient = isInsufficient(a);
  const signal = a.technicalSignal ?? a.rating;
  const rt = (signal && SIGNAL[signal]) || SIGNAL.NO_ACTIONABLE_SIGNAL;
  const signalText = signal ? (NON_CALL_LABEL[signal] ?? `Signal ${signal}`) : 'Not rated';
  const hitRate = hitRateLabel(a);
  const RIcon = rt.Icon;
  const barColor = (s: number) => s >= 0 ? 'bg-bull-gradient' : 'bg-bear-gradient';

  return (
    <div className="card space-y-4">
      {/* Verdict header */}
      <div className="flex items-center justify-between flex-wrap gap-2">
        <div className="flex items-center gap-2.5">
          <div className="icon-badge icon-badge-brand"><Gauge size={16} /></div>
          <div>
            <h3 className="font-bold text-ink text-sm leading-tight">Technical signal</h3>
            <div className="text-2xs text-gray-500">{a.displayName} · 20-session rule, one input to the decision</div>
          </div>
        </div>
        {insufficient ? (
          <span className="inline-flex items-center gap-1 text-xs font-medium px-2.5 py-1 rounded-lg border border-dashed border-gray-700 text-gray-500">
            <HelpCircle size={16} /> Insufficient data
          </span>
        ) : (
          <div className="flex items-center gap-2">
            <span className={`inline-flex items-center gap-1 text-xs font-medium px-2.5 py-1 rounded-lg border ${rt.cls}`}>
              <RIcon size={16} /> {signalText}
            </span>
            {hitRate && <span className="text-2xs text-gray-500">{hitRate}</span>}
          </div>
        )}
      </div>

      {/* The decision comes from the decision engine, which weighs this signal alongside
          fundamentals, valuation and risk — the signal alone is never the recommendation. */}
      {!symbol.endsWith('.MF') && (
        <div className="rounded-xl p-3 border border-brand/25 bg-brand/5 flex items-center gap-2 flex-wrap">
          <span className="text-2xs uppercase tracking-wide text-gray-500">Decision</span>
          <HoldingTrendBadge symbol={symbol} name={a.displayName ?? name} />
          <span className="text-2xs text-gray-500">Fundamentals, valuation, technicals and risk combined — click for the full report.</span>
        </div>
      )}

      {/* Factor breakdown */}
      <div className="space-y-2">
        {a.factorBreakdown.map(f => (
          <div key={f.name}>
            <div className="flex justify-between text-2xs mb-0.5">
              <span className="text-gray-400">
                {f.name}
                <span className="text-gray-600"> · {f.contributesToRating ? 'rating input' : 'context only'}</span>
              </span>
              {f.score != null
                ? <span className={f.score >= 0 ? 'text-bull' : 'text-bear'}>{f.score >= 0 ? '+' : ''}{f.score}</span>
                : f.reading ? <span className="text-gray-300">{f.reading.replace(/_/g, ' ')}</span> : null}
            </div>
            {f.score != null && (
              <div className="relative h-2 bg-surface-hover rounded-full overflow-hidden">
                <div className="absolute left-1/2 top-0 h-full w-px bg-gray-600/50" />
                <div className={`absolute top-0 h-full rounded-full transition-all duration-500 ease-snap ${barColor(f.score)}`}
                  style={{ left: f.score >= 0 ? '50%' : `${50 + f.score / 2}%`, width: `${Math.abs(f.score) / 2}%` }} />
              </div>
            )}
            <div className="text-2xs text-gray-600 mt-0.5">{f.note}</div>
          </div>
        ))}
      </div>

      {/* Fundamentals */}
      <div>
        <div className="stat-label text-2xs mb-1.5">Fundamentals</div>
        <div className="grid grid-cols-2 md:grid-cols-4 gap-2">
          {[
            ['P/E', a.fundamentals.pe != null ? a.fundamentals.pe.toFixed(1) : '—'],
            ['Market cap', fmtCr(a.fundamentals.marketCap)],
            ['52w range', a.fundamentals.weekLow52 != null ? `${fmt(a.fundamentals.weekLow52)}–${fmt(a.fundamentals.weekHigh52)}` : '—'],
            ['In range', a.fundamentals.pctOf52wRange != null ? `${a.fundamentals.pctOf52wRange}%` : '—'],
            ['Sector', a.fundamentals.sector ?? '—'],
            ['Trend', a.fundamentals.trend?.replace(/_/g, ' ') ?? '—'],
            ['RSI', a.fundamentals.rsi != null ? a.fundamentals.rsi.toFixed(0) : '—'],
          ].map(([l, v]) => (
            <div key={l as string} className="rounded-lg bg-surface-hover border border-surface-border/60 p-2 transition-colors hover:border-brand/30">
              <div className="text-2xs text-gray-600">{l}</div>
              <div className="font-mono text-ink text-xs font-semibold truncate">{v}</div>
            </div>
          ))}
        </div>
      </div>

      {/* Technical levels */}
      {a.technicals && (
        <div>
          <div className="stat-label text-2xs mb-1.5">Technical levels</div>
          <div className="grid grid-cols-2 md:grid-cols-4 gap-2">
            {[
              ['Support', a.technicals.support != null ? fmt(a.technicals.support) : '—'],
              ['Resistance', a.technicals.resistance != null ? fmt(a.technicals.resistance) : '—'],
              ['SMA 50', a.technicals.sma50 != null ? fmt(a.technicals.sma50) : '—'],
              ['SMA 200', a.technicals.sma200 != null ? fmt(a.technicals.sma200) : '—'],
              ['MACD', a.technicals.macd != null ? a.technicals.macd.toFixed(2) : '—'],
              ['ATR', a.technicals.atr != null ? fmt(a.technicals.atr) : '—'],
              ['Day %', a.technicals.dayChangePercent != null ? `${a.technicals.dayChangePercent >= 0 ? '+' : ''}${a.technicals.dayChangePercent.toFixed(2)}%` : '—'],
              ['Volume', a.technicals.volume != null ? fmt(a.technicals.volume) : '—'],
            ].map(([l, v]) => (
              <div key={l as string} className="rounded-lg bg-surface-hover border border-surface-border/60 p-2 transition-colors hover:border-brand/30">
                <div className="text-2xs text-gray-600">{l}</div>
                <div className="font-mono text-ink text-xs font-semibold">{v}</div>
              </div>
            ))}
          </div>
        </div>
      )}

      {/* Positives / risks */}
      <div className="grid grid-cols-1 md:grid-cols-2 gap-3">
        <div>
          <div className="text-2xs text-bull mb-1 font-medium">Positives</div>
          <ul className="space-y-1">
            {a.positives.length ? a.positives.map((p, i) => <li key={i} className="text-2xs text-gray-400 flex gap-1.5"><TrendingUp size={16} aria-hidden className="text-bull shrink-0" />{p}</li>) : <li className="text-2xs text-gray-600">—</li>}
          </ul>
        </div>
        <div>
          <div className="text-2xs text-bear mb-1 font-medium">Risks</div>
          <ul className="space-y-1">
            {a.risks.length ? a.risks.map((p, i) => <li key={i} className="text-2xs text-gray-400 flex gap-1.5"><TrendingDown size={16} aria-hidden className="text-bear shrink-0" />{p}</li>) : <li className="text-2xs text-gray-600">—</li>}
          </ul>
        </div>
      </div>

      {/* Recent news — `news` is null on the INSUFFICIENT path */}
      {a.news && (a.news.articles?.length || a.news.total > 0) && (
        <div>
          <div className="flex items-center gap-1.5 text-2xs text-gray-500 mb-1.5">
            <Newspaper size={16} /> Recent news
            {a.news.score != null ? (
              <span>· sentiment <span className={a.news.score >= 0 ? 'text-bull' : 'text-bear'}>{a.news.score >= 0 ? '+' : ''}{a.news.score}</span>
              <span className="text-gray-600"> ({a.news.positive}+ / {a.news.negative}− of {a.news.total}{a.news.windowDays ? `, last ${a.news.windowDays} days` : ''}; {a.news.confidence?.toLowerCase() ?? 'low'} confidence; not a rating input)</span></span>
            ) : (
              <span className="text-gray-600">· sentiment unavailable (too few recent, relevant headlines)</span>
            )}
          </div>
          <div className="space-y-1">
            {a.news.articles?.length
              ? a.news.articles.map((art, i) => (
                <a key={i} href={art.url ?? '#'} target="_blank" rel="noreferrer"
                  className="block text-2xs text-gray-400 hover:text-brand leading-snug">
                  <span className="text-gray-600 mr-1">›</span>{art.title}
                  <span className="text-gray-700"> — {art.source}{art.publishedAt ? ` · ${art.publishedAt}` : ''}{art.sentiment && art.sentiment !== 'NEUTRAL' ? ` · ${art.sentiment.toLowerCase()}` : ''}</span>
                </a>
              ))
              : a.news.headlines.slice(0, 4).map((h, i) => <div key={i} className="text-2xs text-gray-500 truncate">• {h}</div>)}
          </div>
        </div>
      )}

      {/* Research view — from the one research engine (full research is on the stock page). */}
      <div className="rounded-xl border p-3" style={{ borderColor: 'rgba(5,150,105,0.30)' }}>
        <div className="flex items-center gap-2 flex-wrap">
          <div className="icon-badge icon-badge-sm icon-badge-violet"><Sparkles size={16} /></div>
          <span className="text-xs font-bold text-ink">Research view</span>
          {a.researchActionability ? <ViewPill value={a.researchActionability} /> : <span className="text-2xs text-gray-500">no research for today's data yet</span>}
        </div>
        {a.researchReason && <p className="text-2xs text-gray-400 mt-1.5">{a.researchReason}</p>}
        {a.researchAt && <p className="text-2xs text-gray-600 mt-1">Research {new Date(a.researchAt).toLocaleString('en-IN')} · <span className="font-mono">{a.researchModel}</span>. Open the stock page for the evidence and the devil's-advocate review.</p>}
      </div>

      <p className="text-2xs text-gray-700">{a.basis}</p>
    </div>
  );
}
