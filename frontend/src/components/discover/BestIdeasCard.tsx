import { useCallback, useState } from 'react';
import { Compass, ArrowRight } from 'lucide-react';
import { useCachedQuery } from '../../data/useCachedQuery';
import { discoverApi, type FundCandidate, type StockCandidate } from '../../api/discover';
import { decisionApi } from '../../api/decision';
import { DecisionLoader, LabelPill, RedFlags } from './DiscoverParts';
import { fracPct, numPct, topPct } from './format';

/** Discover tab id in the navigation registry. */
export const DISCOVER_TAB_ID = 32;

/**
 * "Best to invest now" for the Stocks or Mutual Funds tab: the top engine-rated ideas (never ranked on
 * recent returns alone), each opening its full evidence report, with a link to the Discover page.
 */
export function BestIdeasCard({ kind, onNavigate }: { kind: 'stocks' | 'funds'; onNavigate?: (tabId: number) => void }) {
  const stocks = useCachedQuery(kind === 'stocks' ? 'discover:stocks:default' : null, () => discoverApi.stocks().then(r => r.data), { staleTime: 120_000 });
  const funds = useCachedQuery(kind === 'funds' ? 'discover:funds:FLEXI_CAP:default' : null, () => discoverApi.funds('FLEXI_CAP').then(r => r.data), { staleTime: 120_000 });
  const [open, setOpen] = useState<{ name: string; id: string } | null>(null);
  const loadStock = useCallback((h: Parameters<typeof decisionApi.stock>[1], s: AbortSignal) => decisionApi.stock(open!.id, h, s).then(r => r.data), [open]);
  const loadFund = useCallback((h: Parameters<typeof decisionApi.stock>[1], s: AbortSignal) => decisionApi.fund({ schemeCode: open!.id, horizon: h }, s).then(r => r.data), [open]);

  const q = kind === 'stocks' ? stocks : funds;
  const scanning = kind === 'stocks' && stocks.data?.status.state === 'SCANNING';
  const stockBest: StockCandidate[] = stocks.data?.best ?? [];
  const fundBest: FundCandidate[] = funds.data?.best ?? [];
  const empty = kind === 'stocks' ? stockBest.length === 0 : fundBest.length === 0;

  return (
    <div className="card space-y-2">
      <div className="row-split">
        <h3 className="section-title mb-0 flex items-center gap-2"><Compass size={20} aria-hidden />
          {kind === 'stocks' ? 'Best stocks to consider now' : 'Best flexi-cap funds to consider now'}
        </h3>
        {onNavigate && (
          <button type="button" onClick={() => onNavigate(DISCOVER_TAB_ID)} className="text-2xs text-brand hover:underline inline-flex items-center gap-1">
            {kind === 'stocks' ? 'All lenses & filters' : 'Every category'}<ArrowRight size={16} />
          </button>
        )}
      </div>
      <p className="text-2xs text-gray-500">
        Ranked by the same rule-based engine as every report — fundamentals, valuation, trend, risk{kind === 'funds' ? ', consistency and category rank' : ''} — never by recent returns alone.
        {kind === 'stocks' && ' Buy-rated names are re-checked against current filings and news.'} Click one for the evidence.
      </p>
      {q.error != null && <p className="text-2xs text-bear">Could not load ideas (HTTP {q.error || 'network'}).</p>}
      {q.isLoading && <p className="text-2xs text-gray-500">Loading…</p>}
      {scanning && <p className="text-2xs text-neutral">Scanning the market: {stocks.data!.status.scanned} of {stocks.data!.status.universe} stocks analysed so far — results fill in as it runs.</p>}
      {q.data && empty && !scanning && (
        <p className="text-2xs text-gray-500">No {kind === 'stocks' ? 'stock' : 'fund'} is currently rated buy by the engine. That is a valid result — it will not force a pick.</p>
      )}
      <ul className="grid grid-cols-1 md:grid-cols-2 gap-2">
        {kind === 'stocks' && stockBest.slice(0, 6).map(c => (
          <li key={c.symbol}>
            <button type="button" onClick={() => setOpen({ name: c.name ?? c.symbol, id: c.symbol })}
              className="w-full text-left rounded-lg border border-surface-border/60 hover:border-brand/50 p-2 space-y-1">
              <div className="flex items-center justify-between gap-2">
                <span className="text-xs text-ink font-semibold truncate">{c.symbol} <span className="font-normal text-gray-500">{c.name}</span></span>
                <LabelPill rec={c.recommendation} confidence={c.confidence} />
              </div>
              <div className="text-2xs text-gray-400">{c.sector ?? 'Sector n/a'} · ROE {fracPct(c.metrics.roe)} · P/E {c.metrics.pe?.toFixed(1) ?? '—'} · score {c.composite?.toFixed(2) ?? '—'}</div>
              {c.lenses.length > 0 && <div className="text-2xs text-gray-500 truncate">{Object.values(c.lensReasons)[0]}</div>}
              <RedFlags flags={c.redFlags} compact />
            </button>
          </li>
        ))}
        {kind === 'funds' && fundBest.slice(0, 6).map(c => (
          <li key={c.schemeCode}>
            <button type="button" onClick={() => setOpen({ name: c.name, id: c.schemeCode })}
              className="w-full text-left rounded-lg border border-surface-border/60 hover:border-brand/50 p-2 space-y-1">
              <div className="flex items-center justify-between gap-2">
                <span className="text-xs text-ink font-semibold line-clamp-1">{c.name}</span>
                <LabelPill rec={c.recommendation} confidence={c.confidence} />
              </div>
              <div className="text-2xs text-gray-400">3Y {numPct(c.metrics.return3Y)} ({topPct(c.percentiles['3Y return'])}) · worst rolling 3Y {numPct(c.metrics.rolling3YMin)} · Sharpe {c.metrics.sharpe ?? '—'}</div>
              <RedFlags flags={c.redFlags} compact />
            </button>
          </li>
        ))}
      </ul>
      {open && (
        <DecisionLoader name={open.name} load={kind === 'stocks' ? loadStock : loadFund} onClose={() => setOpen(null)} />
      )}
    </div>
  );
}
