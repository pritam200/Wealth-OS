import { VerificationBadge } from '../../components/portfolio/VerificationBadge';
import { useState, useEffect, useRef, Fragment } from 'react';
import {
  Shield, TrendingUp, AlertTriangle, Landmark,
  CreditCard, RefreshCw, PieChart, ArrowUpRight, ArrowDownRight,
  Coins, Briefcase, Banknote, Download,
  ChevronDown, ChevronUp, Calendar, Eye, EyeOff, X, Check, Circle,
} from 'lucide-react';
import { StatTile } from '../../components/shared/StatTile';
import { LoadFailure } from '../../components/shared/LoadFailure';
import { Amount, MaskedSentence } from '../../components/shared/Amount';
import { useMaskedText } from '../../hooks/useMasked';
import { downloadCsv } from '../../utils/csv';
import { usePrivacyStore } from '../../store/privacyStore';
import { HoldingTrendBadge } from '../../components/wealth/HoldingTrendBadge';
import { MfTrendBadge } from '../../components/wealth/MfTrendBadge';
import { RedeemedInvestments } from '../../components/wealth/RedeemedInvestments';
import { LoanSection } from '../../components/wealth/LoanSection';
import { WealthCalculator } from '../../components/wealth/WealthCalculator';
import { amfiNavApi } from '../../api/amfiNav';
import { portfolioApi, type TimeWeightedReturn } from '../../api/portfolio';
import { useCachedQuery } from '../../data/useCachedQuery';
import { Q } from '../../data/queries';
import type { PortfolioContext } from '../../api/wealth';
import type { PortfolioSummary, HoldingDto } from '../../types';
import { PieChart as RechartsPie, Pie, Cell, Tooltip, ResponsiveContainer } from 'recharts';
import { tooltipStyle, CHART, seriesColor } from '../../theme/chartTheme';
import { PageHeader } from '../../components/shared/PageHeader';
import { SectionHeader } from '../../components/shared/SectionHeader';
import { useConfirm } from '../../components/shared/useConfirm';
import { clickable } from '../../components/shared/clickable';
import { SectionNav } from '../../components/shared/SectionNav';
import { TableScroll } from '../../components/shared/Table';
import { PAGE_ANCHORS } from '../../navigation/anchors';

const fmtINR = (n: number) =>
  new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR', maximumFractionDigits: 0 }).format(n || 0);
const fmtPct = (n: number) => `${n >= 0 ? '+' : ''}${(n || 0).toFixed(2)}%`;

const RETURN_LABEL: Record<NonNullable<PortfolioSummary['returnBasis']>, string> = {
  ABSOLUTE: 'Return (under 1y, simple)', XIRR: 'Portfolio XIRR', MULTIPLE_RATES: 'XIRR (several rates fit)', UNAVAILABLE: 'Portfolio return',
};

