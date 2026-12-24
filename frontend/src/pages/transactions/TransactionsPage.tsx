import { useEffect, useMemo, useState } from 'react';
import {
  ArrowDownLeft, ArrowLeftRight, ArrowUpRight, ChevronDown, ChevronLeft, ChevronRight, ChevronUp, Copy, FileText,
  Landmark, Mail, PencilLine, Receipt, ReceiptText, SlidersHorizontal, TrendingUp, X,
} from 'lucide-react';
import type { LucideIcon } from 'lucide-react';
import { expenseApi } from '../../api/expense';
import type { ExpenseResponse } from '../../api/expense';
import { incomeApi } from '../../api/income';
import type { IncomeResponse } from '../../api/income';
import { ledgerApi } from '../../api/ledger';
import type { CashAccount } from '../../api/ledger';
import { usePrivacyStore } from '../../store/privacyStore';
import { useCachedQuery } from '../../data/useCachedQuery';
import { formatINR } from '../../utils/currency';
import { categoryColor } from '../../theme/chartTheme';
import { CategoryGlyph } from '../../components/shared/CategoryGlyph';
import {
  Alert, Badge, Button, EmptyState, FilterBar, KpiStrip, LoadFailure, MonthPicker, SearchInput, Select, SkeletonTable,
  StatTile, StickyToolbar, TabWorkspace, TableScroll, Input,
} from '../../components/shared';
import type { Tone } from '../../components/shared';
import { TransactionDetail } from '../../components/shared/TransactionDetail';
import {
  EMPTY_FILTERS, TYPE_LABEL, filterRows, paginate, sortRows, toRows, totalsByType,
} from './ledgerRows';
import type { SortDir, SortKey, TxFilters, TxRow, TxSource, TxType } from './ledgerRows';

const PAGE_SIZE = 25;
const EMPTY_LIST: never[] = [];
const TYPE_PILLS: Array<{ id: TxFilters['type']; label: string }> = [
  { id: 'ALL', label: 'All' }, { id: 'INCOME', label: 'Income' }, { id: 'EXPENSE', label: 'Expenses' },
  { id: 'INVESTMENT', label: 'Investments' }, { id: 'TRANSFER', label: 'Transfers' }, { id: 'CHARGE', label: 'Charges' },
];
const MASK = '••••••';

const TYPE_STYLE: Record<TxType, { tone: Tone; Icon: LucideIcon; bar: string }> = {
  INCOME:     { tone: 'bull',    Icon: ArrowDownLeft,  bar: 'bg-bull' },
  EXPENSE:    { tone: 'bear',    Icon: ArrowUpRight,   bar: 'bg-bear' },
  INVESTMENT: { tone: 'brand',   Icon: TrendingUp,     bar: 'bg-brand' },
  TRANSFER:   { tone: 'muted',   Icon: ArrowLeftRight, bar: 'bg-gray-600' },
  CHARGE:     { tone: 'neutral', Icon: Receipt,        bar: 'bg-neutral' },
};
const SOURCE_STYLE: Record<TxSource, { label: string; Icon: LucideIcon }> = {
  STATEMENT: { label: 'Statement', Icon: FileText },
  EMAIL:     { label: 'Email', Icon: Mail },
  MANUAL:    { label: 'Manual', Icon: PencilLine },
};

function monthsBack(anchor: { year: number; month: number }, count: number) {
  return Array.from({ length: count }, (_, i) => {
    const idx = anchor.year * 12 + (anchor.month - 1) - i;
    return { year: Math.floor(idx / 12), month: (idx % 12) + 1 };
  });
}

function SortHeader({ label, k, sort, onSort, align = 'left' }: {
  label: string; k: SortKey; sort: { key: SortKey; dir: SortDir }; onSort: (k: SortKey) => void; align?: 'left' | 'right';
}) {
  const active = sort.key === k;
  return (
    <th scope="col" aria-sort={active ? (sort.dir === 'asc' ? 'ascending' : 'descending') : 'none'} className={align === 'right' ? 'text-right' : undefined}>
      <button
        type="button"
        onClick={() => onSort(k)}
        className={`inline-flex items-center gap-1 uppercase tracking-wider font-semibold hover:text-ink ${active ? 'text-ink' : ''}`}
      >
        {label}
        {active ? (sort.dir === 'asc' ? <ChevronUp size={16} aria-hidden /> : <ChevronDown size={16} aria-hidden />) : <ChevronDown size={16} aria-hidden className="opacity-30" />}
      </button>
    </th>
  );
}

