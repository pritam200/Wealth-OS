import { useState, useEffect, useCallback } from 'react';
import { AiCopilot } from '../../components/ai/AiCopilot';
import { Search, RefreshCw, Loader2, Radar, HelpCircle } from 'lucide-react';
import { decisionApi, type ScenarioForecast, type ForecastBand } from '../../api/decision';
import { marketApi } from '../../api/market';
import { ForecastPanel } from '../../components/decision/EvidenceCentre';
import { ResearchSection } from '../../components/research/ResearchPanel';
import { PageHeader } from '../../components/shared/PageHeader';

interface StockHit { symbol: string; name: string }

const fmt = (n: number | null | undefined) => n == null ? '—' : new Intl.NumberFormat('en-IN', { maximumFractionDigits: 2 }).format(n);
const fmtPct = (n: number | null | undefined) => n == null ? '—' : `${n >= 0 ? '+' : ''}${(n * 100).toFixed(1)}%`;

const STATUS_LABEL: Record<string, string> = {
  INSUFFICIENT_HISTORY: 'Insufficient history', STALE_DATA: 'Stale data', DATA_QUALITY_WARNING: 'Data-quality warning',
};

// Index codes known up front: the /indices list loads asynchronously (and can fail), and until it
// arrives NIFTY50 would otherwise be researched as a company called NIFTY50.
const INDEX_CODES: Record<string, string> = { NIFTY50: 'Nifty 50', BANKNIFTY: 'Bank Nifty', SENSEX: 'Sensex', NIFTYMIDCAP: 'Nifty Midcap 50' };
const isIndex = (symbol: string, indices: Record<string, string>) => symbol in INDEX_CODES || symbol in indices || symbol.startsWith('^');

/** Bear → bull for one horizon on a shared scale, with the current level marked. */
function RangeBar({ b, start }: { b: ForecastBand; start: number }) {
  const lo = b.bearValue!, hi = b.bullValue!;
  const pos = hi > lo ? Math.min(100, Math.max(0, ((start - lo) / (hi - lo)) * 100)) : 50;
  return (
    <div>
      <div className="relative h-7 rounded-lg overflow-hidden flex mb-1">
        <div className="h-full bg-bear/20" style={{ width: `${pos}%` }} />
        <div className="h-full bg-bull/20" style={{ flex: 1 }} />
        <div className="absolute w-0.5 h-full bg-ink" style={{ left: `${pos}%` }} />
      </div>
      <div className="flex justify-between text-2xs font-mono">
        <span className="text-bear">{fmt(lo)} ({fmtPct(b.bear)})</span>
        <span className="text-gray-400">now {fmt(start)}</span>
        <span className="text-bull">{fmt(hi)} ({fmtPct(b.bull)})</span>
      </div>
    </div>
  );
}