/* ─────────────────────────────────────────────────────────────
   PORTFOLIO (stocks + MF from backend)
───────────────────────────────────────────────────────────── */
export function PortfolioSection({ onValues, showSignal = false, only }: { onValues: (inv: number, cur: number, mfCur: number) => void; showSignal?: boolean; only?: 'stocks' | 'mf' }) {
  const [sellId, setSellId] = useState<number | null>(null);
  const [sellQty, setSellQty] = useState('');
  const [sellPrice, setSellPrice] = useState('');
  const [sellDate, setSellDate] = useState(() => new Date().toLocaleDateString('en-CA'));
  const [sellError, setSellError] = useState<string | null>(null);
  // A refusal belongs to the sale it was for: opening, switching or closing a sell row starts clean.
  useEffect(() => { setSellError(null); setSellDate(new Date().toLocaleDateString('en-CA')); }, [sellId]);
  const [rebuilding, setRebuilding] = useState(false);
  const [twr, setTwr] = useState<TimeWeightedReturn | null>(null);
  useEffect(() => { portfolioApi.timeWeightedReturn(12).then(setTwr).catch(() => setTwr(null)); }, []);
  const onValuesRef = useRef(onValues);
  onValuesRef.current = onValues;

  // Every portfolio row the user owns, totalled on the server — the browser never re-adds
  // holdings, so this screen's totals are the same numbers every other screen shows. Cached, so
  // the three screens that embed this table (Wealth, Net Worth & Risk, Stocks) share one load.
  const holdingsQ = useCachedQuery<PortfolioSummary | null>('portfolio:combined-or-empty', async () => {
    const { data: list } = await portfolioApi.list();
    if (!list.length) return null;
    return (await portfolioApi.getCombinedSummary()).data;
  });
  const summary = holdingsQ.data;
  const loading = holdingsQ.isLoading;
  const failed = holdingsQ.error !== null;
  const load = holdingsQ.reload;
  useEffect(() => {
    if (loading) return;
    onValuesRef.current(summary?.totalInvested ?? 0, summary?.currentValue ?? 0, summary?.mfCurrentValue ?? 0);
  }, [summary, loading]);

  const doSell = async (holdingId: number, holdingPortfolioId: number) => {
    if (!sellQty || !sellPrice) return;
    setSellError(null);
    try {
      await portfolioApi.sellHolding(holdingPortfolioId, holdingId, Number(sellQty), Number(sellPrice), sellDate || undefined);
      setSellId(null); setSellQty(''); setSellPrice('');
      await load();
    } catch (e: any) {
      setSellError(e?.response?.data?.message ?? 'Could not record the sale.');
    }
  };

  const holdings = summary?.holdings ?? [];
  const cur = summary?.currentValue ?? 0;
  const stocks = holdings.filter(h => !h.symbol?.endsWith('.MF'));
  const mfs    = holdings.filter(h => h.symbol?.endsWith('.MF'));
  const sell = { sellId, setSellId, sellQty, setSellQty, sellPrice, setSellPrice, sellDate, setSellDate, sellError, doSell };

  const exportHoldingsCsv = () => {
    const rows = only === 'stocks' ? stocks : only === 'mf' ? mfs : holdings;
    if (!rows.length) return;
    downloadCsv(
      `portfolio-${only ?? 'all'}-${new Date().toLocaleDateString('en-CA')}.csv`,
      ['Type', 'Symbol', 'Name', 'Broker', 'Folio', 'Buy Date', 'Quantity', 'Avg Cost', 'Current Price', 'Invested', 'Current Value', 'P&L %', 'XIRR %', 'Return %', 'Return basis', 'Status'],
      rows.map(h => [
        h.symbol?.endsWith('.MF') ? 'MF' : 'STOCK',
        h.symbol, h.name, h.broker, h.folio, h.buyDate,
        h.quantity, h.averageCost, h.currentPrice, h.investedValue,
        h.currentValue, h.pnlPercent, h.xirr, h.returnPercent, h.returnBasis, h.valuationBasis,
      ])
    );
  };

  return (
    <div className="space-y-4">
      <div className="row-split">
        <div className="flex items-center gap-2">
          <Briefcase size={16} className="text-brand" />
          <h3 className="font-semibold text-ink text-sm">Investments</h3>
          {cur > 0 && <span className="text-xs text-gray-500 font-mono"><Amount value={fmtINR(cur)} /></span>}
        </div>
        <div className="flex items-center gap-1.5">
          {holdings.length > 0 && (
            <button onClick={exportHoldingsCsv} className="btn-ghost text-2xs px-2 py-1 flex items-center gap-1" title="Export holdings to CSV">
              <Download size={16} /> CSV
            </button>
          )}
          <button onClick={async () => { setRebuilding(true); try { await portfolioApi.rebuild(); await load(); } catch {} setRebuilding(false); }}
            disabled={rebuilding} className="btn-ghost text-2xs px-2 py-1 text-neutral hover:text-neutral"
            title="Recalculate all holdings from transaction history — fixes quantity/P&L mismatches">
            {rebuilding ? 'Rebuilding…' : 'Rebuild'}
          </button>
          <button aria-label="Refresh" onClick={() => load()} className="btn-icon"><RefreshCw size={20} /></button>
        </div>
      </div>
      {failed && <LoadFailure what="your portfolio holdings" onRetry={load} />}
      {!failed && summary && !only && (
        summary.returnPercent != null || summary.cagr != null || summary.sharpeRatio != null || summary.volatility != null || summary.maxDrawdown != null || summary.beta != null
      ) && (
        <>
        <div className="grid grid-cols-2 sm:grid-cols-3 lg:grid-cols-7 gap-2">
          <span title={summary.returnNote ?? undefined}>
            <StatTile label={RETURN_LABEL[summary.returnBasis ?? 'UNAVAILABLE']} value={summary.returnPercent == null ? '—' : fmtPct(summary.returnPercent)} Icon={TrendingUp} tone={summary.returnPercent != null && summary.returnPercent >= 0 ? 'bull' : 'bear'} sensitive={false} />
          </span>
          <span title={twr?.excluded.length ? `Left out of some months: ${twr.excluded.join('; ')}` : 'Modified Dietz per calendar month, chained; price return, dividends excluded'}>
            <StatTile label={twr?.annualisedPercent != null ? 'Time-weighted (1y, ann.)' : 'Time-weighted (12m)'}
              value={twr?.annualisedPercent != null ? fmtPct(twr.annualisedPercent) : twr?.cumulativePercent != null ? fmtPct(twr.cumulativePercent) : '—'}
              Icon={TrendingUp} tone="brand" sensitive={false} />
          </span>
          <StatTile label="CAGR" value={summary.cagr == null ? '—' : `${summary.cagr.toFixed(2)}%`} Icon={TrendingUp} tone="brand" sensitive={false} />
          <StatTile label="Sharpe Ratio" value={summary.sharpeRatio == null ? '—' : summary.sharpeRatio.toFixed(2)} Icon={Shield} tone="brand" sensitive={false} />
          <StatTile label="Beta vs Nifty" value={summary.beta == null ? '—' : summary.beta.toFixed(2)} Icon={Shield} tone="neutral" sensitive={false} />
          <StatTile label="Volatility (Ann.)" value={summary.volatility == null ? '—' : `${summary.volatility.toFixed(1)}%`} Icon={AlertTriangle} tone="neutral" sensitive={false} />
          <StatTile label="Max Drawdown" value={summary.maxDrawdown == null ? '—' : `−${Math.abs(summary.maxDrawdown).toFixed(1)}%`} Icon={ArrowDownRight} tone="bear" sensitive={false} />
        </div>
        <p className="text-2xs text-gray-500">
          {summary.returnNote}{summary.riskCoverage ? ` ${summary.riskCoverage}` : ''}
          {twr?.excluded.length ? ` Time-weighted return leaves out ${twr.excluded.length} holding-month${twr.excluded.length === 1 ? '' : 's'} (hover for details).` : ''}
        </p>
        </>
      )}
      {loading
        ? <div className="h-12 animate-pulse bg-surface-hover rounded" />
        : failed
          ? null
          : !holdings.length
          ? <p className="text-gray-600 text-xs text-center py-6">No holdings yet — use Bulk Import or connect Gmail to auto-import trades.</p>
          : (
            <>
              {only !== 'mf' && <HoldingsGroup title="Stocks" Icon={Briefcase} holdings={stocks} inv={summary?.stocksInvested ?? 0} cur={summary?.stocksCurrentValue ?? 0} sell={sell} reload={load} showSignal={showSignal} />}
              {only !== 'stocks' && <HoldingsGroup title="Mutual Funds" Icon={PieChart} holdings={mfs} inv={summary?.mfInvested ?? 0} cur={summary?.mfCurrentValue ?? 0} sell={sell} reload={load} showSignal={showSignal} />}
            </>
          )}
      {only !== 'stocks' && <RedeemedInvestments />}
    </div>
  );
}

