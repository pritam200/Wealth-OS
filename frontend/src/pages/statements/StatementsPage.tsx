import { useEffect, useMemo, useState } from 'react';
import { ChevronLeft, ChevronRight, RefreshCw, Upload, DatabaseBackup, FileText } from 'lucide-react';
import { statementsApi } from '../../api/statements';
import type { BackfillResult, ProcessingStatus, StatementType } from '../../api/statements';
import { useCachedQuery } from '../../data/useCachedQuery';
import { errorText } from '../../utils/dates';
import { Button, EmptyState, LoadFailure, SkeletonTable, StickyToolbar, TabWorkspace } from '../../components/shared';
import { Alert } from '../../components/shared/Alert';
import { SearchInput, Select } from '../../components/shared/Field';
import { StatementDrawer } from '../../components/statements/StatementDrawer';
import { StatementUploadDialog } from '../../components/statements/StatementUploadDialog';
import { StatementsTable } from '../../components/statements/StatementsTable';
import { PROCESSING, TYPE_OPTIONS } from '../../components/statements/statementFormat';

const PAGE_SIZE = 20;
const NO_INSTITUTIONS: string[] = [];

/** Every statement the app has received or been given, with the original kept and viewable. */
export function StatementsPage() {
  const [q, setQ] = useState('');
  const [debouncedQ, setDebouncedQ] = useState('');
  const [type, setType] = useState<StatementType | ''>('');
  const [year, setYear] = useState<number | ''>('');
  const [institution, setInstitution] = useState('');
  const [status, setStatus] = useState<ProcessingStatus | ''>('');
  const [page, setPage] = useState(0);
  const [openId, setOpenId] = useState<number | null>(null);
  const [uploadOpen, setUploadOpen] = useState(false);
  const [notice, setNotice] = useState<{ tone: 'success' | 'warning' | 'danger'; text: string } | null>(null);
  const [backfilling, setBackfilling] = useState(false);
  const [backfill, setBackfill] = useState<BackfillResult | null>(null);

  useEffect(() => {
    const t = setTimeout(() => { setDebouncedQ(q.trim()); setPage(0); }, 300);
    return () => clearTimeout(t);
  }, [q]);

  const years = useMemo(() => {
    const now = new Date().getFullYear();
    return Array.from({ length: 8 }, (_, i) => now - i);
  }, []);

  const params = { q: debouncedQ, type, year, institution, status, page, size: PAGE_SIZE };
  const listQ = useCachedQuery(`statements:list:${JSON.stringify(params)}`, () => statementsApi.list(params).then(r => r.data), { keepPrevious: true });
  const data = listQ.data;
  const failed = listQ.error !== null;
  const loading = listQ.isLoading || listQ.isFetching;
  const reloadList = listQ.reload;
  const load = () => { void reloadList(); };

  const institutionsQ = useCachedQuery('statements:institutions', () => statementsApi.institutions().then(r => r.data.institutions), { staleTime: 120_000 });
  const institutions = institutionsQ.data ?? NO_INSTITUTIONS;
  const reloadInstitutions = institutionsQ.reload;
  const loadInstitutions = () => { void reloadInstitutions(); };

  const onFilter = <T,>(set: (v: T) => void) => (v: T) => { set(v); setPage(0); };

  const runBackfill = async () => {
    setBackfilling(true);
    setBackfill(null);
    try {
      const res = await statementsApi.backfill(false);
      setBackfill(res.data);
      load();
      loadInstitutions();
    } catch (e) {
      setNotice({ tone: 'danger', text: errorText(e, 'Could not look for stored originals.') });
    } finally {
      setBackfilling(false);
    }
  };

  const filtered = !!(debouncedQ || type || year || institution || status);

  return (
    <TabWorkspace fill>
      <StickyToolbar
        Icon={FileText}
        title="Statements"
        actions={(
          <>
            <Button size="sm" Icon={RefreshCw} onClick={load} aria-label="Refresh statements" />
            <Button size="sm" Icon={DatabaseBackup} loading={backfilling} onClick={runBackfill}>Find originals</Button>
            <Button size="sm" variant="primary" Icon={Upload} onClick={() => setUploadOpen(true)}>Upload</Button>
          </>
        )}
        below={
          <div className="flex flex-wrap items-center gap-2 pb-2">
            <SearchInput
              label="Search" hideLabel placeholder="Search file, bank or account"
              value={q} onChange={e => setQ(e.target.value)} className="w-full sm:w-72 shrink-0"
            />
            <Select label="Type" hideLabel value={type} onChange={e => onFilter(setType)(e.target.value as StatementType | '')} aria-label="Type" className="w-[calc(50%-0.25rem)] sm:w-32 shrink-0">
              <option value="">All types</option>
              {TYPE_OPTIONS.map(o => <option key={o.value} value={o.value}>{o.label}</option>)}
            </Select>
            <Select label="Year" hideLabel value={year} onChange={e => onFilter(setYear)(e.target.value ? Number(e.target.value) : '')} aria-label="Year" className="w-[calc(50%-0.25rem)] sm:w-28 shrink-0">
              <option value="">All years</option>
              {years.map(y => <option key={y} value={y}>{y}</option>)}
            </Select>
            <Select label="Institution" hideLabel value={institution} onChange={e => onFilter(setInstitution)(e.target.value)} aria-label="Institution" className="w-[calc(50%-0.25rem)] sm:w-36 shrink-0">
              <option value="">All institutions</option>
              {institutions.map(i => <option key={i} value={i}>{i}</option>)}
            </Select>
            <Select label="Status" hideLabel value={status} onChange={e => onFilter(setStatus)(e.target.value as ProcessingStatus | '')} aria-label="Status" className="w-[calc(50%-0.25rem)] sm:w-32 shrink-0">
              <option value="">Any status</option>
              {Object.entries(PROCESSING).map(([k, v]) => <option key={k} value={k}>{v.label}</option>)}
            </Select>
          </div>
        }
      />

      {notice && <Alert tone={notice.tone} action={<Button size="sm" variant="ghost" onClick={() => setNotice(null)}>Dismiss</Button>}>{notice.text}</Alert>}
      {backfill && (
        <Alert tone="info" title="Stored originals checked" action={<Button size="sm" variant="ghost" onClick={() => setBackfill(null)}>Dismiss</Button>}>
          {backfill.storedFromForwardedMail + backfill.storedFromGmail} added
          ({backfill.storedFromForwardedMail} from forwarded mail, {backfill.storedFromGmail} from Gmail),
          {' '}{backfill.alreadyStored} already stored, {backfill.originalsUnavailable} could not be recovered.
          {backfill.notes.length > 0 && <ul className="list-disc pl-4 mt-1">{backfill.notes.map(n => <li key={n}>{n}</li>)}</ul>}
        </Alert>
      )}

      {loading && !data ? <SkeletonTable rows={8} cols={6} />
        : failed ? <LoadFailure what="your statements" onRetry={load} />
        : !data || data.items.length === 0 ? (
          <EmptyState
            illustration={filtered ? 'search' : 'ledger'}
            title={filtered ? 'No statements match these filters' : 'No statements yet'}
            description={filtered
              ? 'Clear a filter or change the search.'
              : 'Statements arrive from Gmail sync and from uploads. Upload one now, or look for originals the app already holds.'}
            action={!filtered && <Button variant="primary" Icon={Upload} onClick={() => setUploadOpen(true)}>Upload statement</Button>}
          />
        ) : (
          <>
            <StatementsTable items={data.items} onOpen={setOpenId} className="flex-1 min-h-0 !max-h-none overscroll-contain focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-brand/60" />
            <div className="shrink-0 flex items-center justify-between text-xs text-gray-500">
              <span>{data.total} statement{data.total === 1 ? '' : 's'} · page {data.page + 1} of {Math.max(1, data.totalPages)}</span>
              <span className="flex gap-1">
                <Button size="sm" Icon={ChevronLeft} disabled={page === 0 || loading} onClick={() => setPage(p => Math.max(0, p - 1))}>Previous</Button>
                <Button size="sm" disabled={page + 1 >= data.totalPages || loading} onClick={() => setPage(p => p + 1)}>
                  Next <ChevronRight size={16} aria-hidden />
                </Button>
              </span>
            </div>
          </>
        )}

      <StatementDrawer
        statementId={openId}
        onClose={() => setOpenId(null)}
        onChanged={load}
        onOpen={setOpenId}
      />
      <StatementUploadDialog
        open={uploadOpen}
        onClose={() => setUploadOpen(false)}
        onUploaded={res => {
          setUploadOpen(false);
          setNotice({ tone: res.exactDuplicate ? 'warning' : 'success', text: res.message });
          load();
          loadInstitutions();
          setOpenId(res.statement.statement.id);
        }}
      />
    </TabWorkspace>
  );
}
