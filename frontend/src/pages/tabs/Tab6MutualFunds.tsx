import { mfSymbol } from '../../utils/mfSymbol';
import { useIsPhone } from '../../hooks/useIsPhone';
import { VerificationBadge } from '../../components/portfolio/VerificationBadge';
import { useEffect, useState, useCallback, useMemo } from 'react';
import { portfolioApi } from '../../api/portfolio';
import { benchmarksApi } from '../../api/analyst';
import type { IndexBenchmarks } from '../../api/analyst';
import { amfiNavApi } from '../../api/amfiNav';
import { FundBenchmarkCard } from '../../components/mf/FundBenchmarkCard';
import type { MfPerformanceMetrics } from '../../api/amfiNav';
import { AllocationChart } from '../../components/portfolio/AllocationChart';
import { StatTile } from '../../components/shared/StatTile';
import { useMaskedText } from '../../hooks/useMasked';
import { MfTrendBadge } from '../../components/wealth/MfTrendBadge';
import { RedeemedInvestments } from '../../components/wealth/RedeemedInvestments';
import { InvestSavingsCard } from '../../components/wealth/InvestSavingsCard';
import { SipSchedulesCard } from '../../components/mf/SipSchedulesCard';
import type { PortfolioSummary, Portfolio, HoldingDto, TransactionDto } from '../../types';
import { Plus, TrendingUp, X, PieChart, Wallet, Layers, Clock, ChevronDown, ChevronUp, Calendar, ArrowUpRight, ArrowDownRight, Filter, RefreshCw, Lightbulb, BarChart3, Receipt } from 'lucide-react';
import { SchemeTermsCard } from '../../components/wealth/SchemeTermsCard';
import { format, parseISO, isAfter, startOfMonth, subDays } from 'date-fns';
import { PageHeader } from '../../components/shared/PageHeader';
import { Avatar } from '../../components/shared/Image';
import { ModalShell } from '../../components/shared/Dialog';
import { useConfirm } from '../../components/shared/useConfirm';
import { Tabs } from '../../components/shared/Tabs';
import type { TabItem } from '../../components/shared/Tabs';
import { TableScroll } from '../../components/shared/Table';
import { cx } from '../../components/shared/cx';
import type { Tone } from '../../components/shared/cx';
import { useCachedQuery } from '../../data/useCachedQuery';
import { BestIdeasCard } from '../../components/discover/BestIdeasCard';

const fmt = (n: number) =>
  new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR', maximumFractionDigits: 0 }).format(n);
const fmtPct = (n: number) => `${n >= 0 ? '+' : ''}${n?.toFixed(2)}%`;
const fmtDate = (d: string | null | undefined) => d ? format(parseISO(d), 'dd MMM yyyy') : '—';
const fmtUnits = (n: number) => n?.toFixed(3) ?? '—';
const fmtNav = (n: number) => n ? `₹${n.toFixed(2)}` : '—';

/* ── Collapsible Section Wrapper ── */
function CollapsibleSection({ id, title, icon, children, onRefresh, loading, tone = 'section', hero }: {
  id?: string; title: string; icon: React.ReactNode; children: React.ReactNode;
  onRefresh?: () => void; loading?: boolean;
  /** Hue of the header chip. */
  tone?: Tone;
  /** Render on the section gradient with frosted tiles (the page's one hero). */
  hero?: boolean;
}) {
  const [expanded, setExpanded] = useState(true);
  return (
    <div id={id} className={cx(hero ? 'card-hero' : 'card', 'scroll-mt-anchor', `tone-${tone}`)}>
      <div className="row-split">
        <button type="button" onClick={() => setExpanded(e => !e)} aria-expanded={expanded}
          className="flex items-center gap-2 min-w-0 text-left rounded-lg flex-1">
          <h3 className="section-title mb-0 flex items-center gap-2.5">
            <span className={hero ? 'inline-flex items-center justify-center w-7 h-7 rounded-lg bg-white/20' : 'icon-badge !w-7 !h-7'} aria-hidden>{icon}</span>
            {title}
          </h3>
          {expanded ? <ChevronUp size={16} aria-hidden className="text-gray-500 shrink-0" /> : <ChevronDown size={16} aria-hidden className="text-gray-500 shrink-0" />}
        </button>
        {onRefresh && (
          <button onClick={onRefresh} aria-label={`Refresh ${title}`}
            className="btn-icon p-1 hover:bg-surface-hover rounded" title="Refresh">
            <RefreshCw size={20} className={loading ? 'animate-spin text-tone-ink' : 'text-gray-500'} />
          </button>
        )}
      </div>
      {expanded && <div className="mt-4">{children}</div>}
    </div>
  );
}

function Benchmark({ label, ret, color, highlight, sensitive }: { label: string; ret: string | null; color: string; highlight?: boolean; sensitive?: boolean }) {
  const maskText = useMaskedText();
  const isNeg = ret?.startsWith('-');
  return (
    <div className={`flex items-center justify-between py-2.5 px-2.5 rounded-lg border-b border-surface-border/50 last:border-0 ${highlight ? 'bg-sec-soft ring-1 ring-sec/20 mb-1' : ''}`}>
      <div className="flex items-center gap-2">
        <div className="w-2 h-2 rounded-full shrink-0" style={{ backgroundColor: color, boxShadow: `0 0 8px ${color}` }} />
        <span className={`text-sm ${highlight ? 'text-ink font-medium' : 'text-gray-300'}`}>{label}</span>
      </div>
      <span className={`text-sm font-mono font-semibold ${ret == null ? 'text-gray-600' : isNeg ? 'text-bear' : 'text-bull'}`}>{ret == null ? 'n/a' : sensitive ? maskText(ret) : ret}</span>
    </div>
  );
}