/* Stocks-only holdings view with recommendation signals — used by the Stocks section's
   Holdings & Signals sub-tab. My Wealth renders the badge-free version above. */
export function StocksHoldingsSignals() {
  return (
    <div className="space-y-5">
      <PageHeader art="stocks" Icon={TrendingUp} title="Holdings &amp; Signals"
        subtitle="Every stock you hold, its live value and the rule-based signal for it" />
      <PortfolioSection onValues={() => {}} showSignal only="stocks" />
    </div>
  );
}

/* MF-only holdings view with recommendation signals — used by the Mutual Funds section. */
export function MfHoldingsSignals() {
  return <PortfolioSection onValues={() => {}} showSignal only="mf" />;
}

/** The day a price is from, and a warning when it is out of date. */
function PriceDate({ h }: { h: HoldingDto }) {
  if (!h.priceAsOf) {
    return h.valuationBasis === 'STALE'
      ? <div className="text-2xs text-neutral" title="Price date unknown — refresh prices">date unknown</div>
      : null;
  }
  const d = new Date(h.priceAsOf + 'T00:00:00').toLocaleDateString('en-IN', { day: 'numeric', month: 'short' });
  return <div className={`text-2xs ${h.valuationBasis === 'STALE' ? 'text-neutral' : 'text-gray-600'}`}
              title={h.valuationBasis === 'STALE' ? 'Out-of-date price — refresh prices' : 'Price date'}>
    {h.valuationBasis === 'STALE' ? `stale · ${d}` : d}
  </div>;
}

/* ─────────────────────────────────────────────────────────────
   NET WORTH SUMMARY
───────────────────────────────────────────────────────────── */
type SellState = {
  sellId: number | null; setSellId: (n: number | null) => void;
  sellQty: string; setSellQty: (s: string) => void;
  sellPrice: string; setSellPrice: (s: string) => void;
  sellDate: string; setSellDate: (s: string) => void;
  sellError: string | null;
  doSell: (id: number, portfolioId: number) => void;
};