/**
 * One searchable, sortable, paginated list of every cash movement the app knows about — income,
 * spending, investment debits, own-account transfers and bank charges — loaded from the existing
 * expense and income endpoints. Read-only: it classifies rows for display and never edits them.
 */
export function TransactionsPage() {
  const masked = usePrivacyStore(s => s.masked);
  const now = new Date();
  const [anchor, setAnchor] = useState({ year: now.getFullYear(), month: now.getMonth() + 1 });
  const [span, setSpan] = useState(1);
  const [filters, setFilters] = useState<TxFilters>(EMPTY_FILTERS);
  const [sort, setSort] = useState<{ key: SortKey; dir: SortDir }>({ key: 'date', dir: 'desc' });
  const [page, setPage] = useState(1);
  const [detail, setDetail] = useState<TxRow | null>(null);

  const months = useMemo(() => monthsBack(anchor, span), [anchor, span]);
  const ledgerQ = useCachedQuery(`transactions:${anchor.year}-${anchor.month}:${span}`, async () => {
    const [exp, inc, acc] = await Promise.all([
      Promise.allSettled(months.map(m => expenseApi.list(m.year, m.month))),
      Promise.allSettled(months.map(m => incomeApi.list(m.year, m.month))),
      ledgerApi.accounts().then(r => r.data).catch(() => [] as CashAccount[]),
    ]);
    const ok = <T,>(rs: PromiseSettledResult<{ data: T[] }>[]) => rs.flatMap(r => (r.status === 'fulfilled' && Array.isArray(r.value.data) ? r.value.data : []));
    const failed = [...exp, ...inc].filter(r => r.status === 'rejected').length;
    return {
      expenses: ok(exp) as ExpenseResponse[], incomes: ok(inc) as IncomeResponse[], accounts: acc,
      failedMonths: failed, allFailed: failed === exp.length + inc.length,
    };
  });
  const expenses = ledgerQ.data?.expenses ?? EMPTY_LIST as ExpenseResponse[];
  const incomes = ledgerQ.data?.incomes ?? EMPTY_LIST as IncomeResponse[];
  const accounts = ledgerQ.data?.accounts ?? EMPTY_LIST as CashAccount[];
  const failedMonths = ledgerQ.data?.failedMonths ?? 0;
  const allFailed = ledgerQ.data?.allFailed ?? false;
  const loading = ledgerQ.isLoading;
  const load = ledgerQ.reload;
  useEffect(() => { setPage(1); }, [filters, sort, anchor, span]);

  const rows = useMemo(() => {
    const byId = new Map(accounts.map(a => [a.id, a.name]));
    return toRows(expenses, incomes, id => (id == null ? null : byId.get(id) ?? null));
  }, [expenses, incomes, accounts]);

  const filtered = useMemo(() => sortRows(filterRows(rows, filters), sort.key, sort.dir), [rows, filters, sort]);
  const paged = useMemo(() => paginate(filtered, page, PAGE_SIZE), [filtered, page]);
  const totals = useMemo(() => totalsByType(filtered), [filtered]);

  const categories = useMemo(() => [...new Set(rows.map(r => r.category))].sort(), [rows]);
  const accountNames = useMemo(() => [...new Set(rows.map(r => r.account).filter(a => a !== '—'))].sort(), [rows]);
  const hasFilters = JSON.stringify(filters) !== JSON.stringify(EMPTY_FILTERS);
  const set = <K extends keyof TxFilters>(k: K, v: TxFilters[K]) => setFilters(f => ({ ...f, [k]: v }));
  const onSort = (key: SortKey) => setSort(s => (s.key === key ? { key, dir: s.dir === 'asc' ? 'desc' : 'asc' } : { key, dir: key === 'date' || key === 'amount' ? 'desc' : 'asc' }));

  const money = (n: number) => (masked ? MASK : formatINR(n));

  const counts = useMemo(() => {
    const c: Record<string, number> = { ALL: rows.length };
    for (const r of rows) c[r.type] = (c[r.type] ?? 0) + 1;
    return c;
  }, [rows]);
  const [moreFilters, setMoreFilters] = useState(false);
  const advancedActive = !!(filters.category || filters.account || filters.source !== 'ALL' || filters.from || filters.to);

  return (
    <TabWorkspace fill>
      <StickyToolbar
        Icon={ReceiptText}
        title="Transactions"
        filters={
          <>
            <MonthPicker year={anchor.year} month={anchor.month} onChange={setAnchor} className="shrink-0" />
            <Select hideLabel label="Period length" value={span} onChange={e => setSpan(Number(e.target.value))} className="w-36 shrink-0">
              <option value={1}>This month</option>
              <option value={3}>Last 3 months</option>
              <option value={6}>Last 6 months</option>
              <option value={12}>Last 12 months</option>
            </Select>
            <SearchInput hideLabel label="Search transactions" placeholder="Search description, merchant, category…" value={filters.query} onChange={e => set('query', e.target.value)} className="min-w-[14rem] flex-1" />
          </>
        }
        actions={
          <Button size="sm" Icon={SlidersHorizontal} aria-expanded={moreFilters} aria-controls="tx-more-filters" onClick={() => setMoreFilters(v => !v)}>
            Filters{advancedActive ? ' •' : ''}
          </Button>
        }
        below={
          <div className="flex items-center gap-2 overflow-x-auto scrollbar-none pb-2" role="group" aria-label="Transaction type">
            {TYPE_PILLS.map(p => {
              const on = filters.type === p.id;
              return (
                <button
                  key={p.id}
                  type="button"
                  aria-pressed={on}
                  onClick={() => set('type', p.id)}
                  className={`shrink-0 inline-flex items-center gap-1.5 min-h-[36px] px-3 rounded-full border text-xs font-semibold whitespace-nowrap transition-colors ${on ? 'bg-brand/10 border-brand/40 text-brand-light' : 'border-surface-border bg-surface-card text-gray-500 hover:text-ink hover:bg-surface-hover'}`}
                >
                  {p.label}
                  <span className="font-mono text-2xs text-gray-500">{counts[p.id] ?? 0}</span>
                </button>
              );
            })}
            {hasFilters && <Button size="sm" Icon={X} onClick={() => setFilters(EMPTY_FILTERS)} className="shrink-0">Clear</Button>}
          </div>
        }
      />

      <KpiStrip>
        <StatTile label="Income" value={formatINR(totals.INCOME)} Icon={ArrowDownLeft} tone="bull" />
        <StatTile label="Expenses" value={formatINR(totals.EXPENSE)} Icon={ArrowUpRight} tone="bear" />
        <StatTile label="Investments" value={formatINR(totals.INVESTMENT)} Icon={TrendingUp} tone="brand" />
        <StatTile label="Transfers" value={formatINR(totals.TRANSFER)} Icon={ArrowLeftRight} tone="muted" />
        <StatTile label="Bank charges" value={formatINR(totals.CHARGE)} Icon={Receipt} tone="neutral" />
      </KpiStrip>

      {moreFilters && (
        <FilterBar ariaLabel="More transaction filters" className="shrink-0 card">
          <div id="tx-more-filters" className="contents">
            <Select label="Category" value={filters.category} onChange={e => set('category', e.target.value)} className="w-40">
              <option value="">All categories</option>
              {categories.map(c => <option key={c} value={c}>{c}</option>)}
            </Select>
            <Select label="Account" value={filters.account} onChange={e => set('account', e.target.value)} className="w-40">
              <option value="">All accounts</option>
              {accountNames.map(a => <option key={a} value={a}>{a}</option>)}
            </Select>
            <Select label="Source" value={filters.source} onChange={e => set('source', e.target.value as TxFilters['source'])} className="w-36">
              <option value="ALL">Any source</option>
              <option value="STATEMENT">Statement</option>
              <option value="EMAIL">Email</option>
              <option value="MANUAL">Manual</option>
            </Select>
            <Input label="From" type="date" value={filters.from} max={filters.to || undefined} onChange={e => set('from', e.target.value)} className="w-40" />
            <Input label="To" type="date" value={filters.to} min={filters.from || undefined} onChange={e => set('to', e.target.value)} className="w-40" />
          </div>
        </FilterBar>
      )}

      {failedMonths > 0 && !allFailed && (
        <Alert tone="warning" title="Some months could not be loaded" action={<Button size="sm" onClick={() => { void load(); }}>Retry</Button>}>
          {failedMonths} request{failedMonths === 1 ? '' : 's'} failed, so the list below is incomplete.
        </Alert>
      )}

      {loading ? (
        <SkeletonTable rows={8} cols={6} className="flex-1" />
      ) : allFailed ? (
        <LoadFailure what="your transactions" onRetry={() => { void load(); }} />
      ) : filtered.length === 0 ? (
        <EmptyState
          illustration={rows.length === 0 ? 'ledger' : 'search'}
          title={rows.length === 0 ? 'No transactions in this period' : 'No transactions match these filters'}
          description={rows.length === 0 ? 'Import a statement or sync your email, or pick another month.' : 'Try a different search or clear the filters.'}
          action={hasFilters ? <Button size="sm" onClick={() => setFilters(EMPTY_FILTERS)}>Clear filters</Button> : undefined}
        />
      ) : (
        <>
      <TableScroll className="flex-1 min-h-0 !max-h-none overscroll-contain focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-brand/60" role="region" aria-label="Transactions" tabIndex={0} data-scroll-region>
        <table className="data-table table-list sm:min-w-[52rem]">
          <thead>
            <tr>
              <SortHeader label="Date" k="date" sort={sort} onSort={onSort} />
              <SortHeader label="Description" k="description" sort={sort} onSort={onSort} />
              <SortHeader label="Category" k="category" sort={sort} onSort={onSort} />
              <th scope="col">Type</th>
              <th scope="col">Account</th>
              <th scope="col" className="hidden 2xl:table-cell">Source</th>
              <th scope="col">Status</th>
              <SortHeader label="Amount" k="amount" sort={sort} onSort={onSort} align="right" />
            </tr>
          </thead>
          <tbody>
            {paged.rows.map(r => {
              const st = TYPE_STYLE[r.type];
              const src = SOURCE_STYLE[r.source];
              return (
                <tr key={r.key} role="button" tabIndex={0} className="cursor-pointer"
                  aria-label={`${TYPE_LABEL[r.type]}: ${r.description}, ${masked ? 'amount hidden' : formatINR(Math.abs(r.signedAmount))}. Open details`}
                  onClick={() => setDetail(r)} onKeyDown={e => { if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); setDetail(r); } }}>
                  <td data-label="Date" className="whitespace-nowrap text-gray-400 font-mono text-xs">
                    <span className="inline-flex items-center gap-2"><span aria-hidden className={`w-1 h-5 rounded-full ${st.bar}`} />{r.date}</span>
                  </td>
                  <td data-label="Description" className="sm:max-w-[14rem] 2xl:max-w-[18rem] sm:text-left">
                    <div className="min-w-0">
                      <div className="text-ink text-sm font-medium truncate">{r.description}</div>
                      {r.merchant && r.merchant !== r.description && <div className="text-2xs text-gray-500 truncate">{r.merchant}</div>}
                    </div>
                  </td>
                  <td data-label="Category" className="whitespace-nowrap">
                    <span className="inline-flex items-center gap-1.5 text-xs text-gray-300">
                      <CategoryGlyph category={r.category} size="sm" />{r.category}
                    </span>
                  </td>
                  <td data-label="Type"><Badge tone={st.tone} Icon={st.Icon}>{TYPE_LABEL[r.type]}</Badge></td>
                  <td data-label="Account" className="text-xs text-gray-400 whitespace-nowrap"><span className="inline-flex items-center gap-1"><Landmark size={16} aria-hidden className="text-gray-600" />{r.account}</span></td>
                  <td data-label="Source" className="whitespace-nowrap hidden 2xl:table-cell">
                    <span className="inline-flex items-center gap-1 text-xs text-gray-400" title={r.sourceId ? `Source id ${r.sourceId}` : undefined}>
                      <src.Icon size={16} aria-hidden />{src.label}{r.sourceId && r.source === 'STATEMENT' ? ` #${r.sourceId}` : ''}
                    </span>
                  </td>
                  <td data-label="Status">
                    <span className="inline-flex flex-wrap gap-1 justify-end sm:justify-start">
                      {r.duplicate && <Badge tone="neutral" Icon={Copy}>Possible duplicate</Badge>}
                      {r.isRefund && <Badge tone="accent">Refund</Badge>}
                      {r.reconciliation && <Badge tone={/verif|match|reconc/i.test(r.reconciliation) ? 'bull' : 'neutral'} dot>{r.reconciliation.replace(/_/g, ' ').toLowerCase()}</Badge>}
                      {!r.counted && r.type === 'EXPENSE' && <Badge tone="muted">Not counted</Badge>}
                      {!r.duplicate && !r.isRefund && !r.reconciliation && (r.counted || r.type !== 'EXPENSE') && <span className="text-xs text-gray-500">Recorded</span>}
                    </span>
                  </td>
                  <td data-label="Amount" className={`text-right font-mono tabular-nums font-semibold whitespace-nowrap ${r.signedAmount >= 0 ? 'text-bull' : r.type === 'EXPENSE' || r.type === 'CHARGE' ? 'text-bear' : 'text-ink'}`}>
                    {masked ? MASK : `${r.signedAmount >= 0 ? '+' : '−'}${formatINR(Math.abs(r.signedAmount))}`}
                  </td>
                </tr>
              );
            })}
          </tbody>
        </table>
      </TableScroll>

      <nav aria-label="Pagination" className="shrink-0 flex flex-wrap items-center justify-between gap-2 text-xs text-gray-500">
        <span aria-live="polite">
          Showing {(paged.page - 1) * PAGE_SIZE + 1}–{Math.min(paged.page * PAGE_SIZE, filtered.length)} of {filtered.length} transaction{filtered.length === 1 ? '' : 's'}
          {' · '}net {money(filtered.reduce((s, r) => s + r.signedAmount, 0))}
        </span>
        <span className="inline-flex items-center gap-1">
          <Button size="sm" Icon={ChevronLeft} disabled={paged.page <= 1} onClick={() => setPage(paged.page - 1)} aria-label="Previous page" />
          <span className="px-2 font-mono">{paged.page} / {paged.pages}</span>
          <Button size="sm" Icon={ChevronRight} disabled={paged.page >= paged.pages} onClick={() => setPage(paged.page + 1)} aria-label="Next page" />
        </span>
      </nav>
        </>
      )}

      <TransactionDetail
        open={!!detail}
        onClose={() => setDetail(null)}
        title={detail?.description ?? ''}
        badgeColor={detail ? categoryColor(detail.category) : 'rgb(var(--gray-500))'}
        badgeLabel={detail ? TYPE_LABEL[detail.type] : ''}
        amount={detail ? Math.abs(detail.signedAmount) : 0}
        fields={detail ? [
          { label: 'Date', value: detail.date },
          { label: 'Category', value: detail.category },
          { label: 'Merchant / payer', value: detail.merchant },
          { label: 'Account', value: detail.account === '—' ? null : detail.account },
          { label: 'Source', value: `${SOURCE_STYLE[detail.source].label}${detail.sourceId ? ` (${detail.sourceId})` : ''}` },
          { label: 'Reconciliation', value: detail.reconciliation?.replace(/_/g, ' ').toLowerCase() ?? 'Not provided by the server' },
          { label: 'Duplicate check', value: detail.duplicate ? 'Flagged as already recorded' : 'No duplicate flagged' },
          { label: 'Counted in spending', value: detail.type === 'INCOME' ? null : detail.counted ? 'Yes' : 'No — transfer, card bill or investment' },
          { label: 'Note', value: detail.note },
        ] : []}
      />
    </TabWorkspace>
  );
}