/* ── Add MF Holding Modal ── */
function AddMFModal({ portfolioId, onClose, onAdded }: {
  portfolioId: number; onClose: () => void; onAdded: () => void;
}) {
  const [form, setForm] = useState({
    name: '', symbol: '', investedAmount: '', units: '', nav: '',
    transactionDate: format(new Date(), 'yyyy-MM-dd'), sipMonthly: '',
  });
  const [type, setType] = useState<'lumpsum' | 'sip'>('lumpsum');
  const [saving, setSaving] = useState(false);
  const [error, setError] = useState('');

  const save = async () => {
    if (!form.name) { setError('Fund name is required'); return; }
    if (type === 'lumpsum' && !form.investedAmount) { setError('Invested amount is required'); return; }
    setSaving(true); setError('');
    try {
      const nav = form.nav ? Number(form.nav) : Number(form.investedAmount);
      const qty = form.units ? Number(form.units) : Number(form.investedAmount) / nav;
      await portfolioApi.addHolding(portfolioId, {
        symbol: mfSymbol(form.symbol, form.name),
        name: form.name,
        quantity: qty,
        price: nav,
        transactionDate: form.transactionDate,
      });
      onAdded(); onClose();
    } catch (e: any) {
      setError(e?.response?.data?.message ?? 'Failed to add MF holding');
    } finally { setSaving(false); }
  };

  const totalInvested = form.units && form.nav
    ? Number(form.units) * Number(form.nav)
    : Number(form.investedAmount) || 0;

  return (
    <ModalShell onClose={onClose} ariaLabel="Add mutual fund holding" size="lg">
      <div className="flex flex-col flex-1 min-h-0 overflow-y-auto">
        <div className="row-split px-6 py-4 border-b border-surface-border">
          <div>
            <h3 className="font-semibold text-ink">Add Mutual Fund Holding</h3>
            <p className="text-2xs text-gray-600 mt-0.5">Log historical lump sum or SIP investment</p>
          </div>
          <button aria-label="Close" onClick={onClose} className="btn-icon"><X size={20} /></button>
        </div>
        <div className="p-6 space-y-4">
          {error && <p className="text-bear text-sm bg-bear/10 px-3 py-2 rounded">{error}</p>}

          {/* Type toggle */}
          <div className="flex gap-2">
            {(['lumpsum', 'sip'] as const).map(t => (
              <button key={t} onClick={() => setType(t)}
                className={`flex-1 py-2 rounded text-xs font-semibold uppercase tracking-wider transition-all ${
                  type === t ? 'bg-brand-dark text-white' : 'bg-surface-hover text-gray-500 hover:text-gray-300'
                }`}>
                {t === 'lumpsum' ? 'Lump Sum' : 'SIP / Regular'}
              </button>
            ))}
          </div>

          <div>
            <label className="stat-label block mb-1">Fund Name *</label>
            <input value={form.name} onChange={e => setForm(f => ({ ...f, name: e.target.value }))}
              placeholder="e.g. Mirae Asset Large Cap Fund - Direct Growth"
              className="input-field" />
          </div>

          <div>
            <label className="stat-label block mb-1">Fund Code / ISIN (optional)</label>
            <input value={form.symbol} onChange={e => setForm(f => ({ ...f, symbol: e.target.value }))}
              placeholder="e.g. INF209KB12X5 or MIRAE_LARGECAP" className="input-field" />
          </div>

          {type === 'lumpsum' ? (
            <>
              <div className="grid grid-cols-2 gap-3">
                <div>
                  <label className="stat-label block mb-1">Amount Invested (₹) *</label>
                  <input type="number" value={form.investedAmount} onChange={e => setForm(f => ({ ...f, investedAmount: e.target.value }))}
                    placeholder="e.g. 50000" className="input-field" />
                </div>
                <div>
                  <label className="stat-label block mb-1">NAV at Purchase (₹)</label>
                  <input type="number" value={form.nav} onChange={e => setForm(f => ({ ...f, nav: e.target.value }))}
                    placeholder="e.g. 85.23" className="input-field" />
                </div>
              </div>
              <div className="grid grid-cols-2 gap-3">
                <div>
                  <label className="stat-label block mb-1">Units Allotted</label>
                  <input type="number" value={form.units} onChange={e => setForm(f => ({ ...f, units: e.target.value }))}
                    placeholder="Auto from amount ÷ NAV" className="input-field" />
                </div>
                <div>
                  <label className="stat-label block mb-1">Purchase Date</label>
                  <input type="date" value={form.transactionDate} onChange={e => setForm(f => ({ ...f, transactionDate: e.target.value }))}
                    className="input-field" />
                </div>
              </div>
            </>
          ) : (
            <>
              <div className="grid grid-cols-2 gap-3">
                <div>
                  <label className="stat-label block mb-1">Monthly SIP Amount (₹)</label>
                  <input type="number" value={form.sipMonthly} onChange={e => setForm(f => ({ ...f, sipMonthly: e.target.value }))}
                    placeholder="e.g. 5000" className="input-field" />
                </div>
                <div>
                  <label className="stat-label block mb-1">Total Invested Till Date (₹) *</label>
                  <input type="number" value={form.investedAmount} onChange={e => setForm(f => ({ ...f, investedAmount: e.target.value }))}
                    placeholder="e.g. 120000" className="input-field" />
                </div>
              </div>
              <div className="grid grid-cols-2 gap-3">
                <div>
                  <label className="stat-label block mb-1">Current NAV (₹)</label>
                  <input type="number" value={form.nav} onChange={e => setForm(f => ({ ...f, nav: e.target.value }))}
                    placeholder="e.g. 95.40" className="input-field" />
                </div>
                <div>
                  <label className="stat-label block mb-1">Total Units Held</label>
                  <input type="number" value={form.units} onChange={e => setForm(f => ({ ...f, units: e.target.value }))}
                    placeholder="From account statement" className="input-field" />
                </div>
              </div>
            </>
          )}

          {totalInvested > 0 && (
            <div className="bg-surface-hover rounded px-3 py-2 text-sm text-gray-400">
              Total invested: <span className="text-ink font-mono">{fmt(totalInvested)}</span>
              {form.units && form.nav && (
                <span className="ml-3">Units: <span className="text-ink font-mono">{Number(form.units).toFixed(3)}</span></span>
              )}
            </div>
          )}
        </div>
        <div className="flex gap-3 px-6 pb-6">
          <button onClick={onClose} className="btn-ghost flex-1">Cancel</button>
          <button onClick={save} disabled={saving} className="btn-primary flex-1 disabled:opacity-50">
            {saving ? 'Saving…' : 'Add MF Holding'}
          </button>
        </div>
      </div>
    </ModalShell>
  );
}

