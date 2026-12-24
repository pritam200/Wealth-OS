import { useEffect, useState } from 'react';
import { ChevronLeft, ChevronRight, HelpCircle, Landmark, RefreshCw } from 'lucide-react';
import { useCachedQuery } from '../../data/useCachedQuery';
import { chargesApi } from '../../api/charges';
import type { Charge, ChargeFlagName } from '../../api/charges';
import { errorText } from '../../utils/dates';
import { formatINR } from '../../utils/currency';
import { Button, Card, EmptyState, LoadFailure, PageHeader, SectionHeader, SectionNav, SkeletonCard, SkeletonTable, StickyToolbar, TabWorkspace } from '../../components/shared';
import { PAGE_ANCHORS } from '../../navigation/anchors';
import { Alert } from '../../components/shared/Alert';
import { SearchInput, Select } from '../../components/shared/Field';
import { FilterBar } from '../../components/shared/FilterBar';
import { ChargeAlerts } from '../../components/charges/ChargeAlerts';
import { ChargeCharts } from '../../components/charges/ChargeCharts';
import { AnnualFeesCard, ComparisonCard } from '../../components/charges/ChargeInsights';
import { ChargeKpis } from '../../components/charges/ChargeKpis';
import { ChargesTable } from '../../components/charges/ChargesTable';
import { CATEGORY_OPTIONS, FLAG_META, MONTH_NAMES } from '../../components/charges/chargeFormat';
import { StatementDrawer } from '../../components/statements/StatementDrawer';

const PAGE_SIZE = 50;

