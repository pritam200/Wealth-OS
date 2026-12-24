import { useCallback, useEffect, useState } from 'react';
import type { ReactNode } from 'react';
import { Download, ExternalLink, RotateCw } from 'lucide-react';
import { statementsApi } from '../../api/statements';
import type { FailedRow, ReprocessResult, StatementDetail, TransactionsPage } from '../../api/statements';
import { errorText } from '../../utils/dates';
import { formatINRPrecise } from '../../utils/currency';
import { Badge, Button, EmptyState, LoadFailure, Skeleton, Tabs, TableScroll } from '../shared';
import { Alert } from '../shared/Alert';
import { Dialog } from '../shared/Dialog';
import { Input } from '../shared/Field';
import { DuplicateIndicator, LockedHint, ProcessingBadge, ReconciliationBadge } from './StatementBadges';
import { StatementPreview } from './StatementPreview';
import { SOURCE_LABEL, fmtDate, fmtIST, fmtPeriod, fmtSize, maskLabel } from './statementFormat';

type View = 'overview' | 'preview' | 'transactions' | 'failed';

function saveBlob(blob: Blob, filename: string) {
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = filename;
  document.body.appendChild(a);
  a.click();
  a.remove();
  setTimeout(() => URL.revokeObjectURL(url), 1000);
}

export interface StatementDrawerProps {
  statementId: number | null;
  onClose: () => void;
  /** Called after a reprocess so a surrounding list can refresh its counts and badges. */
  onChanged?: () => void;
  /** Lets the duplicates list jump to another statement. */
  onOpen?: (id: number) => void;
}

export function StatementDrawer({ statementId, onClose, onChanged, onOpen }: StatementDrawerProps) {
  const [detail, setDetail] = useState<StatementDetail | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [view, setView] = useState<View>('overview');
  const [txns, setTxns] = useState<TransactionsPage | null>(null);
  const [failedRows, setFailedRows] = useState<FailedRow[] | null>(null);
  const [tabError, setTabError] = useState<string | null>(null);
  const [password, setPassword] = useState('');
  const [institution, setInstitution] = useState('');
  const [busy, setBusy] = useState(false);
  const [result, setResult] = useState<ReprocessResult | null>(null);
  const [actionError, setActionError] = useState<string | null>(null);

  const load = useCallback(() => {
    if (statementId == null) return;
    setError(null);
    statementsApi.detail(statementId)
      .then(res => setDetail(res.data))
      .catch(e => setError(errorText(e, 'The statement could not be loaded.')));
  }, [statementId]);

  useEffect(() => {
    setDetail(null); setTxns(null); setFailedRows(null); setResult(null);
    setActionError(null); setPassword(''); setInstitution(''); setView('overview'); setTabError(null);
    load();
  }, [statementId, load]);

  useEffect(() => {
    if (statementId == null) return;
    setTabError(null);
    if (view === 'transactions' && !txns) {
      statementsApi.transactions(statementId)
        .then(res => setTxns(res.data))
        .catch(e => setTabError(errorText(e, 'The transactions could not be loaded.')));
    }
    if (view === 'failed' && !failedRows) {
      statementsApi.failedRows(statementId)
        .then(res => setFailedRows(res.data))
        .catch(e => setTabError(errorText(e, 'The failed rows could not be loaded.')));
    }
  }, [view, statementId, txns, failedRows]);

  const st = detail?.statement;

  const download = async () => {
    if (!st) return;
    setActionError(null);
    try {
      const res = await statementsApi.download(st.id);
      saveBlob(res.data, st.originalFilename ?? `statement-${st.id}`);
    } catch (e) {
      setActionError(errorText(e, 'The download failed.'));
    }
  };

  const openInTab = async () => {
    if (!st) return;
    setActionError(null);
    try {
      const res = await statementsApi.file(st.id);
      const url = URL.createObjectURL(new Blob([res.data], { type: res.data.type || 'application/octet-stream' }));
      window.open(url, '_blank', 'noopener');
      setTimeout(() => URL.revokeObjectURL(url), 60_000);
    } catch (e) {
      setActionError(errorText(e, 'The original could not be opened.'));
    }
  };

  const reprocess = async () => {
    if (!st) return;
    setBusy(true);
    setActionError(null);
    setResult(null);
    try {
      const res = await statementsApi.reprocess(st.id, {
        password: password || undefined,
        institution: institution || undefined,
      });
      setResult(res.data);
      setPassword('');
      setTxns(null);
      setFailedRows(null);
      load();
      onChanged?.();
    } catch (e) {
      setActionError(errorText(e, 'Reprocessing failed.'));
    } finally {
      setBusy(false);
    }
  };

  return (
    <Dialog
      open={statementId != null}
      onClose={onClose}
      size="xl"
      title={st ? (st.originalFilename ?? `Statement #${st.id}`) : 'Statement'}
      description={st ? `${st.typeLabel}${st.institution ? ` · ${st.institution}` : ''}${st.accountMask ? ` · ${maskLabel(st.accountMask)}` : ''}` : undefined}
      footer={st && (
        <>
          <Button Icon={ExternalLink} onClick={openInTab}>Open original</Button>
          <Button Icon={Download} onClick={download}>Download</Button>
          <Button variant="primary" onClick={onClose}>Close</Button>
        </>
      )}
    >
      {error ? <LoadFailure what="this statement" onRetry={load} />
        : !detail || !st ? <Skeleton className="h-64 w-full" />
        : (
          <div className="space-y-4">
            <div className="flex flex-wrap items-center gap-2">
              <ProcessingBadge status={st.processingStatus} />
              <ReconciliationBadge state={st.reconciliationStatus} />
              <LockedHint statement={st} />
              <DuplicateIndicator statement={st} />
              <Badge mono>{st.format}</Badge>
            </div>

            <Tabs<View>
              ariaLabel="Statement sections"
              value={view}
              onChange={setView}
              items={[
                { id: 'overview', label: 'Details' },
                { id: 'preview', label: 'Original' },
                { id: 'transactions', label: 'Extracted transactions', count: detail.linkedCount },
                { id: 'failed', label: 'Failed rows', count: st.failedCount },
              ]}
            />

            {actionError && <Alert tone="danger">{actionError}</Alert>}

            {view === 'overview' && (
              <Overview
                detail={detail}
                password={password} setPassword={setPassword}
                institution={institution} setInstitution={setInstitution}
                busy={busy} result={result} onReprocess={reprocess} onOpen={onOpen}
              />
            )}
            {view === 'preview' && <StatementPreview statement={st} onDownload={download} />}
            {view === 'transactions' && (tabError ? <LoadFailure what="the transactions" /> : <Transactions page={txns} />)}
            {view === 'failed' && (tabError ? <LoadFailure what="the failed rows" /> : <FailedRows rows={failedRows} />)}
          </div>
        )}
    </Dialog>
  );
}

