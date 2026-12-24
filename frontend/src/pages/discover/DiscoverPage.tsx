import { useCallback, useEffect, useMemo, useState } from 'react';
import { Compass, LineChart, PieChart, Newspaper, UserCheck, Info } from 'lucide-react';
import { PageHeader } from '../../components/shared/PageHeader';
import { Tabs } from '../../components/shared/Tabs';
import { TableScroll } from '../../components/shared/Table';
import { useCachedQuery } from '../../data/useCachedQuery';
import {
  discoverApi, FUND_BUCKETS, type FundCandidate, type LensView, type PersonalFit, type StockCandidate,
} from '../../api/discover';
import { decisionApi, HORIZONS, type Horizon } from '../../api/decision';
import { MarketContextPanel, NewsPanel } from '../../components/decision/EvidenceCentre';
import { DecisionLoader, LabelPill, RedFlags } from '../../components/discover/DiscoverParts';
import { fracPct, num, numPct, topPct } from '../../components/discover/format';
import type { TabComponentProps } from '../../navigation/types';

type View = 'stocks' | 'funds' | 'market';
type Opened = { name: string; id: string; kind: 'stock' | 'fund' } | null;

const BUY = new Set(['STRONG_BUY', 'BUY']);

function LensChips({ lenses, value, onChange, counts }: {
  lenses: LensView[]; value: string | null; onChange: (id: string | null) => void; counts: Record<string, number>;
}) {
  return (
    <div className="flex flex-wrap gap-1.5" role="group" aria-label="Investment lenses">
      <button type="button" onClick={() => onChange(null)} aria-pressed={value === null}
        className={`text-2xs px-2 py-1 rounded-full border ${value === null ? 'border-brand text-ink bg-brand/10' : 'border-surface-border text-gray-400'}`}>All</button>
      {lenses.map(l => (
        <button key={l.id} type="button" disabled={!l.available} onClick={() => onChange(l.id)} aria-pressed={value === l.id}
          title={l.available ? `${l.description}\nRule: ${l.criteria}` : `Not available: ${l.unavailableReason}`}
          className={`text-2xs px-2 py-1 rounded-full border ${!l.available ? 'border-dashed border-gray-700 text-gray-600 cursor-not-allowed'
            : value === l.id ? (l.id === 'AVOID' ? 'border-bear text-bear bg-bear/10' : 'border-brand text-ink bg-brand/10') : 'border-surface-border text-gray-400 hover:text-ink'}`}>
          {l.title}{l.available ? ` (${counts[l.id] ?? 0})` : ' — unavailable'}
        </button>
      ))}
    </div>
  );
}

function LensNote({ lens }: { lens: LensView | undefined }) {
  if (!lens) return null;
  return <p className="text-2xs text-gray-500 flex items-start gap-1"><Info size={16} className="shrink-0" aria-hidden /><span>{lens.description} <span className="text-gray-600">Rule: {lens.criteria}</span></span></p>;
}

function ForYou({ fits, nameOf, onOpen }: { fits: PersonalFit[]; nameOf: (id: string) => string; onOpen: (id: string) => void }) {
  if (fits.length === 0) return null;
  return (
    <div className="card space-y-2">
      <h3 className="section-title mb-0 flex items-center gap-2"><UserCheck size={20} aria-hidden />Best for your portfolio</h3>
      <p className="text-2xs text-gray-500">The market-wide ideas re-checked against what you already own: sector limits, existing positions and same-category duplicates. Ideas that would overload a sector are marked, not hidden.</p>
      <ul className="space-y-1.5">
        {fits.slice(0, 8).map(f => (
          <li key={f.symbolOrCode}>
            <button type="button" onClick={() => onOpen(f.symbolOrCode)} className="w-full text-left rounded border border-surface-border/50 hover:border-brand/50 px-2 py-1.5">
              <div className="flex items-center justify-between gap-2">
                <span className="text-xs text-ink">{nameOf(f.symbolOrCode)}{f.held && <span className="text-2xs text-gray-500"> · you hold this</span>}</span>
                <LabelPill rec={f.recommendation as never} />
              </div>
              {f.sectorPctNow != null && <div className="text-2xs text-gray-500">Sector weight now {numPct(f.sectorPctNow)}{f.sectorPctAfter != null && ` → ${numPct(f.sectorPctAfter)} after a 5% addition`}</div>}
              {f.notes.length > 0 && <ul className="text-2xs text-gray-400 list-disc pl-4">{f.notes.map((n, i) => <li key={i}>{n}</li>)}</ul>}
              {f.holdJustification && <div className="text-2xs text-gray-300">Why hold: {f.holdJustification}</div>}
            </button>
          </li>
        ))}
      </ul>
    </div>
  );
}