/* ── Transaction History Modal ── */
function TransactionHistoryModal({ holding, portfolioId, onClose }: {
  holding: HoldingDto; portfolioId: number; onClose: () => void;
}) {
  const maskText = useMaskedText();
  const [txns, setTxns] = useState<TransactionDto[]>([]);
  const [loading, setLoading] = useState(true);
  const [filter, setFilter] = useState<'all' | 'week' | 'month' | 'year'>('all');

  useEffect(() => {
    setLoading(true);
    portfolioApi.getTransactions(portfolioId, holding.id)
      .then(r => setTxns(r.data))
      .catch(() => {})
      .finally(() => setLoading(false));
  }, [portfolioId, holding.id]);

  const now = new Date();
  const filtered = txns.filter(t => {
    if (filter === 'all') return true;
    const d = parseISO(t.transactionDate);
    if (filter === 'week') return isAfter(d, subDays(now, 7));
    if (filter === 'month') return isAfter(d, startOfMonth(now));
    return isAfter(d, new Date(now.getFullYear(), 0, 1));
  });

  const buys = filtered.filter(t => t.type === 'BUY');
  const sells = filtered.filter(t => t.type === 'SELL');
  const totalBought = buys.reduce((s, t) => s + t.totalAmount, 0);
  const totalSold = sells.reduce((s, t) => s + t.totalAmount, 0);

  return (
    <ModalShell onClose={onClose} ariaLabel="Fund transactions" size="lg">
      <div className="flex flex-col flex-1 min-h-0 overflow-y-auto">
        <div className="row-split px-6 py-4 border-b border-surface-border shrink-0">
          <div>
            <h3 className="font-semibold text-ink">{holding.name || holding.symbol?.replace('.MF', '')}</h3>
            <p className="text-2xs text-gray-500 mt-0.5">
              {holding.folio ? `Folio: ${holding.folio}` : holding.symbol}
              {holding.broker ? ` · ${holding.broker}` : ''}
            </p>
          </div>
          <button aria-label="Close" onClick={onClose} className="btn-icon"><X size={20} /></button>
        </div>

        {holding.amfiSchemeCode && (
          <div className="px-6 py-3 border-b border-surface-border shrink-0 overflow-y-auto">
            <FundBenchmarkCard schemeCode={holding.amfiSchemeCode} />
          </div>
        )}

        {/* Summary strip */}
        <div className="px-6 py-3 border-b border-surface-border grid grid-cols-4 gap-3 text-center shrink-0">
          <div>
            <div className="text-2xs text-gray-500">Transactions</div>
            <div className="text-sm font-semibold text-ink">{filtered.length}</div>
          </div>
          <div>
            <div className="text-2xs text-gray-500">Total Bought</div>
            <div className="text-sm font-semibold text-bull">{maskText(fmt(totalBought))}</div>
          </div>
          <div>
            <div className="text-2xs text-gray-500">Total Sold</div>
            <div className="text-sm font-semibold text-bear">{maskText(fmt(totalSold))}</div>
          </div>
          <div>
            <div className="text-2xs text-gray-500">Units Held</div>
            <div className="text-sm font-semibold text-ink">{fmtUnits(holding.quantity)}</div>
          </div>
        </div>

        {/* Filter tabs */}
        <div className="flex gap-1.5 px-6 py-3 border-b border-surface-border shrink-0">
          {([['all', 'All'], ['week', 'This Week'], ['month', 'This Month'], ['year', 'This Year']] as const).map(([key, label]) => (
            <button key={key} onClick={() => setFilter(key)}
              className={`px-3 py-1.5 rounded text-xs font-medium transition-all ${
                filter === key ? 'bg-brand-dark text-white' : 'bg-surface-hover text-gray-500 hover:text-gray-300'
              }`}>
              {label}
            </button>
          ))}
        </div>

        {/* Transaction list */}
        <div className="overflow-y-auto flex-1 px-6 py-3">
          {loading ? (
            <div className="space-y-3">{[0,1,2].map(i => <div key={i} className="h-14 animate-pulse bg-surface-hover rounded-lg" />)}</div>
          ) : filtered.length === 0 ? (
            <p className="text-center text-gray-600 py-8 text-sm">No transactions found for this period.</p>
          ) : (
            <div className="space-y-2">
              {filtered.map(t => (
                <div key={t.id} className="flex items-center justify-between py-3 px-3 rounded-lg bg-surface-hover/50 hover:bg-surface-hover transition-colors">
                  <div className="flex items-center gap-3">
                    <div className={`w-9 h-9 aspect-square shrink-0 rounded-lg flex items-center justify-center ${
                      t.type === 'BUY' ? 'bg-bull/15 text-bull' : 'bg-bear/15 text-bear'
                    }`}>
                      {t.type === 'BUY' ? <ArrowDownRight size={16} /> : <ArrowUpRight size={16} />}
                    </div>
                    <div>
                      <div className="flex items-center gap-2">
                        <span className={`text-xs font-semibold ${t.type === 'BUY' ? 'text-bull' : 'text-bear'}`}>
                          {t.type}
                        </span>
                        {t.notes && <span className="text-2xs text-gray-600">{t.notes}</span>}
                      </div>
                      <div className="text-2xs text-gray-500 mt-0.5">
                        {fmtDate(t.transactionDate)} · {fmtUnits(t.quantity)} units @ {fmtNav(t.price)}
                      </div>
                    </div>
                  </div>
                  <div className="text-right">
                    <div className={`text-sm font-mono font-semibold ${t.type === 'BUY' ? 'text-ink' : 'text-bear'}`}>
                      {maskText(fmt(t.totalAmount))}
                    </div>
                    {t.charges ? <div className="text-2xs text-gray-600">Charges: {fmt(t.charges)}</div> : null}
                  </div>
                </div>
              ))}
            </div>
          )}
        </div>
      </div>
    </ModalShell>
  );
}