// portfolioId is deliberately NOT a prop: every per-row action (edit/sell/remove) now uses
// that holding's own `portfolioId`, so a single passed-down id can't misroute an action when
// holdings are aggregated across several portfolios.
// `inv` / `cur` are the server's totals for this group — not re-added from the rows here.
function HoldingsGroup({ title, Icon, holdings, inv, cur, sell, reload, showSignal = false }:
  { title: string; Icon: any; holdings: HoldingDto[]; inv: number; cur: number; sell: SellState; reload: () => void; showSignal?: boolean }) {
  const confirm = useConfirm();
  const masked = usePrivacyStore(s => s.masked);
  const mask = (v: string | number) => (masked ? '••••••' : v);
  const [open, setOpen] = useState(true);
  const [editId, setEditId] = useState<number | null>(null);
  const [eQty, setEQty] = useState('');
  const [eAvg, setEAvg] = useState('');
  const [ePrice, setEPrice] = useState('');
  const [eInvested, setEInvested] = useState('');
  const [eBroker, setEBroker] = useState('');
  const [eFolio, setEFolio] = useState('');
  const [eBuyDate, setEBuyDate] = useState('');
  const [navFetching, setNavFetching] = useState(false);
  const [navError, setNavError] = useState('');

  const fetchLiveNav = async (fundName: string) => {
    setNavFetching(true); setNavError('');
    try {
      const { data } = await amfiNavApi.lookup(fundName);
      setEPrice(String(data.nav));
    } catch {
      setNavError('No AMFI match found — enter NAV manually');
    } finally { setNavFetching(false); }
  };
  if (!holdings.length) return null;
  const isMf = title === 'Mutual Funds';
  const brokerOptions = isMf
    ? ['HDFC', 'SBI', 'ICICI', 'Axis', 'Kotak', 'Nippon', 'Groww', 'Zerodha Coin', 'Other']
    : ['UPStox', 'MStock', 'Kotak', 'Zerodha', 'Groww', 'Angel One', 'ICICI Direct', 'HDFC Sec', 'Other'];

  const startEdit = (h: HoldingDto) => {
    setEditId(editId === h.id ? null : h.id);
    setEQty(String(h.quantity)); setEAvg(String(h.averageCost));
    setEPrice(h.currentPrice ? String(h.currentPrice) : '');
    setEInvested(''); setEBroker(h.broker || ''); setEFolio(h.folio || '');
    setEBuyDate(h.buyDate || '');
    sell.setSellId(null);
  };
  const saveEdit = async (id: number, holdingPortfolioId: number) => {
    await portfolioApi.updateHolding(holdingPortfolioId, id, {
      quantity: eQty ? Number(eQty) : undefined,
      averageCost: eAvg ? Number(eAvg) : undefined,
      currentPrice: ePrice ? Number(ePrice) : undefined,
      investedAmount: eInvested ? Number(eInvested) : undefined,
      broker: eBroker || undefined,
      folio: eFolio || undefined,
      buyDate: eBuyDate || undefined,
    });
    setEditId(null); reload();
  };

  // group holdings by broker/provider for segregated display
  const groups = new Map<string, HoldingDto[]>();
  [...holdings].sort((a, b) => b.pnlPercent - a.pnlPercent).forEach(h => {
    const key = h.broker || 'Unassigned';
    if (!groups.has(key)) groups.set(key, []);
    groups.get(key)!.push(h);
  });
  const pnl = cur - inv, pnlPct = inv > 0 ? pnl / inv * 100 : 0;
  const cols = showSignal ? 8 : 7; // symbol, qty, avg, current, value, return, [signal], actions

  return (
    <div className="card">
      <div className="row-split mb-3 cursor-pointer" {...clickable(() => setOpen(o => !o), open)}>
        <div className="flex items-center gap-2">
          <Icon size={16} className="text-brand" />
          <h3 className="font-semibold text-ink text-sm">{title}</h3>
          <span className="text-2xs bg-brand/15 text-brand px-1.5 py-0.5 rounded-full">{holdings.length}</span>
          <span className="text-xs text-gray-500 font-mono">{mask(fmtINR(cur))}</span>
        </div>
        {open ? <ChevronUp size={16} className="text-gray-500" /> : <ChevronDown size={16} className="text-gray-500" />}
      </div>
      {open && (
        <div className="space-y-3">
          <div className="grid grid-cols-2 sm:grid-cols-4 gap-2">
            <StatTile label="Invested" value={fmtINR(inv)} Icon={Landmark} tone="brand" />
            <StatTile label="Current" value={fmtINR(cur)} Icon={TrendingUp} tone="brand" />
            <StatTile label="Gain/Loss" value={fmtINR(pnl)} Icon={pnl >= 0 ? ArrowUpRight : ArrowDownRight} tone={pnl >= 0 ? 'bull' : 'bear'} sub={fmtPct(pnlPct)} />
            <StatTile label="Count" value={String(holdings.length)} Icon={Icon} tone="neutral" sensitive={false} />
          </div>
          <TableScroll>
            <table className="data-table table-stack">
              <thead><tr>
                <th className="text-left">{isMf ? 'Fund' : 'Symbol'}</th>
                <th className="text-right">{isMf ? 'Units' : 'Qty'}</th>
                <th className="text-right">Avg {isMf ? 'NAV' : 'Cost'}</th>
                <th className="text-right">Current</th>
                <th className="text-right">Value</th><th className="text-right">Return</th>
                {showSignal && <th className="text-center">Signal</th>}
                <th className="text-right"></th>
              </tr></thead>
              <tbody>{Array.from(groups.entries()).map(([bk, rows]) => (
                <Fragment key={bk}>
                {groups.size > 1 && (
                  <tr><td colSpan={cols} className="bg-surface/60 py-1 px-2 text-2xs font-medium text-brand uppercase tracking-wide">{bk} · {rows.length} · {mask(fmtINR(rows.reduce((s, x) => s + (x.currentValue || 0), 0)))}</td></tr>
                )}
                {rows.map(h => (
                <Fragment key={h.id}>
                <tr>
                  <td data-label="" className="!justify-start !text-left">
                    <div>
                    {isMf
                      ? <div className="text-ink text-xs font-medium truncate max-w-[220px]">{h.name}</div>
                      : <><div className="font-mono text-ink text-xs font-medium">{h.symbol?.replace('.NS', '')}</div><div className="text-2xs text-gray-600 truncate max-w-[140px]">{h.name}</div></>}
                    <div className="text-2xs text-gray-700">
                      {h.folio && <span>Folio {h.folio}</span>}
                      {h.folio && h.buyDate && <span> · </span>}
                      {h.buyDate && <span>Bought {h.buyDate}</span>}
                    </div>
                    <VerificationBadge h={h} />
                    </div>
                  </td>
                  <td data-label={isMf ? 'Units' : 'Qty'} className="text-right num text-gray-300 text-xs">{mask(h.quantity)}</td>
                  <td data-label={isMf ? 'Avg NAV' : 'Avg cost'} className="text-right num text-gray-400 text-xs">{mask(fmtINR(h.averageCost))}</td>
                  <td data-label="Current" className="text-right num text-ink text-xs">
                    {h.valuationBasis !== 'COST' && h.currentPrice
                      ? <>{mask(fmtINR(h.currentPrice))}<PriceDate h={h} /></>
                      : <span className="text-gray-700" title={isMf ? 'No NAV yet — valued at cost. Tap Edit to set it' : 'No price yet — valued at cost'}>—</span>}
                  </td>
                  <td data-label="Value" className="text-right num text-ink text-xs">{mask(fmtINR(h.currentValue))}</td>
                  <td data-label="Return" className="text-right num font-semibold text-xs">{h.valuationBasis === 'COST' || !h.currentPrice
                    ? <span className="text-gray-600" title="No price — valued at what was paid, so the return is unknown, not zero">at cost</span>
                    : <span className={h.pnlPercent >= 0 ? 'text-bull' : 'text-bear'}>{masked ? '••••••' : `${h.pnlPercent >= 0 ? '+' : ''}${h.pnlPercent?.toFixed(2)}%`}</span>}</td>
                  {showSignal && (
                    <td data-label="Signal" className="text-center">{isMf
                      ? <MfTrendBadge symbol={h.symbol} fundName={h.name} schemeCode={h.amfiSchemeCode} investedValue={h.investedValue ?? 0}
                          currentValue={h.currentValue ?? 0} quantity={h.quantity} xirr={h.xirr} buyDate={h.buyDate}
                          totalMfPortfolioValue={cur} />
                      : <HoldingTrendBadge symbol={h.symbol} pnlPercent={h.pnlPercent} holdingValue={h.currentValue} totalPortfolioValue={cur} />}</td>
                  )}
                  <td data-label="" className="row-actions text-right whitespace-nowrap !justify-end">
                    <button title="Correct quantity / avg cost / NAV" onClick={() => startEdit(h)}
                      className="text-2xs px-1.5 py-0.5 rounded border border-surface-border text-gray-400 hover:text-ink mr-1">Edit</button>
                    <button title="Record in your tracker — does not place a real order" onClick={() => { setEditId(null); sell.setSellId(sell.sellId === h.id ? null : h.id); sell.setSellQty(String(h.quantity)); sell.setSellPrice(String(h.currentPrice ?? h.averageCost)); }}
                      className="text-2xs px-1.5 py-0.5 rounded border border-surface-border text-gray-400 hover:text-ink mr-1">{isMf ? 'Redeem' : 'Sell'}</button>
                    <button title="Remove this holding and its transaction history — for incorrect or duplicate entries"
                      onClick={async () => {
                        if (!(await confirm({ title: `Remove "${h.name || h.symbol}"?`, description: 'Its transaction history is removed too. This cannot be undone.', confirmLabel: 'Remove' }))) return;
                        await portfolioApi.removeHolding(h.portfolioId, h.id);
                        reload();
                      }}
                      aria-label={`Remove ${h.name || h.symbol}`}
                      className="btn-icon align-middle hover:!text-bear"><X size={16} aria-hidden /></button>
                  </td>
                </tr>
                {editId === h.id && (
                  <tr key={`${h.id}-edit`}>
                    <td colSpan={cols} className="bg-surface-hover">
                      <div className="flex items-center gap-2 p-2 flex-wrap">
                        <span className="text-2xs text-gray-500">Correct —</span>
                        <label className="text-2xs text-gray-600">{isMf ? 'Units' : 'Qty'}</label>
                        <input type="number" value={eQty} onChange={e => setEQty(e.target.value)} className="input-field text-xs w-24 py-1" />
                        <label className="text-2xs text-gray-600">Avg {isMf ? 'NAV' : 'cost'}</label>
                        <input type="number" value={eAvg} onChange={e => setEAvg(e.target.value)} className="input-field text-xs w-24 py-1" />
                        <label className="text-2xs text-gray-600">{isMf ? 'Current NAV' : 'Current price'}</label>
                        <input type="number" value={ePrice} onChange={e => setEPrice(e.target.value)} placeholder={isMf ? 'latest NAV' : 'live'} className="input-field text-xs w-24 py-1" />
                        {isMf && (
                          <button type="button" onClick={() => fetchLiveNav(h.name)} disabled={navFetching}
                            title="Look up today's official NAV from AMFI (free, no manual entry)"
                            className="btn-ghost text-2xs px-2 py-1 border border-surface-border">
                            {navFetching ? 'Fetching…' : 'Fetch live NAV'}
                          </button>
                        )}
                        {isMf && navError && <span className="text-2xs text-bear">{navError}</span>}
                        <label className="text-2xs text-gray-600">{isMf ? 'Provider' : 'Broker'}</label>
                        <input list={`brk-${h.id}`} value={eBroker} onChange={e => setEBroker(e.target.value)} placeholder={isMf ? 'HDFC…' : 'UPStox…'} className="input-field text-xs w-28 py-1" />
                        <datalist id={`brk-${h.id}`}>{brokerOptions.map(b => <option key={b} value={b} />)}</datalist>
                        {isMf && <><label className="text-2xs text-gray-600">Folio</label>
                        <input value={eFolio} onChange={e => setEFolio(e.target.value)} placeholder="folio no." className="input-field text-xs w-28 py-1" />
                        <label className="text-2xs text-gray-600">Invested ₹</label>
                        <input type="number" value={eInvested} onChange={e => setEInvested(e.target.value)} placeholder="total (sets NAV cost)" className="input-field text-xs w-32 py-1" /></>}
                        <button onClick={() => saveEdit(h.id, h.portfolioId)} className="btn-primary text-xs py-1 px-3 ml-auto">Save</button>
                        <button onClick={() => setEditId(null)} className="btn-ghost text-xs py-1">Cancel</button>
                        {isMf && <span className="text-2xs text-gray-600 w-full">MFs have no live feed — set NAV (or total invested) and folio from your statement.</span>}
                      </div>
                    </td>
                  </tr>
                )}
                {sell.sellId === h.id && (
                  <tr key={`${h.id}-sell`}>
                    <td colSpan={cols} className="bg-surface-hover">
                      <div className="flex items-center gap-2 p-2 flex-wrap">
                        <span className="text-2xs text-gray-500">Record {isMf ? 'redemption' : 'sale'} —</span>
                        <input type="number" value={sell.sellQty} onChange={e => sell.setSellQty(e.target.value)} placeholder={isMf ? 'Units' : 'Qty'} className="input-field text-xs w-20 py-1" />
                        <span className="text-2xs text-gray-500">@ ₹</span>
                        <input type="number" value={sell.sellPrice} onChange={e => sell.setSellPrice(e.target.value)} placeholder="Price" className="input-field text-xs w-24 py-1" />
                        <span className="text-2xs text-gray-500">on</span>
                        <input type="date" value={sell.sellDate} max={new Date().toLocaleDateString('en-CA')} onChange={e => sell.setSellDate(e.target.value)} className="input-field text-xs w-32 py-1" />
                        {sell.sellQty && sell.sellPrice && (
                          <span className={`text-2xs font-mono ${(Number(sell.sellPrice) - h.averageCost) >= 0 ? 'text-bull' : 'text-bear'}`}>
                            PnL: {mask(fmtINR((Number(sell.sellPrice) - h.averageCost) * Number(sell.sellQty)))}
                          </span>
                        )}
                        <button onClick={() => sell.doSell(h.id, h.portfolioId)} className="btn-primary text-xs py-1 px-3 ml-auto">Record</button>
                        <button onClick={() => sell.setSellId(null)} className="btn-ghost text-xs py-1">Cancel</button>
                        {sell.sellError && <span className="text-2xs text-bear w-full">{sell.sellError}</span>}
                        <span className="text-2xs text-gray-600 w-full">Updates your tracker only — no real order is placed.</span>
                      </div>
                    </td>
                  </tr>
                )}
                </Fragment>
                ))}
                </Fragment>
              ))}</tbody>
            </table>
          </TableScroll>
        </div>
      )}
    </div>
  );
}