export function Tab3MarketForecast() {
  const [indices, setIndices] = useState<Record<string, string>>(INDEX_CODES);
  const [symbol, setSymbol] = useState('NIFTY50');
  const [horizon, setHorizon] = useState<string | null>(null);
  const [data, setData] = useState<ScenarioForecast | null>(null);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState('');
  const [stockInput, setStockInput] = useState('');
  const [suggestions, setSuggestions] = useState<StockHit[]>([]);
  const [showSug, setShowSug] = useState(false);

  useEffect(() => { decisionApi.scenarioIndices().then(setIndices).catch(() => {}); }, []);

  useEffect(() => {
    const q = stockInput.trim();
    if (q.length < 1) { setSuggestions([]); return; }
    const t = setTimeout(() => {
      marketApi.search(q).then(r => { setSuggestions((r.data as StockHit[]).slice(0, 8)); setShowSug(true); }).catch(() => {});
    }, 250);
    return () => clearTimeout(t);
  }, [stockInput]);

  const pick = (hit: StockHit) => { setStockInput(hit.symbol); setSymbol(hit.symbol); setShowSug(false); };

  const run = useCallback(async (sym: string) => {
    setLoading(true); setError('');
    try {
      setData(await decisionApi.scenarios(sym));
    } catch {
      setError(`Couldn't build scenario ranges for ${sym}. Check the symbol (e.g. TCS, RELIANCE) and try again.`);
      setData(null);
    } finally { setLoading(false); }
  }, []);

  useEffect(() => { run(symbol); }, [symbol, run]);

  const submitStock = () => {
    const s = stockInput.trim().toUpperCase();
    if (s) setSymbol(s);
  };

  const available = data?.horizons.filter(b => b.status === 'AVAILABLE' && b.bearValue != null && b.bullValue != null) ?? [];
  const selected = available.find(b => b.horizon === horizon) ?? available[0];
  const displayName = indices[symbol] ?? INDEX_CODES[symbol] ?? symbol;

  return (
    <div className="space-y-4">
      <PageHeader art="markets" Icon={Radar} title="Market Forecast"
        subtitle="Scenario ranges — volatility bands up to 6 months, past-window distributions from 12 months — with their track record" />

      <div className="card space-y-3">
        <div>
          <div className="stat-label text-2xs mb-1.5">Index</div>
          <div className="flex flex-wrap gap-1.5">
            {Object.entries(indices).map(([code, name]) => (
              <button key={code} onClick={() => setSymbol(code)}
                className={`text-xs px-3 py-1.5 rounded-lg border transition-colors ${
                  symbol === code ? 'bg-brand/15 border-brand/50 text-brand' : 'border-surface-border text-gray-400 hover:text-ink'
                }`}>
                {name}
              </button>
            ))}
          </div>
        </div>

        <div className="flex-1 min-w-[200px]">
          <div className="stat-label text-2xs mb-1.5">Or a single stock</div>
          <div className="flex gap-2">
            <div className="relative flex-1">
              <Search size={16} className="absolute left-2.5 top-1/2 -translate-y-1/2 text-gray-600" />
              <input value={stockInput} onChange={e => setStockInput(e.target.value)}
                onFocus={() => suggestions.length && setShowSug(true)}
                onBlur={() => setTimeout(() => setShowSug(false), 150)}
                onKeyDown={e => e.key === 'Enter' && submitStock()}
                placeholder="e.g. TCS, RELIANCE, HDFCBANK"
                className="input-field text-xs pl-8 w-full uppercase" />
              {showSug && suggestions.length > 0 && (
                <div className="absolute z-20 left-0 right-0 mt-1 bg-surface-card border border-surface-border rounded-lg shadow-xl max-h-56 overflow-y-auto">
                  {suggestions.map(s => (
                    <button key={s.symbol} onMouseDown={() => pick(s)}
                      className="w-full text-left px-3 py-1.5 hover:bg-surface-hover row-split">
                      <span className="text-ink text-xs font-mono font-medium">{s.symbol}</span>
                      <span className="text-2xs text-gray-500 truncate max-w-[160px] ml-2">{s.name}</span>
                    </button>
                  ))}
                </div>
              )}
            </div>
            <button onClick={submitStock} className="btn-primary text-xs px-4">Show ranges</button>
          </div>
        </div>
      </div>

      {loading ? (
        <div className="card h-40 flex items-center justify-center text-gray-500"><Loader2 className="animate-spin mr-2" size={16} /> Analysing price history…</div>
      ) : error ? (
        <div className="card text-center py-8 text-bear text-sm">{error}</div>
      ) : data ? (
        <div className="card space-y-3">
          <div className="flex flex-wrap items-start justify-between gap-3">
            <div>
              <div className="text-ink font-semibold text-lg">{displayName}</div>
              {data.startValue != null && (
                <div className="text-2xs text-gray-500">
                  Last close <span className="font-mono text-ink text-sm">{fmt(data.startValue)}</span>{data.asOf ? ` on ${data.asOf}` : ''}
                </div>
              )}
              {data.status !== 'AVAILABLE' && (
                <span className="inline-flex items-center gap-1 mt-1 text-2xs px-2 py-0.5 rounded-full border border-dashed border-gray-700 text-gray-500">
                  <HelpCircle size={16} /> {STATUS_LABEL[data.status] ?? data.status}
                </span>
              )}
            </div>
            <button aria-label="Refresh" onClick={() => run(symbol)} className="btn-icon"><RefreshCw size={20} /></button>
          </div>

          {selected && data.startValue != null && (
            <div className="space-y-2">
              <div className="flex flex-wrap gap-1">
                {available.map(b => (
                  <button key={b.horizon} onClick={() => setHorizon(b.horizon)}
                    className={`text-xs px-3 py-1 rounded-lg border ${
                      b.horizon === selected.horizon ? 'bg-brand/15 border-brand/50 text-brand' : 'border-surface-border text-gray-400 hover:text-ink'
                    }`}>{b.horizon}</button>
                ))}
              </div>
              <div className="text-2xs text-gray-500">
                {selected.horizon}: 10th to 90th percentile {selected.method === 'VOLATILITY' ? 'of the volatility band' : 'of past windows of this length'}
              </div>
              <RangeBar b={selected} start={data.startValue} />
            </div>
          )}

          <ForecastPanel f={data} />
          {data.status !== 'AVAILABLE' && !data.horizons.length && (
            <p className="text-2xs text-gray-600">No range is shown: a band built from missing or out-of-date prices would look like a real estimate.</p>
          )}
          <p className="text-2xs text-gray-600">A statistical range, not a prediction and not investment advice. This app never places real trades.</p>
        </div>
      ) : null}

      <ResearchSection key={symbol} title={isIndex(symbol, indices) ? `AI market research — ${displayName}` : `AI research — ${symbol}`}
        subject={isIndex(symbol, indices) ? { kind: 'market', symbol } : { kind: 'stock', symbol }} />

      <AiCopilot />
    </div>
  );
}