function Meta({ label, children }: { label: string; children: ReactNode }) {
  return (
    <div className="min-w-0">
      <dt className="stat-label">{label}</dt>
      <dd className="text-sm text-ink truncate">{children}</dd>
    </div>
  );
}

function Overview({ detail, password, setPassword, institution, setInstitution, busy, result, onReprocess, onOpen }: {
  detail: StatementDetail;
  password: string; setPassword: (v: string) => void;
  institution: string; setInstitution: (v: string) => void;
  busy: boolean; result: ReprocessResult | null; onReprocess: () => void; onOpen?: (id: number) => void;
}) {
  const st = detail.statement;
  const locked = st.processingStatus === 'LOCKED' || st.passwordProtected;
  return (
    <div className="space-y-4">
      <dl className="grid grid-cols-2 md:grid-cols-3 gap-x-4 gap-y-3">
        <Meta label="Institution">{st.institution ?? '—'}</Meta>
        <Meta label="Account / card">{st.accountMask ? maskLabel(st.accountMask) : '—'}</Meta>
        <Meta label="Type">{st.typeLabel}</Meta>
        <Meta label="Period">{fmtPeriod(st.periodStart, st.periodEnd)}</Meta>
        <Meta label="Statement date">{fmtDate(st.statementDate)}</Meta>
        <Meta label="Imported">{fmtIST(st.importedAt)}</Meta>
        <Meta label="File name">{st.originalFilename ?? '—'}</Meta>
        <Meta label="Format and size">{st.format} · {fmtSize(st.sizeBytes)}</Meta>
        <Meta label="Source">{SOURCE_LABEL[st.source] ?? st.source}</Meta>
        <Meta label="Extracted">{st.extractedCount}</Meta>
        <Meta label="Booked / already known">{st.importedCount} / {st.duplicateCount}</Meta>
        <Meta label="Failed rows">{st.failedCount}</Meta>
      </dl>

      {st.processingNote && <Alert tone={st.processingStatus === 'FAILED' ? 'danger' : 'info'}>{st.processingNote}</Alert>}

      <div className="rounded-card border border-surface-border p-3 space-y-3">
        <div>
          <p className="text-sm font-semibold text-ink">Reprocess</p>
          <p className="text-xs text-gray-500">
            Runs the importer again on the stored original. Transactions that are already recorded are counted, not added a second time.
          </p>
        </div>
        <div className="flex flex-wrap items-end gap-2.5">
          {locked && (
            <Input
              label="PDF password" type="password" autoComplete="off" value={password}
              onChange={e => setPassword(e.target.value)} hint="Only used for this run; never stored."
            />
          )}
          {st.format !== 'PDF' && !st.institution && (
            <Input label="Institution" value={institution} onChange={e => setInstitution(e.target.value)} hint="Needed for a spreadsheet with no bank in it." />
          )}
          <Button variant="primary" Icon={RotateCw} loading={busy} onClick={onReprocess}>Reprocess</Button>
        </div>
        {result && (
          <Alert tone={result.processingStatus === 'FAILED' ? 'danger' : result.processingStatus === 'LOCKED' ? 'warning' : 'success'} title={`Result: ${result.processingStatus.toLowerCase()}`}>
            {result.extracted} extracted · {result.imported} newly booked · {result.duplicates} already recorded · {result.failed} failed.
            {result.message ? ` ${result.message}` : ''}
          </Alert>
        )}
      </div>

      <div>
        <p className="text-sm font-semibold text-ink mb-1.5">Arrivals</p>
        <p className="text-xs text-gray-500 mb-2">Every time this file reached the app is kept, even when the file itself is stored once.</p>
        <ul className="space-y-1.5">
          {detail.arrivals.map(a => (
            <li key={a.id} className="text-xs text-gray-400 rounded-lg bg-surface-hover/50 px-3 py-2">
              <span className="font-semibold text-ink">{SOURCE_LABEL[a.source] ?? a.source}</span>
              {' · '}{fmtIST(a.receivedAt ?? a.importedAt)}
              {a.sender && <> · from {a.sender}</>}
              {a.subject && <> · “{a.subject}”</>}
              {a.originalFilename && <> · {a.originalFilename}</>}
              {a.gmailMessageId && <> · message {a.gmailMessageId.slice(0, 10)}…</>}
            </li>
          ))}
        </ul>
      </div>

      {detail.duplicates.length > 0 && (
        <div>
          <p className="text-sm font-semibold text-ink mb-1.5">Possible duplicates</p>
          <ul className="space-y-1.5">
            {detail.duplicates.map(d => (
              <li key={d.id} className="flex items-center justify-between gap-2 text-xs rounded-lg bg-surface-hover/50 px-3 py-2">
                <span className="text-gray-400 min-w-0 truncate">
                  <Badge tone={d.relation === 'EXACT' ? 'neutral' : 'gold'}>{d.relation === 'EXACT' ? 'Exact' : 'Probable'}</Badge>
                  {' '}#{d.id} · {d.institution ?? '—'} {d.accountMask ? maskLabel(d.accountMask) : ''} · {fmtPeriod(d.periodStart, d.periodEnd)}
                </span>
                {onOpen && <Button size="sm" onClick={() => onOpen(d.id)}>Open</Button>}
              </li>
            ))}
          </ul>
        </div>
      )}
      <p className="text-2xs text-gray-600 font-mono break-all">SHA-256 {detail.sha256}</p>
    </div>
  );
}