// `emi` is not part of the wealth summary (it's a cash-flow figure, not an asset), so it still
// comes from the tracking summary — every money total below comes from `wealth`, the one
// backend-computed source of truth, never recomputed here.
export function NetWorthBar({ wealth, emi = 0 }: { wealth: PortfolioContext | null; emi?: number }) {
  const masked = usePrivacyStore(s => s.masked);
  const toggleMasked = usePrivacyStore(s => s.toggle);
  if (!wealth || wealth.totalAssets === 0) return null;
  const { stocksValue: stockOnly, mfValue: mfCurrent, fdValue: fdVal, rdValue: rdVal,
    otherAssetsValue: otherVal, epfValue: epfVal, loansOutstanding: loanOnly,
    totalAssets: total, netWorth: net } = wealth;
  const cashVal = wealth.cashValue ?? 0;
  const cardDues = wealth.cardDues ?? 0;
  // What net worth subtracts: loans and what is owed on credit cards.
  const loans = wealth.totalLiabilities ?? loanOnly;
  const pieData  = [
    stockOnly > 0     ? { name: 'Stocks',        value: stockOnly,     fill: seriesColor(0) } : null,
    mfCurrent > 0     ? { name: 'Mutual Funds',  value: mfCurrent,     fill: seriesColor(1) } : null,
    fdVal > 0         ? { name: 'FD',            value: fdVal,         fill: seriesColor(2) } : null,
    rdVal > 0         ? { name: 'RD',            value: rdVal,         fill: seriesColor(3) } : null,
    epfVal > 0        ? { name: 'EPF',           value: epfVal,        fill: seriesColor(4) } : null,
    otherVal > 0      ? { name: 'Other',         value: otherVal,      fill: seriesColor(5) } : null,
    cashVal > 0       ? { name: 'Cash',          value: cashVal,       fill: seriesColor(6) } : null,
  ].filter(Boolean) as { name: string; value: number; fill: string }[];
  if (total === 0) return null;
  return (
    <div className="card-elevated">
      <div className="flex items-center justify-between gap-2.5 mb-4">
        <div className="flex items-center gap-2.5">
          <div className="icon-badge-brand"><Banknote size={16} /></div>
          <div>
            <h3 className="font-bold text-ink text-sm">Net Worth Summary</h3>
            <p className="text-2xs text-gray-500">Everything you own, minus what you owe</p>
          </div>
        </div>
        <button onClick={toggleMasked} title={masked ? 'Show wealth' : 'Hide wealth'}
          className={`flex items-center gap-1.5 text-2xs font-semibold px-2.5 py-1.5 rounded-lg transition-colors shrink-0 ${
            masked ? 'text-gray-400 hover:text-ink hover:bg-surface-hover' : 'text-brand-light bg-brand/10'
          }`}>
          {masked ? <Eye size={16} /> : <EyeOff size={16} />}
          {masked ? 'Show' : 'Hide'} wealth
        </button>
      </div>
      <div className="grid grid-cols-[repeat(auto-fit,minmax(min(100%,12.5rem),1fr))] gap-2.5 mb-4">
        <StatTile label="Total Assets" value={fmtINR(total)} Icon={Coins} tone="brand" />
        <StatTile label={cardDues > 0 ? 'Loans + card dues' : 'Loans'} value={fmtINR(loans)} Icon={CreditCard} tone="bear"
          sub={cardDues > 0 ? `cards ${masked ? '••••' : fmtINR(cardDues)}` : undefined} />
        <StatTile label="Net Worth" value={fmtINR(net)} Icon={TrendingUp} tone="bull" />
        <StatTile label="FD + RD + EPF + Other" value={fmtINR(fdVal + rdVal + epfVal + otherVal)} Icon={Landmark} tone="neutral" />
        <StatTile label="Monthly EMI" value={fmtINR(emi) + '/mo'} Icon={Calendar} tone="bear" />
      </div>
      {wealth.dataQuality === 'PARTIAL' && wealth.dataGaps?.length > 0 && (
        <div className="mb-3 rounded-lg border border-neutral/30 bg-neutral/5 p-2.5 space-y-1">
          <div className="text-2xs font-semibold text-neutral">These figures are incomplete</div>
          {wealth.dataGaps.map((g, i) => <p key={i} className="text-2xs text-gray-400"><MaskedSentence text={g} /></p>)}
        </div>
      )}
      {pieData.length > 1 && (
        <div className="flex flex-col sm:flex-row sm:items-center gap-4 sm:gap-8">
          <div className="w-full sm:w-[220px] shrink-0" role="img" aria-label="Asset allocation donut chart">
          <ResponsiveContainer width="100%" height={180} minWidth={0}>
            <RechartsPie>
              <Pie data={pieData} cx="50%" cy="50%" innerRadius={50} outerRadius={80} dataKey="value" nameKey="name" paddingAngle={3}>
                {pieData.map((d, i) => <Cell key={i} fill={d.fill} stroke="none" />)}
              </Pie>
              <Tooltip formatter={(v) => (masked ? '••••••' : fmtINR(Number(v ?? 0)))} contentStyle={tooltipStyle} itemStyle={{ color: CHART.ink }} />
            </RechartsPie>
          </ResponsiveContainer>
          </div>
          <div className="space-y-1.5 min-w-0 flex-1">
            {pieData.map(d => (
              <div key={d.name} className="flex items-center gap-2 text-xs">
                <div className="w-2 h-2 rounded-full shrink-0" style={{ background: d.fill }} />
                <span className="text-gray-400">{d.name}</span>
                <span className="text-ink font-mono ml-2">{masked ? '••••••' : fmtINR(d.value)}</span>
                <span className="text-gray-600">({masked ? '••••••' : ((d.value / total) * 100).toFixed(1)}%)</span>
              </div>
            ))}
          </div>
        </div>
      )}
    </div>
  );
}