const SIP_NOTE = /\bsip\b|systematic/i;
const OPENING_BALANCE = /imported from cas summary|opening balance/i;

/* ── Recent MF Purchases Section ── */
function RecentPurchases({ onRefresh: externalRefresh }: { onRefresh?: () => void }) {
  const maskText = useMaskedText();
  const [txns, setTxns] = useState<TransactionDto[]>([]);
  const [loading, setLoading] = useState(true);
  const [range, setRange] = useState<'7d' | 'month' | 'custom'>('7d');
  const [customDays, setCustomDays] = useState('30');

  const loadTxns = useCallback(async () => {
    setLoading(true);
    try {
      const days = range === '7d' ? 7 : range === 'month' ? 30 : Number(customDays) || 30;
      const { data } = await portfolioApi.getRecentMfTransactions(days);
      setTxns(data.filter(t => t.type === 'BUY'));
    } catch {}
    setLoading(false);
  }, [range, customDays]);

  useEffect(() => { loadTxns(); }, [loadTxns]);

  const handleRefresh = () => {
    loadTxns();
    externalRefresh?.();
  };

  // A fund is on a SIP when any of its purchases says so ("SIP instalment 240/1303"), or when it
  // was bought more than once for about the same amount — a daily or weekly SIP's lines often
  // come without the note. An opening balance from a holdings summary is not a purchase at all.
  const sipFunds = useMemo(() => {
    const byFund = new Map<string, TransactionDto[]>();
    for (const t of txns) {
      if (OPENING_BALANCE.test(t.notes ?? '')) continue;
      const k = (t.symbol || '').toUpperCase();
      byFund.set(k, [...(byFund.get(k) ?? []), t]);
    }
    const out = new Set<string>();
    for (const [k, list] of byFund) {
      if (list.some(t => SIP_NOTE.test(t.notes ?? ''))) { out.add(k); continue; }
      const amounts = list.map(t => t.totalAmount ?? 0).filter(a => a > 0);
      if (amounts.length >= 2 && Math.max(...amounts) <= Math.min(...amounts) * 1.1) out.add(k);
    }
    return out;
  }, [txns]);

  const inferType = (t: TransactionDto): string => {
    if (OPENING_BALANCE.test(t.notes ?? '')) return 'Opening balance';
    if (SIP_NOTE.test(t.notes ?? '') || sipFunds.has((t.symbol || '').toUpperCase())) return 'SIP';
    return 'Lump Sum';
  };

  const inferProvider = (t: TransactionDto): string => {
    if (t.broker) return t.broker;
    const sym = (t.symbol || '').toUpperCase();
    if (sym.includes('SBI') || sym.includes('SBIMF')) return 'SBI';
    if (sym.includes('HDFC')) return 'HDFC';
    if (sym.includes('ICICI') || sym.includes('PRUDENTIAL')) return 'ICICI';
    if (sym.includes('AXIS')) return 'Axis';
    if (sym.includes('KOTAK')) return 'Kotak';
    if (sym.includes('NIPPON')) return 'Nippon';
    if (sym.includes('TATA')) return 'Tata';
    if (sym.includes('MIRAE')) return 'Mirae';
    if (sym.includes('UTI')) return 'UTI';
    if (sym.includes('DSP')) return 'DSP';
    return '—';
  };

  return (
    <CollapsibleSection title="Recent MF Purchases" icon={<Clock size={16} className="text-brand-light" />}
      onRefresh={handleRefresh} loading={loading}>
      {/* Range tabs */}
      <div className="flex items-center gap-2 mb-4">
        {([['7d', 'Last 7 Days'], ['month', 'This Month']] as const).map(([key, label]) => (
          <button key={key} onClick={() => setRange(key)}
            className={`px-3 py-1.5 rounded text-xs font-medium transition-all ${
              range === key ? 'bg-brand-dark text-white' : 'bg-surface-hover text-gray-500 hover:text-gray-300'
            }`}>
            {label}
          </button>
        ))}
        <button onClick={() => setRange('custom')}
          className={`px-3 py-1.5 rounded text-xs font-medium transition-all flex items-center gap-1 ${
            range === 'custom' ? 'bg-brand-dark text-white' : 'bg-surface-hover text-gray-500 hover:text-gray-300'
          }`}>
          <Filter size={16} /> Custom
        </button>
        {range === 'custom' && (
          <div className="flex items-center gap-1.5">
            <input type="number" value={customDays} onChange={e => setCustomDays(e.target.value)}
              className="input-field w-16 text-xs py-1.5" min="1" max="365" />
            <span className="text-xs text-gray-500">days</span>
          </div>
        )}
      </div>

      {loading ? (
        <div className="space-y-2">{[0,1,2].map(i => <div key={i} className="h-12 animate-pulse bg-surface-hover rounded-lg" />)}</div>
      ) : txns.length === 0 ? (
        <p className="text-center text-gray-600 py-6 text-sm">No mutual fund purchases in this period.</p>
      ) : (
        <TableScroll>
          <table className="data-table">
            <thead>
              <tr>
                <th className="text-left">Fund Name</th>
                <th className="text-left">Purchase Date</th>
                <th className="text-right">Amount</th>
                <th className="text-right">Units</th>
                <th className="text-right">NAV</th>
                <th className="text-center">Type</th>
                <th className="text-center">Provider</th>
              </tr>
            </thead>
            <tbody>
              {txns.map(t => (
                <tr key={t.id}>
                  <td>
                    <div className="font-mono text-ink text-xs">{t.symbol?.replace('.MF', '')}</div>
                    <div className="text-2xs text-gray-500 truncate max-w-[180px]">{t.fundName}</div>
                  </td>
                  <td className="text-gray-300 text-xs whitespace-nowrap">
                    <Calendar size={16} className="inline mr-1 text-gray-500" />
                    {fmtDate(t.transactionDate)}
                  </td>
                  <td className="text-right num text-ink">{maskText(fmt(t.totalAmount))}</td>
                  <td className="text-right num text-gray-400">{fmtUnits(t.quantity)}</td>
                  <td className="text-right num text-gray-400">{fmtNav(t.price)}</td>
                  <td className="text-center">
                    <span className={`badge text-2xs ${inferType(t) === 'SIP' ? 'badge-brand' : inferType(t) === 'Opening balance' ? 'badge-neutral' : 'badge-gold'}`}>
                      {inferType(t)}
                    </span>
                  </td>
                  <td className="text-center text-xs text-gray-400">{inferProvider(t)}</td>
                </tr>
              ))}
            </tbody>
          </table>
          <div className="text-xs text-gray-600 mt-2 text-right">
            {txns.length} purchase{txns.length !== 1 ? 's' : ''} · Total: {maskText(fmt(txns.reduce((s, t) => s + t.totalAmount, 0)))}
          </div>
        </TableScroll>
      )}
    </CollapsibleSection>
  );
}