/** What the banks and brokers took from you, found in the statements and records already imported. */
export function ChargesPage() {
  const [year, setYear] = useState<number | undefined>(undefined);

  const [bank, setBank] = useState('');
  const [category, setCategory] = useState('');
  const [month, setMonth] = useState<number | ''>('');
  const [flag, setFlag] = useState<ChargeFlagName | ''>('');
  const [possibleOnly, setPossibleOnly] = useState(false);
  const [q, setQ] = useState('');
  const [debouncedQ, setDebouncedQ] = useState('');
  const [page, setPage] = useState(0);

  const [busyId, setBusyId] = useState<number | null>(null);
  const [applyToSimilar, setApplyToSimilar] = useState(true);
  const [notice, setNotice] = useState<{ tone: 'success' | 'danger'; text: string } | null>(null);
  const [refreshing, setRefreshing] = useState(false);
  const [statementId, setStatementId] = useState<number | null>(null);

  useEffect(() => {
    const t = setTimeout(() => { setDebouncedQ(q.trim()); setPage(0); }, 300);
    return () => clearTimeout(t);
  }, [q]);

  const summaryQ = useCachedQuery(`charges:summary:${year ?? 'latest'}`, () => chargesApi.summary(year).then(r => r.data));
  const summary = summaryQ.data;
  const summaryFailed = summaryQ.error !== null;
  const loadingSummary = summaryQ.isLoading;

  const effectiveYear = year ?? summary?.year;

  const params = { bank, category, month, flag, possibleOnly, q: debouncedQ, year: effectiveYear, page, size: PAGE_SIZE };
  const listQ = useCachedQuery(`charges:list:${JSON.stringify(params)}`, () => chargesApi.list(params).then(r => r.data), { keepPrevious: true });
  const list = listQ.data;
  const listFailed = listQ.error !== null;
  const loadingList = listQ.isLoading || listQ.isFetching;
  const loadList = listQ.reload;

  const reloadSummary = summaryQ.reload;
  const reload = () => { void reloadSummary(); void loadList(); };

  const refresh = async () => {
    setRefreshing(true);
    setNotice(null);
    try {
      const res = await chargesApi.refresh();
      setNotice({ tone: 'success', text: `Re-read your records: ${res.data.charges} charges found, ${res.data.possible} need your confirmation.` });
      reload();
    } catch (e) {
      setNotice({ tone: 'danger', text: errorText(e, 'Could not re-read your records.') });
    } finally {
      setRefreshing(false);
    }
  };

  const decide = async (charge: Charge, confirmed: boolean) => {
    setBusyId(charge.id);
    setNotice(null);
    try {
      if (confirmed) await chargesApi.confirm(charge.id, applyToSimilar);
      else await chargesApi.reject(charge.id, applyToSimilar);
      setNotice({
        tone: 'success',
        text: `${confirmed ? 'Counted' : 'Ignored'} “${charge.description}”${applyToSimilar ? ' and anything described the same way' : ''}.`,
      });
      reload();
    } catch (e) {
      setNotice({ tone: 'danger', text: errorText(e, 'Your answer could not be saved.') });
    } finally {
      setBusyId(null);
    }
  };

  const setF = <T,>(set: (v: T) => void) => (v: T) => { set(v); setPage(0); };
  const years = summary?.availableYears ?? [];
  const filtered = !!(bank || category || month || flag || possibleOnly || debouncedQ);

  return (
    <TabWorkspace className="!space-y-4">
      <PageHeader art="charges" Icon={Landmark} title="Banking Charges" subtitle="Every fee, penalty and GST line from your statements, with the reason behind each flag" />
      <StickyToolbar
        filters={years.length > 1 ? (
          <Select label="Year" hideLabel aria-label="Year" value={effectiveYear ?? ''} onChange={e => { setYear(Number(e.target.value)); setPage(0); }} className="w-28 shrink-0">
            {years.map(y => <option key={y} value={y}>{y}</option>)}
          </Select>
        ) : undefined}
        actions={<Button Icon={RefreshCw} size="sm" loading={refreshing} onClick={refresh}>Re-scan records</Button>}
        below={<SectionNav embedded items={PAGE_ANCHORS[26]} />}
      />

      {notice && <Alert tone={notice.tone} action={<Button size="sm" variant="ghost" onClick={() => setNotice(null)}>Dismiss</Button>}>{notice.text}</Alert>}

      {loadingSummary && !summary ? <SkeletonCard lines={4} />
        : summaryFailed ? <LoadFailure what="your banking charges" onRetry={reload} />
        : summary && (
          <>
            <div id="charges-summary" className="scroll-mt-anchor">
              <ChargeKpis summary={summary} />
            </div>

            {summary.possibleCount > 0 && (
              <Alert
                tone="info"
                title={summary.possibleCount === 1 ? '1 possible charge needs your answer' : `${summary.possibleCount} possible charges need your answer`}
                action={<Button size="sm" Icon={HelpCircle} onClick={() => { setPossibleOnly(true); setPage(0); }}>Review</Button>}
              >
                These look like charges but not clearly enough to count (about {formatINR(summary.possibleAmount)} in all). They are left out of the totals until you confirm them.
              </Alert>
            )}

            <div id="charges-alerts" className="scroll-mt-anchor empty:hidden">
              <ChargeAlerts alerts={summary.alerts} onOpenStatement={setStatementId} />
            </div>
            <div id="charges-trends" className="scroll-mt-anchor">
              <ChargeCharts summary={summary} />
            </div>

            <div id="charges-fees" className="scroll-mt-anchor grid grid-cols-1 xl:grid-cols-2 gap-4">
              <AnnualFeesCard fees={summary.annualFees} />
              <ComparisonCard items={summary.comparison} />
            </div>
          </>
        )}

      <div id="charges-all" className="scroll-mt-anchor">
        <SectionHeader title="All charges" description={`Charges are listed with the reason behind every flag${effectiveYear ? ` · ${effectiveYear}` : ''}`} />
        <Card>
          <FilterBar ariaLabel="Charge filters" className="mb-3">
            <SearchInput label="Search" hideLabel placeholder="Search description" value={q} onChange={e => setQ(e.target.value)} className="w-56" />
            <Select label="Bank" hideLabel aria-label="Bank" value={bank} onChange={e => setF(setBank)(e.target.value)}>
              <option value="">All banks</option>
              {(summary?.byBank ?? []).map(b => <option key={b.key} value={b.label}>{b.label}</option>)}
            </Select>
            <Select label="Category" hideLabel aria-label="Category" value={category} onChange={e => setF(setCategory)(e.target.value)}>
              <option value="">All categories</option>
              {CATEGORY_OPTIONS.map(c => <option key={c.value} value={c.value}>{c.label}</option>)}
            </Select>
            <Select label="Month" hideLabel aria-label="Month" value={month} onChange={e => setF(setMonth)(e.target.value ? Number(e.target.value) : '')}>
              <option value="">Any month</option>
              {MONTH_NAMES.map((m, i) => <option key={m} value={i + 1}>{m}</option>)}
            </Select>
            <Select label="Flag" hideLabel aria-label="Flag" value={flag} onChange={e => setF(setFlag)(e.target.value as ChargeFlagName | '')}>
              <option value="">Any flag</option>
              {(Object.keys(FLAG_META) as ChargeFlagName[]).map(f => <option key={f} value={f}>{FLAG_META[f].label}</option>)}
            </Select>
            <label className="flex items-center gap-1.5 text-xs text-gray-400 pb-2">
              <input type="checkbox" checked={possibleOnly} onChange={e => setF(setPossibleOnly)(e.target.checked)} />
              Possible charges only
            </label>
            <label className="flex items-center gap-1.5 text-xs text-gray-400 pb-2" title="Apply your answer to every charge described the same way">
              <input type="checkbox" checked={applyToSimilar} onChange={e => setApplyToSimilar(e.target.checked)} />
              Remember my answer for similar charges
            </label>
          </FilterBar>

          {loadingList && !list ? <SkeletonTable rows={6} cols={6} />
            : listFailed ? <LoadFailure what="the charges list" onRetry={() => { void loadList(); }} />
            : !list || list.items.length === 0 ? (
              <EmptyState
                illustration={filtered ? 'search' : 'inbox'}
                title={filtered ? 'No charges match these filters' : 'No banking charges found'}
                description={filtered
                  ? 'Clear a filter or change the search.'
                  : 'Nothing that looks like a bank or broker charge was found in your imported statements and expenses.'}
              />
            ) : (
              <>
                <ChargesTable items={list.items} busyId={busyId} onOpenStatement={setStatementId} onDecide={decide} />
                <div className="flex items-center justify-between mt-3 text-xs text-gray-500">
                  <span>
                    {list.totalItems} charge{list.totalItems === 1 ? '' : 's'} · counted {formatINR(list.countedTotal)}
                    {list.possibleTotal > 0 && <> · {formatINR(list.possibleTotal)} not yet confirmed</>}
                  </span>
                  <span className="flex gap-1">
                    <Button size="sm" Icon={ChevronLeft} disabled={page === 0 || loadingList} onClick={() => setPage(p => Math.max(0, p - 1))}>Previous</Button>
                    <Button size="sm" disabled={(page + 1) * PAGE_SIZE >= list.totalItems || loadingList} onClick={() => setPage(p => p + 1)}>
                      Next <ChevronRight size={16} aria-hidden />
                    </Button>
                  </span>
                </div>
              </>
            )}
        </Card>
      </div>

      <StatementDrawer statementId={statementId} onClose={() => setStatementId(null)} onOpen={setStatementId} />
    </TabWorkspace>
  );
}
