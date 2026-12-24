import { useState, useEffect } from 'react';
import { Coins, Plus, Trash2, ChevronLeft, ChevronRight, Mail, TrendingUp, Calendar, Building2, Download } from 'lucide-react';
import { useCachedQuery } from '../../data/useCachedQuery';
import { incomeApi } from '../../api/income';
import type { IncomeResponse } from '../../api/income';
import { portfolioApi } from '../../api/portfolio';
import type { HoldingDto } from '../../types';
import { useMaskedText } from '../../hooks/useMasked';
import { StatTile } from '../../components/shared/StatTile';
import { LoadFailure } from '../../components/shared/LoadFailure';
import { EmptyState } from '../../components/shared/EmptyState';
import { downloadCsv } from '../../utils/csv';
import { format } from 'date-fns';
import { KpiStrip, ScrollRegion, StickyToolbar, TabWorkspace } from '../../components/shared/Workspace';
import { IconButton } from '../../components/shared/Button';
import { Skeleton } from '../../components/shared/Skeleton';

const fmtINR = (n: number) =>
  new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR', maximumFractionDigits: 0 }).format(n || 0);
const today = () => new Date().toISOString().slice(0, 10);
const NO_ITEMS: IncomeResponse[] = [];
const NO_HOLDINGS: HoldingDto[] = [];