/* ── Main MF Tab ── */
type MfView = 'overview' | 'ideas' | 'performance' | 'activity' | 'terms';
const MF_VIEWS: readonly TabItem<MfView>[] = [
  { id: 'overview', label: 'My funds', hint: 'Value, returns and each fund', Icon: Wallet, anchorId: 'mf-overview' },
  { id: 'ideas', label: 'Ideas', hint: 'Where new money could go', Icon: Lightbulb, anchorId: 'mf-ideas' },
  { id: 'performance', label: 'Performance', hint: 'Allocation, benchmarks, risk', Icon: BarChart3, anchorId: 'mf-performance' },
  { id: 'activity', label: 'SIPs & activity', hint: 'Schedules, buys, redemptions', Icon: Calendar, anchorId: 'mf-activity' },
  { id: 'terms', label: 'Exit loads & tax', hint: 'Charges before you sell', Icon: Receipt, anchorId: 'mf-terms-view' },
];
const MF_VIEW_KEY = 'mf.view';

function initialMfView(): MfView {
  try {
    const saved = sessionStorage.getItem(MF_VIEW_KEY);
    if (MF_VIEWS.some(v => v.id === saved)) return saved as MfView;
  } catch { /* storage blocked: default view */ }
  return 'overview';
}

export function Tab6MutualFunds({ onNavigate }: { onNavigate?: (tabId: number) => void } = {}) {
  const confirm = useConfirm();
  const maskText = useMaskedText();
  const [showModal, setShowModal] = useState(false);
  const [selectedHolding, setSelectedHolding] = useState<HoldingDto | null>(null);
  const [view, setView] = useState<MfView>(initialMfView);
  const phone = useIsPhone();
  const changeView = (v: MfView) => {
    setView(v);
    try { sessionStorage.setItem(MF_VIEW_KEY, v); } catch { /* storage blocked */ }
  };

  const benchmarksQ = useCachedQuery<IndexBenchmarks>('/api/benchmarks', () => benchmarksApi.get().then(r => r.data), { staleTime: 120_000 });
  const benchmarks = benchmarksQ.data;
  const benchmarksLoading = benchmarksQ.isFetching;
  const loadBenchmarks = benchmarksQ.reload;

  // Holdings + per-fund performance as one cached load: coming back shows the table at once.
  const overviewQ = useCachedQuery('mf:overview', async () => {
    const { data: portfolios } = await portfolioApi.list();
    let p = portfolios[0];
    if (!p) p = (await portfolioApi.create('My Portfolio')).data;
    // One server-side summary across every portfolio — totals are the backend's, not re-added here.
    const { data } = await portfolioApi.getCombinedSummary();
    const codes = Array.from(new Set(
      (data.holdings ?? [])
        .filter(h => (h.symbol ?? '').endsWith('.MF') && h.amfiSchemeCode)
        .map(h => h.amfiSchemeCode as string)
    ));
    const perfByCode: Record<string, MfPerformanceMetrics> = {};
    if (codes.length > 0) {
      const entries = await Promise.all(codes.map(async code => {
        try { return [code, (await amfiNavApi.performance(code)).data] as const; } catch { return null; }
      }));
      for (const e of entries) if (e) perfByCode[e[0]] = e[1];
    }
    return { portfolio: p as Portfolio, summaries: [data] as PortfolioSummary[], perfByCode };
  });
  const summaries = overviewQ.data?.summaries ?? [];
  const portfolio = overviewQ.data?.portfolio ?? null;
  const perfByCode = overviewQ.data?.perfByCode ?? {};
  const loading = overviewQ.isLoading;
  const load = overviewQ.reload;

  const allHoldings = summaries.flatMap(s => s.holdings ?? []).filter(h => (h.symbol ?? '').endsWith('.MF'));

  const mfInvested = summaries[0]?.mfInvested ?? 0;
  const mfCurrent = summaries[0]?.mfCurrentValue ?? 0;
  const pendingProceeds = summaries[0]?.redemptionProceedsPending ?? 0;
  const combined = {
    totalInvested: mfInvested,
    currentValue: mfCurrent,
    totalPnl: mfCurrent - mfInvested,
    holdings: allHoldings.length,
  };

  // Absolute return since purchase (not annualised, not a CAGR).
  const absReturn = combined.totalInvested > 0
    ? ((combined.currentValue - combined.totalInvested) / combined.totalInvested * 100)
    : 0;

  // Build allocation from the MF-only holdings, not the portfolio-wide summaries[0].allocation
  // (which mixes in stocks). Percent is relative to the MF-only current value so it matches
  // the stat tiles/table above instead of being diluted by the rest of the portfolio.
  const mfAllocation = allHoldings
    .filter(h => (h.currentValue ?? 0) > 0)
    .map(h => ({
      label: h.name || h.symbol?.replace('.MF', '') || 'Unknown',
      value: h.currentValue ?? 0,
      percent: combined.currentValue > 0 ? ((h.currentValue ?? 0) / combined.currentValue) * 100 : 0,
    }));

  return (
    <div className="space-y-4">
      {/* Page Header */}
      <PageHeader art="funds" Icon={PieChart} title="Mutual Funds" subtitle="Holdings, recommendations, allocation and benchmark comparison"
        actions={(
          <button onClick={() => setShowModal(true)} className="btn-primary flex items-center gap-1.5 text-xs">
            <Plus size={16} /> Add MF Holding
          </button>
        )} />

      <Tabs variant="tiles" ariaLabel="Mutual fund views" items={MF_VIEWS} value={view} onChange={changeView} idPrefix="mf-view" />

      {loading ? (
        <div className="grid grid-cols-2 lg:grid-cols-4 gap-4">
          {[...Array(4)].map((_, i) => <div key={i} className="card animate-pulse h-20 bg-surface-hover" />)}
        </div>
      ) : (
        <>
          <div role="tabpanel" id="mf-view-panel" aria-labelledby={MF_VIEWS.find(v => v.id === view)?.anchorId} className="space-y-4">
          {view === 'overview' && (<>
          {/* 1. Portfolio Summary */}
          <CollapsibleSection id="mf-summary" title="Portfolio Summary" icon={<Wallet size={16} />} hero
            onRefresh={load} loading={loading}>
            <div className={pendingProceeds > 0 ? 'grid grid-cols-2 lg:grid-cols-5 gap-3' : 'grid grid-cols-2 lg:grid-cols-4 gap-3'}>
              <StatTile label="Amount Invested" value={fmt(combined.totalInvested)} Icon={Wallet} tone="sky" />
              <StatTile label="Current Value" value={fmt(combined.currentValue)} Icon={TrendingUp} tone="violet" />
              {combined.totalInvested > 0
                ? <StatTile label="Overall Returns" value={fmtPct(absReturn)} Icon={absReturn >= 0 ? TrendingUp : Layers} tone={absReturn >= 0 ? 'bull' : 'bear'} />
                : <StatTile label="Overall Returns" value="—" Icon={TrendingUp} tone="neutral" sensitive={false} sub="Add a fund to see returns" />}
              <StatTile label="Number of Funds" value={String(combined.holdings)} Icon={PieChart} tone="fuchsia" sensitive={false} />
              {pendingProceeds > 0 && (
                <StatTile label="Redemption proceeds pending" value={fmt(pendingProceeds)} Icon={Wallet} tone="amber" />
              )}
            </div>
          </CollapsibleSection>

          {/* 2. Holdings — full width */}
          <CollapsibleSection id="mf-holdings" title="Fund Holdings &amp; Signals" icon={<Layers size={16} />} tone="violet"
            onRefresh={load} loading={loading}>
            {allHoldings.length === 0 ? (
              <div className="text-center py-12 text-gray-600">
                <p className="text-sm">No MF holdings logged yet.</p>
                <p className="text-xs mt-2">Click "Add MF Holding" above to enter your existing funds or new purchases.</p>
                <button onClick={() => setShowModal(true)} className="btn-primary mt-4 text-xs">
                  <Plus size={16} className="inline mr-1" /> Add First Fund
                </button>
              </div>
            ) : (
              phone ? (
              <ul className="divide-y divide-surface-border" aria-label="Fund holdings">
                {allHoldings.map(h => (
                  <li key={h.id}>
                    <button type="button" onClick={() => setSelectedHolding(h)} className="w-full flex items-center gap-3 py-3 text-left">
                      <Avatar name={h.name || h.symbol || ''} kind="amc" shape="md" size="compact" decorative />
                      <span className="min-w-0 flex-1">
                        <span className="block text-sm font-medium text-ink truncate">{h.name || h.symbol?.replace('.MF', '')}</span>
                        <span className="block text-xs text-gray-500 truncate">Invested {maskText(fmt(h.investedValue))}</span>
                      </span>
                      <span className="text-right shrink-0">
                        <span className="block text-sm font-semibold num text-ink">{maskText(fmt(h.currentValue))}</span>
                        <span className={`block text-xs font-semibold num ${h.pnl >= 0 ? 'text-bull' : 'text-bear'}`}>{maskText(fmtPct(h.pnlPercent))}</span>
                      </span>
                    </button>
                  </li>
                ))}
              </ul>
              ) : (
              <TableScroll>
                <table className="data-table">
                  <thead>
                    <tr>
                      <th className="text-left">Fund Name</th>
                      <th className="text-left">Purchase Date</th>
                      <th className="text-right">Amount Invested</th>
                      <th className="text-right">Current Value</th>
                      <th className="text-right">Returns</th>
                      <th className="text-right">Weight</th>
                      <th className="text-center">Signal</th>
                      <th className="text-center">Remove</th>
                    </tr>
                  </thead>
                  <tbody>
                    {allHoldings.map(h => (
                      <tr key={h.id} onClick={() => setSelectedHolding(h)}
                        className="cursor-pointer hover:bg-surface-hover/80 transition-colors">
                        <td>
                          <div className="flex items-start gap-2.5">
                            <Avatar name={h.name || h.symbol || ''} kind="amc" shape="md" size="compact" decorative className="mt-0.5" />
                            <div className="min-w-0">
                              <div className="font-mono text-ink text-xs">{h.symbol?.replace('.MF', '')}</div>
                              <div className="text-xs text-gray-500 truncate max-w-[200px]">{h.name}</div>
                              {h.broker && <div className="text-2xs text-gray-600">{h.broker}</div>}
                              <VerificationBadge h={h} />
                            </div>
                          </div>
                        </td>
                        <td className="text-gray-300 text-xs whitespace-nowrap">
                          {h.buyDate ? fmtDate(h.buyDate) : '—'}
                        </td>
                        <td className="text-right num text-gray-400">{maskText(fmt(h.investedValue))}</td>
                        <td className="text-right num text-ink">{maskText(fmt(h.currentValue))}</td>
                        <td className={`text-right num font-semibold ${h.pnl >= 0 ? 'text-bull' : 'text-bear'}`}>
                          {maskText(fmtPct(h.pnlPercent))}
                        </td>
                        <td className="text-right text-gray-500">{maskText(`${h.weightPercent?.toFixed(1)}%`)}</td>
                        <td className="text-center">
                          <MfTrendBadge symbol={h.symbol} fundName={h.name} schemeCode={h.amfiSchemeCode} investedValue={h.investedValue ?? 0}
                            currentValue={h.currentValue ?? 0} quantity={h.quantity} xirr={h.xirr} buyDate={h.buyDate}
                            totalMfPortfolioValue={combined.currentValue} />
                        </td>
                        <td className="text-center">
                          <button
                            onClick={async e => {
                              e.stopPropagation();
                              if (!(await confirm({ title: `Remove "${h.name || h.symbol}"?`, description: 'Its transaction history is removed too. This cannot be undone.', confirmLabel: 'Remove' }))) return;
                              await portfolioApi.removeHolding(h.portfolioId, h.id);
                              load();
                            }}
                            className="btn-icon p-1 hover:bg-bear/10 rounded text-gray-500 hover:text-bear"
                            title="Remove holding"
                          >
                            <X size={16} />
                          </button>
                        </td>
                      </tr>
                    ))}
                  </tbody>
                </table>
                <p className="text-2xs text-gray-600 mt-3 px-1">Click any fund to view its complete transaction history. Use the ✕ to remove an incorrect or duplicate holding.</p>
              </TableScroll>
              )
            )}
          </CollapsibleSection>

          </>)}
          {view === 'ideas' && (<>
          {/* Where new savings could go */}
          <div id="mf-invest" className="scroll-mt-anchor empty:hidden">
            <InvestSavingsCard />
          </div>

          <div id="mf-best" className="scroll-mt-anchor"><BestIdeasCard kind="funds" onNavigate={onNavigate} /></div>

          {/* 6. AI Recommendations */}
          <CollapsibleSection id="mf-ai" title="AI Recommendations" icon={<Lightbulb size={16} />} tone="fuchsia"
            onRefresh={load} loading={loading}>
            {allHoldings.length === 0 ? (
              <p className="text-center text-gray-600 py-6 text-sm">Add holdings to see AI-powered recommendations.</p>
            ) : (
              <div className="grid grid-cols-1 sm:grid-cols-2 lg:grid-cols-3 gap-3">
                {allHoldings.map(h => (
                  <div key={h.id} className="tint-surface p-3 transition-all duration-200 hover:-translate-y-0.5 hover:shadow-md">
                    <div className="flex items-start justify-between gap-2 mb-2">
                      <div className="flex items-start gap-2 min-w-0">
                        <Avatar name={h.name || h.symbol || ''} kind="amc" shape="md" size="compact" decorative />
                        <div className="min-w-0">
                          <div className="font-mono text-ink text-xs truncate">{h.symbol?.replace('.MF', '')}</div>
                          <div className="text-2xs text-gray-500 truncate">{h.name}</div>
                        </div>
                      </div>
                      <MfTrendBadge symbol={h.symbol} fundName={h.name} schemeCode={h.amfiSchemeCode} investedValue={h.investedValue ?? 0}
                        currentValue={h.currentValue ?? 0} quantity={h.quantity} xirr={h.xirr} buyDate={h.buyDate}
                        totalMfPortfolioValue={combined.currentValue} />
                    </div>
                    <div className="flex items-center justify-between text-2xs">
                      <span className="text-gray-500">Invested: {maskText(fmt(h.investedValue))}</span>
                      <span className={`font-semibold ${h.pnl >= 0 ? 'text-bull' : 'text-bear'}`}>{maskText(fmtPct(h.pnlPercent))}</span>
                    </div>
                  </div>
                ))}
              </div>
            )}
          </CollapsibleSection>

          </>)}
          {view === 'performance' && (<>
          {/* 3. Asset Allocation + 4. Performance & Analytics — side by side */}
          <div id="mf-allocation" className="scroll-mt-anchor grid grid-cols-1 lg:grid-cols-2 gap-4">
            {/* Asset Allocation */}
            <CollapsibleSection title="Asset Allocation" icon={<PieChart size={16} />} tone="fuchsia"
              onRefresh={load} loading={loading}>
              {mfAllocation.length > 0 ? (
                <AllocationChart allocation={mfAllocation} />
              ) : (
                <p className="text-center text-gray-600 py-6 text-sm">No allocation data available.</p>
              )}
            </CollapsibleSection>

            {/* Performance & Analytics (Benchmark Comparison + Risk/Rolling Stats) */}
            <CollapsibleSection title="Performance &amp; Analytics" icon={<BarChart3 size={16} />} tone="teal"
              onRefresh={loadBenchmarks} loading={benchmarksLoading}>
              <Benchmark label="Your portfolio (absolute, since purchase)" ret={fmtPct(absReturn)} color="rgb(var(--sec))" highlight sensitive />
              <Benchmark label="Nifty 50 (1-year)"    ret={benchmarks?.nifty50 != null ? fmtPct(benchmarks.nifty50) : null} color="#10B981" />
              <Benchmark label="Sensex (1-year)"      ret={benchmarks?.sensex != null ? fmtPct(benchmarks.sensex) : null} color="#0EA5E9" />
              <Benchmark label="Bank Nifty (1-year)"  ret={benchmarks?.bankNifty != null ? fmtPct(benchmarks.bankNifty) : null} color="#F59E0B" />
              {Object.keys(perfByCode).length > 0 && (
                <div className="mt-4 pt-3 border-t border-surface-border/60 space-y-2">
                  <div className="text-2xs font-semibold uppercase tracking-wider text-gray-500">
                    Scheme Risk &amp; Rolling Returns (NAV History)
                  </div>
                  <TableScroll>
                    <table className="data-table text-xs [&_td]:whitespace-nowrap [&_th]:whitespace-nowrap">
                      <thead>
                        <tr>
                          <th className="text-left">Fund</th>
                          <th className="text-right">1Y / 3Y / 5Y</th>
                          <th className="text-right">Sharpe / Sortino</th>
                          <th className="text-right">Vol / Max DD</th>
                          <th className="text-right">Rolling 1Y / 3Y / 5Y Avg</th>
                        </tr>
                      </thead>
                      <tbody>
                        {allHoldings.filter(h => h.amfiSchemeCode && perfByCode[h.amfiSchemeCode]).map(h => {
                          const m = perfByCode[h.amfiSchemeCode as string];
                          const fPct = (v: number | null) => v != null ? `${v.toFixed(1)}%` : '—';
                          const fNum = (v: number | null) => v != null ? v.toFixed(2) : '—';
                          return (
                            <tr key={`perf-${h.id}`}>
                              <td className="truncate max-w-[160px] text-ink">{h.name || h.symbol?.replace('.MF', '')}</td>
                              <td className="text-right font-mono text-gray-300">
                                {fPct(m.return1Y)} / {fPct(m.return3YCagr)} / {fPct(m.return5YCagr)}
                              </td>
                              <td className="text-right font-mono text-gray-300">
                                {fNum(m.sharpeRatio)} / {fNum(m.sortinoRatio)}
                              </td>
                              <td className="text-right font-mono text-gray-400">
                                {fPct(m.annualisedVolatility)} / {fPct(m.maxDrawdownPercent)}
                              </td>
                              <td className="text-right font-mono text-gray-300" title={`1Y range: ${fPct(m.rolling1YMin)} to ${fPct(m.rolling1YMax)}`}>
                                {fPct(m.rolling1YAvg)} / {fPct(m.rolling3YAvg)} / {fPct(m.rolling5YAvg)}
                              </td>
                            </tr>
                          );
                        })}
                      </tbody>
                    </table>
                  </TableScroll>
                </div>
              )}
              <p className="text-xs text-gray-700 mt-3">
                Index figures are price returns over the last 365 days; your figure is the absolute gain since
                each purchase, so the periods differ and they are not directly comparable. Risk metrics (Sharpe, Sortino,
                rolling returns) are computed strictly from stored daily NAV history (n/a when data is insufficient). Not investment advice.
              </p>
            </CollapsibleSection>
          </div>

          </>)}
          {view === 'activity' && (<>
          <CollapsibleSection id="mf-sip" title="SIP Schedules &amp; Installments" icon={<Calendar size={16} />} tone="green">
            <SipSchedulesCard />
          </CollapsibleSection>

          {/* 7. Recent MF Purchases — bottom */}
          <div id="mf-recent" className="scroll-mt-anchor empty:hidden">
            <RecentPurchases />
          </div>
          {/* 5. Redemption Tracker */}
          <CollapsibleSection id="mf-redemption" title="Redemption &amp; Reinvestment Tracker" icon={<ArrowUpRight size={16} />} tone="amber"
            onRefresh={load} loading={loading}>
            <RedeemedInvestments showEmpty />
          </CollapsibleSection>

          </>)}
          {view === 'terms' && (<>
          <CollapsibleSection id="mf-terms" title="Exit Loads &amp; Tax Type" icon={<Receipt size={16} />} tone="amber">
            <SchemeTermsCard />
          </CollapsibleSection>

          </>)}
          </div>
        </>
      )}

      {showModal && portfolio && (
        <AddMFModal portfolioId={portfolio.id} onClose={() => setShowModal(false)} onAdded={load} />
      )}

      {selectedHolding && (
        <TransactionHistoryModal
          holding={selectedHolding}
          portfolioId={selectedHolding.portfolioId}
          onClose={() => setSelectedHolding(null)}
        />
      )}
    </div>
  );
}