/* ─────────────────────────────────────────────────────────────
   RISK SCORE CARD
───────────────────────────────────────────────────────────── */
function RiskScoreCard({ wealth }: { wealth: PortfolioContext | null }) {
  const maskText = useMaskedText();
  if (!wealth) return null;

  const { fdValue: fdVal, rdValue: rdVal, otherAssetsValue: otherVal,
    epfValue: epfVal, totalAssets, equityCurrent: stocksCurrent } = wealth;
  const loanVal = wealth.totalLiabilities ?? wealth.loansOutstanding;

  const equityPct  = wealth.equityPercent ?? 0;
  // Debt/Other split shown here separates EPF into its own slice, so it's computed from the
  // same wealth totals rather than reusing wealth.debtPercent (which folds EPF into debt).
  const debtPct    = totalAssets > 0 ? ((fdVal + rdVal) / totalAssets * 100) : 0;
  const otherPct   = totalAssets > 0 ? (otherVal / totalAssets * 100) : 0;
  const debtToEquity = stocksCurrent > 0 ? loanVal / stocksCurrent : 0;

  let riskScore = 50;
  if (equityPct > 70)  riskScore += 20;
  else if (equityPct > 50) riskScore += 10;
  else if (equityPct < 20) riskScore -= 15;
  if (debtPct > 50)    riskScore -= 10;
  if (debtToEquity > 0.5) riskScore += 15;
  riskScore = Math.max(10, Math.min(90, riskScore));

  const riskLabel = riskScore > 65 ? 'High Risk' : riskScore > 40 ? 'Moderate' : 'Conservative';
  const riskColor = riskScore > 65 ? 'text-bear' : riskScore > 40 ? 'text-neutral' : 'text-bull';
  const riskTone  = riskScore > 65 ? 'tone-bear' : riskScore > 40 ? 'tone-gold' : 'tone-bull';

  const epfPct = totalAssets > 0 ? (epfVal / totalAssets * 100) : 0;

  const allocData = [
    { name: 'Equity', value: Math.round(equityPct), color: CHART.brand },
    { name: 'Debt (FD/RD)', value: Math.round(debtPct), color: CHART.bull },
    { name: 'EPF', value: Math.round(epfPct), color: seriesColor(4) },
    { name: 'Other', value: Math.round(otherPct), color: CHART.neutral },
  ].filter(d => d.value > 0);

  const recommendations: string[] = [];
  if (equityPct > 80) recommendations.push('Heavy equity concentration — consider adding debt for stability.');
  if (debtPct > 70)   recommendations.push('Over-allocated to fixed income — equities may improve long-term returns.');
  if (loanVal > stocksCurrent * 0.5) recommendations.push('Significant debt load — prioritise loan repayment.');
  if (equityPct > 0 && debtPct === 0) recommendations.push('No fixed income — add FDs or RDs as a safety buffer.');
  if (recommendations.length === 0) recommendations.push('Portfolio looks balanced. Keep investing consistently.');

  return (
    <div className="grid grid-cols-1 lg:grid-cols-3 gap-4">
      {/* Risk Score */}
      <div className={`card card-accent ${riskTone}`}>
        <div className="flex items-center gap-2 mb-2">
          <Shield size={16} className={riskColor} />
          <h3 className="font-semibold text-ink text-sm">Risk Score</h3>
        </div>
        <div className={`text-4xl font-bold font-mono ${riskColor} mb-1`}>{riskScore}</div>
        <div className={`text-xs font-semibold ${riskColor} mb-1`}>{riskLabel}</div>
        <p className="text-2xs text-gray-600 mb-3" title="Starts at 50; +20 if equity > 70% (+10 if > 50%), −15 if equity < 20%, −10 if FD/RD > 50%, +15 if loans exceed half of stock value; clamped to 10–90.">
          Allocation heuristic, not a statistical risk measure — hover for the rule.
        </p>
        <div className="h-2 bg-surface-hover rounded-full overflow-hidden mb-4">
          <div className="h-full rounded-full" style={{ width: `${riskScore}%`, background: riskScore > 65 ? CHART.bear : riskScore > 40 ? CHART.neutral : CHART.bull }} />
        </div>
        <div className="space-y-1.5">
          <div className="flex justify-between text-2xs">
            <span className="text-gray-500">Equity exposure</span>
            <span className="text-ink font-mono">{maskText(`${equityPct.toFixed(1)}%`)}</span>
          </div>
          <div className="flex justify-between text-2xs">
            <span className="text-gray-500">Debt/Fixed</span>
            <span className="text-ink font-mono">{maskText(`${debtPct.toFixed(1)}%`)}</span>
          </div>
          <div className="flex justify-between text-2xs">
            <span className="text-gray-500">Loan burden</span>
            <span className={`font-mono ${loanVal > 0 ? 'text-bear' : 'text-gray-500'}`}>{maskText(fmtINR(loanVal))}</span>
          </div>
        </div>
      </div>

      {/* Asset Allocation Pie */}
      <div className="card">
        <div className="flex items-center gap-2 mb-3">
          <PieChart size={16} className="text-brand" />
          <h3 className="font-semibold text-ink text-sm">Asset Allocation</h3>
        </div>
        {allocData.length > 0 ? (
          <ResponsiveContainer width="100%" height={140}>
            <RechartsPie>
              <Pie data={allocData} dataKey="value" nameKey="name" cx="50%" cy="50%" outerRadius={55}>
                {allocData.map((e, i) => <Cell key={i} fill={e.color} />)}
              </Pie>
              <Tooltip formatter={(v) => maskText(`${Number(v ?? 0)}%`)} contentStyle={tooltipStyle} itemStyle={{ color: CHART.ink }} />
            </RechartsPie>
          </ResponsiveContainer>
        ) : (
          <div className="h-36 flex items-center justify-center text-gray-600 text-xs">Add assets to see allocation</div>
        )}
        <div className="flex flex-wrap gap-3 mt-1 justify-center">
          {allocData.map(d => (
            <div key={d.name} className="flex items-center gap-1.5 text-2xs">
              <span className="w-2 h-2 rounded-full shrink-0" style={{ background: d.color }} />
              <span className="text-gray-400">{d.name}</span>
              <span className="text-gray-200 font-mono">{maskText(`${d.value}%`)}</span>
            </div>
          ))}
        </div>
      </div>

      {/* Recommendations */}
      <div className="card">
        <div className="flex items-center gap-2 mb-3">
          <AlertTriangle size={16} className="text-neutral" />
          <h3 className="font-semibold text-ink text-sm">Recommendations</h3>
        </div>
        <ul className="space-y-2">
          {recommendations.map((r, i) => (
            <li key={i} className="flex gap-2 text-xs text-gray-300">
              <span className="text-brand shrink-0 mt-0.5">▸</span>
              <span>{r}</span>
            </li>
          ))}
        </ul>
        <div className="mt-4 pt-3 border-t border-surface-border/40">
          <div className="text-2xs text-gray-600 mb-2">Diversification Index</div>
          <div className="grid grid-cols-2 gap-1.5">
            {[
              { label: 'Equity', ok: equityPct > 5 && equityPct < 85 },
              { label: 'FD/RD', ok: debtPct > 5 },
              { label: 'Other', ok: otherPct > 0 },
              { label: 'No over-leverage', ok: debtToEquity < 0.5 },
            ].map(({ label, ok }) => (
              <div key={label} className={`text-2xs flex items-center gap-1 ${ok ? 'text-bull' : 'text-gray-600'}`}>
                {ok ? <Check size={16} aria-hidden /> : <Circle size={16} aria-hidden />} {label}
              </div>
            ))}
          </div>
        </div>
      </div>
    </div>
  );
}