export function Tab14Dividends() {
  const maskText = useMaskedText();
  const now = new Date();
  const [year, setYear] = useState(now.getFullYear());
  const [saveError, setSaveError] = useState<string | null>(null);
  const [open, setOpen] = useState(false);
  const [saving, setSaving] = useState(false);
  const [filter, setFilter] = useState<'all' | 'month' | 'quarter'>('all');
  const [page, setPage] = useState(0);
  const PAGE_SIZE = 20;

  const blank = { description: '', amount: '', incomeDate: today(), holdingId: '' };
  const [f, setF] = useState(blank);

  const dividendsQ = useCachedQuery(`dividends:${year}`, async () => {
    const [{ data }, summaryRes] = await Promise.all([
      incomeApi.bySource('Dividend', year),
      portfolioApi.getCombinedSummary().catch(() => null),
    ]);
    return { items: data as IncomeResponse[], holdings: (summaryRes?.data?.holdings ?? []) as HoldingDto[] };
  });
  const items = dividendsQ.data?.items ?? NO_ITEMS;
  const holdings = dividendsQ.data?.holdings ?? NO_HOLDINGS;
  const loading = dividendsQ.isLoading;
  const failed = dividendsQ.error !== null;
  const load = dividendsQ.reload;

  const submit = async () => {
    if (!f.description || !f.amount) return;
    setSaving(true);
    setSaveError(null);
    const linked = f.holdingId ? holdings.find(h => String(h.id) === f.holdingId) : undefined;
    try {
      await incomeApi.add({
        description: f.description.startsWith('Dividend') ? f.description : `Dividend — ${f.description}`,
        amount: Number(f.amount), source: 'Dividend',
        incomeDate: f.incomeDate || today(),
        holdingId: linked?.id ?? null,
        symbol: linked?.symbol ?? null,
        isin: linked?.isin ?? null,
      });
      setF(blank); setOpen(false); await load();
    } catch (e: any) {
      setSaveError(e?.response?.data?.message ?? 'Could not save dividend.');
    } finally { setSaving(false); }
  };

  const del = async (id: number) => { try { await incomeApi.delete(id); await load(); } catch {} };

  const total = items.reduce((s, x) => s + x.amount, 0);

  const currentMonth = now.getMonth();
  const currentQuarter = Math.floor(currentMonth / 3);
  const filtered = items.filter(d => {
    if (filter === 'all') return true;
    const m = new Date(d.incomeDate).getMonth();
    if (filter === 'month') return m === currentMonth;
    return Math.floor(m / 3) === currentQuarter;
  });

  useEffect(() => { setPage(0); }, [year, filter]);
  const totalPages = Math.max(1, Math.ceil(filtered.length / PAGE_SIZE));
  const safePage = Math.min(page, totalPages - 1);
  const visibleDividends = filtered.slice(safePage * PAGE_SIZE, (safePage + 1) * PAGE_SIZE);

  const exportCsv = () => {
    if (!filtered.length) return;
    downloadCsv(
      `dividends-${year}.csv`,
      ['Date', 'Company / Description', 'Symbol', 'Payer', 'Amount (INR)', 'Source'],
      filtered.map(d => [
        d.incomeDate,
        d.description,
        d.symbol ?? '',
        d.payer ?? '',
        d.amount,
        d.sourceEmailId != null ? 'Gmail' : 'Manual',
      ])
    );
  };

  const byCompany: Record<string, { total: number; count: number; dates: string[] }> = {};
  filtered.forEach(i => {
    const co = i.description.replace(/^Dividend\s*[—-]\s*/, '').replace(/\s*Dividend$/, '') || i.payer || 'Other';
    if (!byCompany[co]) byCompany[co] = { total: 0, count: 0, dates: [] };
    byCompany[co].total += i.amount;
    byCompany[co].count += 1;
    byCompany[co].dates.push(i.incomeDate);
  });
  const companySorted = Object.entries(byCompany).sort((a, b) => b[1].total - a[1].total);

  const byMonth: Record<string, number> = {};
  items.forEach(i => {
    const key = i.incomeDate.substring(0, 7);
    byMonth[key] = (byMonth[key] ?? 0) + i.amount;
  });
  const monthSorted = Object.entries(byMonth).sort((a, b) => a[0].localeCompare(b[0]));

  const filteredTotal = filtered.reduce((s, x) => s + x.amount, 0);
  const avgPerMonth = monthSorted.length > 0 ? total / monthSorted.length : 0;

  return (
    <TabWorkspace fill>
      <StickyToolbar
        Icon={Coins}
        title="Dividends"
        filters={
          <>
            <div className="inline-flex items-center gap-1 shrink-0" role="group" aria-label="Year">
              <IconButton Icon={ChevronLeft} label="Previous year" onClick={() => setYear(y => y - 1)} />
              <span className="text-sm text-ink font-semibold w-12 text-center" aria-live="polite">{year}</span>
              <IconButton Icon={ChevronRight} label="Next year" onClick={() => setYear(y => y + 1)} />
            </div>
            <div className="inline-flex items-center gap-2 shrink-0" role="group" aria-label="Period">
              {([['all', 'All'], ['quarter', 'This quarter'], ['month', 'This month']] as const).map(([key, label]) => (
                <button key={key} type="button" aria-pressed={filter === key} onClick={() => setFilter(key)}
                  className={`min-h-[36px] px-3 rounded-full border text-xs font-semibold whitespace-nowrap transition-colors ${filter === key ? 'bg-sec/[0.12] border-sec/40 text-sec-ink' : 'border-surface-border bg-surface-card text-gray-500 hover:text-ink hover:bg-surface-hover'}`}>
                  {label}
                </button>
              ))}
            </div>
          </>
        }
        actions={
          <>
            {filtered.length > 0 && (
              <button onClick={exportCsv} className="btn-secondary flex items-center gap-1.5 text-xs" title="Export dividends to CSV">
                <Download size={16} /> CSV
              </button>
            )}
            <button onClick={() => setOpen(o => !o)} aria-expanded={open} className="btn-primary flex items-center gap-1.5 text-xs">
              <Plus size={16} /> Add dividend
            </button>
          </>
        }
      />

      <KpiStrip>
        <StatTile label={`Total in ${year}`} value={fmtINR(total)} Icon={Coins} tone="gold" />
        <StatTile label="This period" value={fmtINR(filteredTotal)} Icon={TrendingUp} tone="brand" />
        <StatTile label="Avg per month" value={fmtINR(avgPerMonth)} Icon={Calendar} tone="brand" />
        <StatTile label="Companies" value={String(companySorted.length)} Icon={Building2} tone="gold" sensitive={false} />
      </KpiStrip>

      <div className="flex items-center gap-1.5 text-2xs text-gray-600 px-1 shrink-0">
        <Mail size={16} /> Dividends are auto-imported from Gmail when connected. You can also add them manually.
      </div>

      {/* Add form */}
      {open && (
        <div className="card space-y-3">
          <h4 className="text-sm font-semibold text-ink">Record a Dividend</h4>
          {saveError && <p className="text-xs text-bear bg-bear/10 px-3 py-2 rounded">{saveError}</p>}
          <div className="grid grid-cols-1 sm:grid-cols-4 gap-3">
            <select
              value={f.holdingId}
              onChange={e => {
                const hid = e.target.value;
                const h = holdings.find(x => String(x.id) === hid);
                setF(x => ({
                  ...x,
                  holdingId: hid,
                  description: h ? (h.name || h.symbol.replace('.NS', '')) : x.description,
                }));
              }}
              className="input-field text-sm"
            >
              <option value="">Link holding (optional)</option>
              {holdings.map(h => (
                <option key={h.id} value={h.id}>
                  {h.symbol?.replace('.NS', '').replace('.MF', '')} — {h.name}
                </option>
              ))}
            </select>
            <input value={f.description} onChange={e => setF(x => ({ ...x, description: e.target.value }))}
              placeholder="Company name (e.g. TCS)" className="input-field text-sm" />
            <input type="number" value={f.amount} onChange={e => setF(x => ({ ...x, amount: e.target.value }))}
              placeholder="Amount (₹)" className="input-field text-sm" />
            <input type="date" value={f.incomeDate} onChange={e => setF(x => ({ ...x, incomeDate: e.target.value }))}
              className="input-field text-sm" />
          </div>
          <div className="flex gap-2">
            <button onClick={submit} disabled={saving} className="btn-primary text-xs py-2 px-4">
              {saving ? 'Saving…' : 'Save Dividend'}
            </button>
            <button onClick={() => { setF(blank); setSaveError(null); setOpen(false); }} className="btn-ghost text-xs py-2 px-4">Cancel</button>
          </div>
        </div>
      )}

      {failed && <LoadFailure what="your dividend records" onRetry={() => { void load(); }} />}

      <div className="grid grid-cols-1 lg:grid-cols-3 gap-4 flex-1 min-h-0 lg:grid-rows-[minmax(0,1fr)]">
        {/* Dividend list: the table is the only thing that scrolls. */}
        <div className="lg:col-span-2 card flex flex-col min-h-[18rem] lg:min-h-0 !p-3">
          <h3 className="section-title shrink-0"><Coins size={16} className="text-sec-ink" /> Dividend history</h3>

          {loading ? (
            <div className="space-y-2" role="status" aria-busy="true" aria-label="Loading dividends">{[0, 1, 2, 3].map(i => <Skeleton key={i} className="h-12 rounded-lg" />)}</div>
          ) : filtered.length === 0 ? (
            <EmptyState illustration="growth" illustrationSize="sm" title="No dividends in this period" description="Dividends appear here as they are found in your bank statements and emails, or when you add one." />
          ) : (
            <>
              <div className="table-scroll flex-1 min-h-0 !max-h-none" role="region" aria-label="Dividend history" tabIndex={0} data-scroll-region>
              <table className="data-table">
                <thead>
                  <tr>
                    <th className="text-left">Company</th>
                    <th className="text-left">Date</th>
                    <th className="text-right">Amount</th>
                    <th className="text-center">Source</th>
                    <th className="w-8"></th>
                  </tr>
                </thead>
                <tbody>
                  {visibleDividends.map(d => {
                    const company = d.description.replace(/^Dividend\s*[—-]\s*/, '').replace(/\s*Dividend$/, '') || d.payer || 'Unknown';
                    const isAuto = d.sourceEmailId != null;
                    return (
                      <tr key={d.id}>
                        <td>
                          <div className="flex items-center gap-1.5">
                            <span className="text-ink text-xs font-medium">{company}</span>
                            {d.symbol && (
                              <span className="text-2xs font-mono px-1.5 py-0.5 rounded bg-surface-hover text-gray-400">
                                {d.symbol.replace('.NS', '')}
                              </span>
                            )}
                          </div>
                          {d.payer && d.payer !== company && (
                            <div className="text-2xs text-gray-600">{d.payer}</div>
                          )}
                        </td>
                        <td className="text-gray-300 text-xs whitespace-nowrap">
                          {format(new Date(d.incomeDate), 'dd MMM yyyy')}
                        </td>
                        <td className="text-right">
                          <span className="text-bull font-mono font-semibold text-sm">{maskText(fmtINR(d.amount))}</span>
                        </td>
                        <td className="text-center">
                          <span className={`badge text-2xs ${isAuto ? 'badge-brand' : 'badge-muted'}`}>
                            {isAuto ? 'Gmail' : 'Manual'}
                          </span>
                        </td>
                        <td>
                          <button onClick={() => del(d.id)} aria-label={`Delete dividend ${company}`} title="Delete" className="btn-icon text-gray-600 hover:text-bear">
                            <Trash2 size={16} aria-hidden />
                          </button>
                        </td>
                      </tr>
                    );
                  })}
                </tbody>
              </table>
              </div>
              {totalPages > 1 && (
                <div className="row-split shrink-0 pt-3 mt-2 border-t border-surface-border/40 text-2xs text-gray-400">
                  <span>Showing {safePage * PAGE_SIZE + 1}–{Math.min((safePage + 1) * PAGE_SIZE, filtered.length)} of {filtered.length}</span>
                  <div className="flex items-center gap-1">
                    <button onClick={() => setPage(p => Math.max(0, p - 1))} disabled={safePage === 0} className="btn-ghost px-2 py-0.5 disabled:opacity-40">Prev</button>
                    <span className="px-1.5 font-mono">{safePage + 1}/{totalPages}</span>
                    <button onClick={() => setPage(p => Math.min(totalPages - 1, p + 1))} disabled={safePage >= totalPages - 1} className="btn-ghost px-2 py-0.5 disabled:opacity-40">Next</button>
                  </div>
                </div>
              )}
            </>
          )}
        </div>

        {/* Sidebar — by company & monthly breakdown */}
        <ScrollRegion label="Dividends by company and month" from="lg" className="space-y-4">
          <div className="card">
            <h3 className="section-title"><Building2 size={16} className="text-sec-ink" /> By Company</h3>
            {companySorted.length === 0 ? (
              <EmptyState Icon={Coins} tone="green" className="!py-4" title="Nothing yet" />
            ) : (
              <div className="space-y-2">
                {companySorted.map(([co, data]) => (
                  <div key={co} className="flex items-center justify-between py-1.5">
                    <div>
                      <div className="text-ink text-xs font-medium">{co}</div>
                      <div className="text-2xs text-gray-600">{data.count} payment{data.count > 1 ? 's' : ''}</div>
                    </div>
                    <span className="text-bull font-mono text-xs font-semibold">{maskText(fmtINR(data.total))}</span>
                  </div>
                ))}
              </div>
            )}
          </div>

          <div className="card">
            <h3 className="section-title"><Calendar size={16} className="text-sec-ink" /> Monthly Breakdown</h3>
            {monthSorted.length === 0 ? (
              <EmptyState Icon={Coins} tone="green" className="!py-4" title="Nothing yet" />
            ) : (
              <div className="space-y-1.5">
                {monthSorted.map(([month, amt]) => {
                  const pct = total > 0 ? (amt / total * 100) : 0;
                  return (
                    <div key={month}>
                      <div className="flex items-center justify-between text-xs mb-0.5">
                        <span className="text-gray-400">{format(new Date(month + '-01'), 'MMM yyyy')}</span>
                        <span className="text-bull font-mono">{maskText(fmtINR(amt))}</span>
                      </div>
                      <div className="h-1.5 bg-surface-hover rounded-full overflow-hidden">
                        <div className="h-full bg-bull-vivid/70 rounded-full" style={{ width: `${Math.max(pct, 2)}%` }} />
                      </div>
                    </div>
                  );
                })}
              </div>
            )}
          </div>
        </ScrollRegion>
      </div>
    </TabWorkspace>
  );
}