function Transactions({ page }: { page: TransactionsPage | null }) {
  if (!page) return <Skeleton className="h-40 w-full" />;
  if (page.items.length === 0) {
    return <EmptyState illustration="ledger" title="No extracted transactions" description="Nothing from this file is linked to a transaction yet. Reprocess it, or check the failed rows." />;
  }
  return (
    <div className="space-y-2">
      <TableScroll className="max-h-[55vh]">
        <table className="data-table" aria-label="Extracted transactions">
          <thead>
            <tr><th>Date</th><th>Description</th><th>Kind</th><th className="text-right">Amount</th></tr>
          </thead>
          <tbody>
            {page.items.map(t => (
              <tr key={`${t.entityType}-${t.entityId}`}>
                <td className="whitespace-nowrap">{fmtDate(t.date)}</td>
                <td className="max-w-[28rem] truncate" title={t.description ?? ''}>{t.description ?? '—'}</td>
                <td className="text-xs text-gray-500">{t.entityType.toLowerCase().replace(/_/g, ' ')}</td>
                <td className="text-right font-mono">
                  {t.amount == null ? '—' : formatINRPrecise(t.amount)}
                  {t.direction && <span className="text-2xs text-gray-500 ml-1">{t.direction === 'CREDIT' || t.direction === 'IN' ? 'Cr' : 'Dr'}</span>}
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      </TableScroll>
      {page.total > page.items.length && <p className="text-2xs text-gray-600">Showing {page.items.length} of {page.total}.</p>}
    </div>
  );
}

function FailedRows({ rows }: { rows: FailedRow[] | null }) {
  if (!rows) return <Skeleton className="h-40 w-full" />;
  if (rows.length === 0) return <EmptyState illustration="inbox" title="No failed rows" description="Every row that was read from this file was either booked or recognised as already recorded." />;
  return (
    <TableScroll className="max-h-[55vh]">
      <table className="data-table" aria-label="Failed rows">
        <thead><tr><th>Row</th><th>Text</th><th>Why it failed</th></tr></thead>
        <tbody>
          {rows.map(r => (
            <tr key={r.rowIndex}>
              <td className="font-mono">{r.rowIndex}</td>
              <td className="max-w-[24rem] truncate font-mono text-xs" title={r.rawText ?? ''}>{r.rawText ?? '—'}</td>
              <td className="text-xs">{r.reason}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </TableScroll>
  );
}