function StockView({ horizon, onOpen }: { horizon: Horizon | undefined; onOpen: (o: Opened) => void }) {
  const q = useCachedQuery(`discover:stocks:${horizon ?? 'default'}`, () => discoverApi.stocks(horizon).then(r => r.data), { staleTime: 60_000, keepPrevious: true });
  const [lens, setLens] = useState<string | null>(null);
  const [sector, setSector] = useState('');
  const [cap, setCap] = useState('');
  const [minRoe, setMinRoe] = useState('');
  const [maxDe, setMaxDe] = useState('');
  const [maxPe, setMaxPe] = useState('');
  const [minYield, setMinYield] = useState('');
  const [buyOnly, setBuyOnly] = useState(false);
  const [hideFlagged, setHideFlagged] = useState(false);
  const data = q.data;
  const scanning = data?.status.state === 'SCANNING';
  const { reload } = q;
  useEffect(() => {
    if (!scanning) return;
    const t = setInterval(() => { reload(); }, 15_000);
    return () => clearInterval(t);
  }, [scanning, reload]);

  const all = useMemo(() => data?.candidates ?? [], [data]);
  const counts = useMemo(() => Object.fromEntries((data?.lenses ?? []).map(l => [l.id, l.members.length])), [data]);
  const sectors = useMemo(() => [...new Set(all.map(c => c.sector).filter((s): s is string => !!s))].sort(), [all]);
  const rows = useMemo(() => {
    const n = (s: string) => (s.trim() === '' ? null : Number(s));
    const roe = n(minRoe), de = n(maxDe), pe = n(maxPe), yld = n(minYield);
    return all.filter(c =>
      (!lens || c.lenses.includes(lens))
      && (!sector || c.sector === sector) && (!cap || c.capBand === cap)
      && (roe == null || (c.metrics.roe != null && c.metrics.roe * 100 >= roe))
      && (de == null || (c.metrics.debtToEquity != null && c.metrics.debtToEquity <= de))
      && (pe == null || (c.metrics.pe != null && c.metrics.pe > 0 && c.metrics.pe <= pe))
      && (yld == null || (c.metrics.dividendYield != null && c.metrics.dividendYield * 100 >= yld))
      && (!buyOnly || BUY.has(c.recommendation))
      && (!hideFlagged || c.redFlags.length === 0),
    ).sort((a, b) => (b.composite ?? -9) - (a.composite ?? -9));
  }, [all, lens, sector, cap, minRoe, maxDe, maxPe, minYield, buyOnly, hideFlagged]);
  const byId = useMemo(() => new Map(all.map(c => [c.symbol, c])), [all]);

  if (q.error != null && !data) return <p className="text-xs text-bear">Could not load the stock scan (HTTP {q.error || 'network'}).</p>;
  if (!data) return <p className="text-xs text-gray-500">Loading the stock scan…</p>;
  const open = (c: StockCandidate) => onOpen({ name: `${c.symbol}${c.name ? ` — ${c.name}` : ''}`, id: c.symbol, kind: 'stock' });
  const activeLens = data.lenses.find(l => l.id === lens);

  return (
    <div className="space-y-3">
      {data.market && <div className="card"><MarketContextPanel m={data.market} /></div>}
      <div className="card space-y-1 text-2xs text-gray-400">
        <div>
          {scanning ? <span className="text-neutral">Scanning: {data.status.scanned} of {data.status.universe} stocks analysed — the list grows as it runs.</span>
            : data.status.state === 'READY' ? <>Scanned {data.status.scanned} of {data.status.universe} stocks{data.status.finishedAt && ` · finished ${new Date(data.status.finishedAt).toLocaleString('en-IN')}`}.</>
            : 'The scan has not started yet.'}
          {data.status.failed > 0 && ` ${data.status.failed} could not be fetched.`}
          {data.status.insufficient > 0 && ` ${data.status.insufficient} had too little data for a decision.`}
        </div>
        <details><summary className="cursor-pointer text-gray-500">Method and limitations</summary>
          <p className="mt-1">{data.methodology}</p>
          <ul className="list-disc pl-4">{data.limitations.map((l, i) => <li key={i}>{l}</li>)}</ul>
        </details>
      </div>

      {data.best.length > 0 ? (
        <div className="card space-y-2">
          <h3 className="section-title mb-0">Top-rated stocks right now</h3>
          <ul className="grid grid-cols-1 md:grid-cols-2 xl:grid-cols-3 gap-2">
            {data.best.slice(0, 9).map(c => (
              <li key={c.symbol}>
                <button type="button" onClick={() => open(c)} className="w-full text-left rounded-lg border border-surface-border/60 hover:border-brand/50 p-2 space-y-1">
                  <div className="flex items-center justify-between gap-2"><span className="text-xs text-ink font-semibold truncate">{c.symbol} <span className="font-normal text-gray-500">{c.name}</span></span><LabelPill rec={c.recommendation} confidence={c.confidence} /></div>
                  <div className="text-2xs text-gray-400">{c.sector ?? '—'} · {c.capBand?.toLowerCase() ?? '—'} cap · score {num(c.composite, 2)}</div>
                  <div className="text-2xs text-gray-500 line-clamp-2">{Object.values(c.lensReasons).join(' · ') || 'No lens matched strongly.'}</div>
                  <RedFlags flags={c.redFlags} compact />
                </button>
              </li>
            ))}
          </ul>
        </div>
      ) : !scanning && <div className="card text-2xs text-gray-500">No stock is currently rated buy. The engine does not force picks when the evidence isn't there.</div>}

      <ForYou fits={data.forYou} nameOf={id => byId.get(id)?.name ?? id} onOpen={id => { const c = byId.get(id); if (c) open(c); }} />

      <div className="card space-y-2">
        <h3 className="section-title mb-0">Screener</h3>
        <LensChips lenses={data.lenses} value={lens} onChange={setLens} counts={counts} />
        <LensNote lens={activeLens} />
        <div className="flex flex-wrap gap-2 text-2xs items-end">
          <label className="flex flex-col gap-0.5">Sector<select className="input-field py-0.5 text-2xs" value={sector} onChange={e => setSector(e.target.value)}><option value="">All</option>{sectors.map(s => <option key={s}>{s}</option>)}</select></label>
          <label className="flex flex-col gap-0.5">Size<select className="input-field py-0.5 text-2xs" value={cap} onChange={e => setCap(e.target.value)}><option value="">All</option><option value="LARGE">Large (≥ ₹1 lakh Cr)</option><option value="MID">Mid</option><option value="SMALL">Small</option></select></label>
          <label className="flex flex-col gap-0.5">Min ROE %<input className="input-field py-0.5 text-2xs w-20" inputMode="decimal" value={minRoe} onChange={e => setMinRoe(e.target.value)} /></label>
          <label className="flex flex-col gap-0.5">Max debt/equity<input className="input-field py-0.5 text-2xs w-20" inputMode="decimal" value={maxDe} onChange={e => setMaxDe(e.target.value)} /></label>
          <label className="flex flex-col gap-0.5">Max P/E<input className="input-field py-0.5 text-2xs w-20" inputMode="decimal" value={maxPe} onChange={e => setMaxPe(e.target.value)} /></label>
          <label className="flex flex-col gap-0.5">Min yield %<input className="input-field py-0.5 text-2xs w-20" inputMode="decimal" value={minYield} onChange={e => setMinYield(e.target.value)} /></label>
          <label className="inline-flex items-center gap-1"><input type="checkbox" checked={buyOnly} onChange={e => setBuyOnly(e.target.checked)} />Buy-rated only</label>
          <label className="inline-flex items-center gap-1"><input type="checkbox" checked={hideFlagged} onChange={e => setHideFlagged(e.target.checked)} />Hide red-flagged</label>
        </div>
        <p className="text-2xs text-gray-600">A stock with the metric missing is excluded by that filter rather than treated as zero. Debt/equity is not used for banks and NBFCs.</p>
        <TableScroll>
          <table className="w-full text-2xs text-left min-w-[900px]">
            <thead className="text-gray-500"><tr>
              <th className="font-normal py-1">Stock</th><th className="font-normal">Sector</th><th className="font-normal">Engine view</th><th className="font-normal">Score</th>
              <th className="font-normal">ROE</th><th className="font-normal">D/E</th><th className="font-normal">P/E</th><th className="font-normal">Yield</th>
              <th className="font-normal">12M</th><th className="font-normal">Trend</th><th className="font-normal">Red flags</th>
            </tr></thead>
            <tbody>
              {rows.slice(0, 200).map(c => (
                <tr key={c.symbol} onClick={() => open(c)} className="border-t border-surface-border/40 hover:bg-surface-hover/40 cursor-pointer">
                  <td className="py-1"><span className="text-ink font-semibold">{c.symbol}</span><div className="text-gray-500 truncate max-w-[180px]">{c.name}</div></td>
                  <td className="text-gray-400">{c.sector ?? '—'}<div className="text-gray-600">{c.capBand?.toLowerCase() ?? ''}</div></td>
                  <td><LabelPill rec={c.recommendation} confidence={c.confidence} /></td>
                  <td className="font-mono text-gray-300">{num(c.composite, 2)}</td>
                  <td className="font-mono">{fracPct(c.metrics.roe)}</td>
                  <td className="font-mono">{c.financial ? <span className="text-gray-600">n/a</span> : num(c.metrics.debtToEquity, 2)}</td>
                  <td className="font-mono">{c.metrics.pe != null && c.metrics.pe <= 0 ? <span className="text-bear">loss</span> : num(c.metrics.pe)}</td>
                  <td className="font-mono">{fracPct(c.metrics.dividendYield)}</td>
                  <td className={`font-mono ${c.metrics.return12M != null && c.metrics.return12M < 0 ? 'text-bear' : 'text-gray-300'}`}>{fracPct(c.metrics.return12M)}</td>
                  <td className="text-gray-400">{c.metrics.aboveSma200 == null ? '—' : c.metrics.aboveSma200 ? 'Above 200-DMA' : <span className="text-bear">Below 200-DMA</span>}</td>
                  <td><RedFlags flags={c.redFlags} compact /></td>
                </tr>
              ))}
            </tbody>
          </table>
        </TableScroll>
        <p className="text-2xs text-gray-600">{rows.length} match{rows.length === 1 ? '' : 'es'}{rows.length > 200 && ' — showing the top 200 by score'}. Click a row for the full report, evidence and news.</p>
      </div>
    </div>
  );
}

function FundView({ horizon, onOpen }: { horizon: Horizon | undefined; onOpen: (o: Opened) => void }) {
  const [bucket, setBucket] = useState('FLEXI_CAP');
  const [lens, setLens] = useState<string | null>(null);
  const [hideFlagged, setHideFlagged] = useState(false);
  const q = useCachedQuery(`discover:funds:${bucket}:${horizon ?? 'default'}`, () => discoverApi.funds(bucket, horizon).then(r => r.data), { staleTime: 60_000 });
  const data = q.data;
  const loading = data?.categories.some(c => c.loading) ?? false;
  const { reload } = q;
  useEffect(() => {
    if (!loading) return;
    const t = setInterval(() => { reload(); }, 10_000);
    return () => clearInterval(t);
  }, [loading, reload]);
  const all = useMemo(() => data?.categories.flatMap(c => c.candidates) ?? [], [data]);
  const counts = useMemo(() => {
    const m: Record<string, number> = {};
    for (const c of all) for (const l of c.lenses) m[l] = (m[l] ?? 0) + 1;
    return m;
  }, [all]);
  const byId = useMemo(() => new Map(all.map(c => [c.schemeCode, c])), [all]);
  const open = (c: FundCandidate) => onOpen({ name: c.name, id: c.schemeCode, kind: 'fund' });

  return (
    <div className="space-y-3">
      <div className="card space-y-2">
        <label className="text-2xs text-gray-400 inline-flex items-center gap-2">Category
          <select className="input-field py-0.5 text-2xs w-auto" value={bucket} onChange={e => { setBucket(e.target.value); setLens(null); }}>
            {FUND_BUCKETS.map(b => <option key={b.value} value={b.value}>{b.label}</option>)}
          </select>
        </label>
        <p className="text-2xs text-gray-500">Only Direct Growth plans, compared within the same AMFI category. Ranks use rolling-return consistency, downside, risk-adjusted return and category percentile — not last year's return.</p>
        {data && <details className="text-2xs text-gray-500"><summary className="cursor-pointer">Method and limitations</summary><p className="mt-1">{data.methodology}</p><ul className="list-disc pl-4">{data.limitations.map((l, i) => <li key={i}>{l}</li>)}</ul></details>}
      </div>
      {q.error != null && !data && <p className="text-xs text-bear">Could not load funds (HTTP {q.error || 'network'}).</p>}
      {!data && q.error == null && <p className="text-xs text-gray-500">Loading fund categories…</p>}
      {loading && <p className="text-2xs text-neutral">Building NAV histories for this category — first load can take a few minutes; it refreshes automatically.</p>}
      {data && (
        <>
          {data.best.length > 0 ? (
            <div className="card space-y-2">
              <h3 className="section-title mb-0">Top-rated in {FUND_BUCKETS.find(b => b.value === bucket)?.label}</h3>
              <ul className="grid grid-cols-1 md:grid-cols-2 xl:grid-cols-3 gap-2">
                {data.best.slice(0, 9).map(c => (
                  <li key={c.schemeCode}>
                    <button type="button" onClick={() => open(c)} className="w-full text-left rounded-lg border border-surface-border/60 hover:border-brand/50 p-2 space-y-1">
                      <div className="flex items-center justify-between gap-2"><span className="text-xs text-ink font-semibold line-clamp-1">{c.name}</span><LabelPill rec={c.recommendation} confidence={c.confidence} /></div>
                      <div className="text-2xs text-gray-400">{c.category}</div>
                      <div className="text-2xs text-gray-400">3Y {numPct(c.metrics.return3Y)} ({topPct(c.percentiles['3Y return'])}) · worst rolling 3Y {numPct(c.metrics.rolling3YMin)} · max fall {numPct(c.metrics.maxDrawdown3Y)}</div>
                      <RedFlags flags={c.redFlags} compact />
                    </button>
                  </li>
                ))}
              </ul>
            </div>
          ) : !loading && <div className="card text-2xs text-gray-500">No fund in this category is currently rated buy.</div>}

          <ForYou fits={data.forYou} nameOf={id => byId.get(id)?.name ?? id} onOpen={id => { const c = byId.get(id); if (c) open(c); }} />

          <div className="card space-y-2">
            <LensChips lenses={data.lenses} value={lens} onChange={setLens} counts={counts} />
            <LensNote lens={data.lenses.find(l => l.id === lens)} />
            <label className="text-2xs text-gray-400 inline-flex items-center gap-1"><input type="checkbox" checked={hideFlagged} onChange={e => setHideFlagged(e.target.checked)} />Hide red-flagged</label>
          </div>

          {data.categories.map(cat => {
            const rows = cat.candidates.filter(c => (!lens || c.lenses.includes(lens)) && (!hideFlagged || c.redFlags.length === 0));
            return (
              <div key={cat.category} className="card space-y-1.5">
                <div className="row-split"><h3 className="section-title mb-0 text-sm">{cat.category}</h3>
                  <span className="text-2xs text-gray-500">{cat.loading ? 'loading…' : `${cat.withHistory} of ${cat.universe} Direct Growth plans with enough NAV history`}</span></div>
                {rows.length === 0 ? <p className="text-2xs text-gray-500">{cat.loading ? 'Building…' : 'No fund matches.'}</p> : (
                  <TableScroll>
                    <table className="w-full text-2xs text-left min-w-[860px]">
                      <thead className="text-gray-500"><tr>
                        <th className="font-normal py-1">Fund</th><th className="font-normal">Engine view</th><th className="font-normal">Score</th>
                        <th className="font-normal">3Y CAGR</th><th className="font-normal">5Y CAGR</th><th className="font-normal">Worst rolling 3Y</th>
                        <th className="font-normal">Volatility</th><th className="font-normal">Max fall 3Y</th><th className="font-normal">Sharpe</th><th className="font-normal">Red flags</th>
                      </tr></thead>
                      <tbody>
                        {rows.slice(0, 40).map(c => (
                          <tr key={c.schemeCode} onClick={() => open(c)} className="border-t border-surface-border/40 hover:bg-surface-hover/40 cursor-pointer">
                            <td className="py-1 text-ink max-w-[260px]"><div className="line-clamp-1">{c.name}</div>{c.trackedIndex && <div className="text-gray-600">tracks {c.trackedIndex}</div>}</td>
                            <td><LabelPill rec={c.recommendation} confidence={c.confidence} /></td>
                            <td className="font-mono">{num(c.composite, 2)}</td>
                            <td className="font-mono">{numPct(c.metrics.return3Y)}<div className="text-gray-600">{topPct(c.percentiles['3Y return'])}</div></td>
                            <td className="font-mono">{numPct(c.metrics.return5Y)}<div className="text-gray-600">{topPct(c.percentiles['5Y return'])}</div></td>
                            <td className={`font-mono ${c.metrics.rolling3YMin != null && c.metrics.rolling3YMin < 0 ? 'text-bear' : ''}`}>{numPct(c.metrics.rolling3YMin)}</td>
                            <td className="font-mono">{numPct(c.metrics.volatility)}</td>
                            <td className="font-mono">{numPct(c.metrics.maxDrawdown3Y)}</td>
                            <td className="font-mono">{num(c.metrics.sharpe, 2)}</td>
                            <td><RedFlags flags={c.redFlags} compact /></td>
                          </tr>
                        ))}
                      </tbody>
                    </table>
                  </TableScroll>
                )}
              </div>
            );
          })}
        </>
      )}
    </div>
  );
}

function MarketView() {
  const q = useCachedQuery('discover:market', () => discoverApi.market().then(r => r.data), { staleTime: 5 * 60_000 });
  if (q.error != null && !q.data) return <p className="text-xs text-bear">Could not load market data (HTTP {q.error || 'network'}).</p>;
  if (!q.data) return <p className="text-xs text-gray-500">Loading market conditions and news…</p>;
  return (
    <div className="space-y-3">
      <div className="card"><h3 className="section-title">Market conditions</h3><MarketContextPanel m={q.data.market} /></div>
      <div className="card"><h3 className="section-title">Market news & exchange announcements</h3><NewsPanel news={q.data.news} /></div>
    </div>
  );
}

/** Discover Investments: market-wide ideas through explained lenses, personal fit, market context. */
export function DiscoverPage(_props: Partial<TabComponentProps>) {
  const [view, setView] = useState<View>('stocks');
  const [horizon, setHorizon] = useState<Horizon | undefined>(undefined);
  const [opened, setOpened] = useState<Opened>(null);
  const load = useCallback((h: Horizon | undefined, s: AbortSignal) => {
    if (!opened) return Promise.reject(new Error('nothing open'));
    return (opened.kind === 'stock' ? decisionApi.stock(opened.id, h ?? horizon, s) : decisionApi.fund({ schemeCode: opened.id, horizon: h ?? horizon }, s)).then(r => r.data);
  }, [opened, horizon]);

  return (
    <div className="space-y-4">
      <PageHeader art="stocks" Icon={Compass} title="Discover Investments"
        subtitle="Evidence-backed ideas across the market — every pick shows why, what could go wrong and where the data came from"
        actions={view !== 'market' && (
          <label className="text-2xs text-gray-400 inline-flex items-center gap-1.5">Horizon
            <select className="input-field py-0.5 text-2xs w-auto" value={horizon ?? ''} onChange={e => setHorizon((e.target.value || undefined) as Horizon | undefined)}>
              <option value="">Default (3–5 yrs)</option>
              {HORIZONS.map(h => <option key={h.value} value={h.value}>{h.label}</option>)}
            </select>
          </label>
        )} />
      <Tabs ariaLabel="Discover" variant="underline" value={view} onChange={setView}
        items={[{ id: 'stocks', label: 'Stocks', Icon: LineChart }, { id: 'funds', label: 'Mutual funds', Icon: PieChart }, { id: 'market', label: 'Market & news', Icon: Newspaper }]} />
      <p className="text-2xs text-gray-600">Rule-based research, not investment advice. Labels come from deterministic scoring; news can only make a label more cautious; AI text never changes a score.</p>
      {view === 'stocks' && <StockView horizon={horizon} onOpen={setOpened} />}
      {view === 'funds' && <FundView horizon={horizon} onOpen={setOpened} />}
      {view === 'market' && <MarketView />}
      {opened && <DecisionLoader name={opened.name} initialHorizon={horizon} load={load} onClose={() => setOpened(null)} />}
    </div>
  );
}