/* ─────────────────────────────────────────────────────────────
   MAIN TAB — RISK MATRIX
───────────────────────────────────────────────────────────── */
export function Tab7RiskMatrix() {
  const wealthQ = useCachedQuery(Q.wealthSummary.key, Q.wealthSummary.fetch);
  const wealth = wealthQ.data;
  const wealthFailed = wealthQ.error !== null;
  const loadSummary = wealthQ.reload;

  const fdVal   = wealth?.fdValue ?? 0;
  const rdVal   = wealth?.rdValue ?? 0;
  const stocksCurrent = wealth?.equityCurrent ?? 0;
  const totalAssets = wealth?.totalAssets ?? 0;
  const netWorth    = wealth?.netWorth ?? 0;

  return (
    <div className="space-y-5">
      <PageHeader art="risk" Icon={Shield} title="Net Worth &amp; Risk" subtitle="Portfolio risk scoring, asset allocation and diversification analysis" />

      {/* Chart-bearing section (Risk Score gauge + Asset Allocation pie) renders first,
          ahead of plain stat tiles and tables below. */}
      <SectionNav items={PAGE_ANCHORS[7]} />
      {wealthFailed && <LoadFailure what="wealth and risk metrics" onRetry={loadSummary} />}
      <div id="risk-score" className="scroll-mt-anchor">
        <RiskScoreCard wealth={wealth} />
      </div>

      {/* Net worth summary strip */}
      {totalAssets > 0 && (
        <div id="risk-summary" className="scroll-mt-anchor grid grid-cols-2 lg:grid-cols-4 gap-3">
          <StatTile label="Total Assets" value={fmtINR(totalAssets)} Icon={Coins} tone="brand" />
          <StatTile label="Equity Value" value={fmtINR(stocksCurrent)} Icon={TrendingUp} tone="brand" />
          <StatTile label="Fixed Income" value={fmtINR(fdVal + rdVal)} Icon={Landmark} tone="bull" />
          <StatTile label="Net Worth" value={fmtINR(netWorth)} Icon={Shield} tone={netWorth >= 0 ? 'bull' : 'bear'} />
        </div>
      )}

      <div id="risk-investments" className="scroll-mt-anchor">
        <PortfolioSection onValues={() => {}} />
      </div>

      <div className="grid grid-cols-1 lg:grid-cols-2 gap-4">
        <div id="risk-liabilities" className="scroll-mt-anchor">
          <SectionHeader title="Liabilities" />
          <LoanSection onRefresh={loadSummary} />
        </div>
        <div id="risk-projections" className="scroll-mt-anchor">
          <SectionHeader title="Wealth Projections" />
          <WealthCalculator />
        </div>
      </div>
    </div>
  );
}
