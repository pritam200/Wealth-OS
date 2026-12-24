import { useCallback, useEffect, useState } from 'react';
import { AlertTriangle, CheckCircle2, CopyX, FileSearch, Inbox, Lock, Mail, RefreshCw } from 'lucide-react';
import { gmailApi } from '../../api/gmail';
import type { ReconciliationReportDto } from '../../api/gmail';
import { LoadFailure } from '../shared/LoadFailure';
import { formatIst } from './format';

/** One figure per pipeline stage. `—` where the backend reports the value as undeterminable
 *  rather than zero, so an unknown is never displayed as a confident count. */
function StatCell({ label, value, Icon, tone, hint }: {
  label: string; value: number | string | null; Icon: React.ElementType;
  tone?: 'bull' | 'bear' | 'neutral' | 'muted'; hint?: string;
}) {
  const color = tone === 'bull' ? 'text-bull' : tone === 'bear' ? 'text-bear'
    : tone === 'neutral' ? 'text-neutral' : 'text-gray-200';
  return (
    <div className="rounded-xl border border-surface-border bg-surface-hover/40 p-3" title={hint}>
      <div className="flex items-center gap-1.5 mb-1.5">
        <Icon size={16} className="text-gray-600 shrink-0" />
        <span className="stat-label truncate">{label}</span>
      </div>
      <div className={`text-lg font-mono tabular-nums font-bold ${color}`}>{value == null ? '—' : value}</div>
    </div>
  );
}

/**
 * What the last syncs did, read from the persistent reconciliation report so it survives page
 * loads rather than only reflecting the last sync response.
 */
export function SyncSummary({ pendingReview, refreshKey }: { pendingReview: number; refreshKey?: number }) {
  const [report, setReport] = useState<ReconciliationReportDto | null>(null);
  const [loading, setLoading] = useState(true);
  const [failed, setFailed] = useState(false);

  const load = useCallback(() => {
    setFailed(false);
    return gmailApi.getReconciliationReport()
      .then(r => setReport(r.data))
      .catch(() => setFailed(true))
      .finally(() => setLoading(false));
  }, []);

  useEffect(() => { void load(); }, [load, refreshKey]);

  if (loading) return <div className="card animate-pulse h-28 bg-surface-hover" />;
  if (failed) return <LoadFailure what="the sync summary" onRetry={() => void load()} />;
  if (!report) return null;

  const scanned = report.imported + report.failed + report.unparsed + report.excluded;

  return (
    <section aria-label="Sync summary" className="rounded-xl border border-surface-border bg-surface-card/40 p-3">
      <div className="flex items-center justify-between gap-2 mb-2.5 flex-wrap">
        <h3 className="text-xs font-semibold text-ink flex items-center gap-1.5"><Mail size={16} className="text-brand-light" /> Sync summary</h3>
        <span className="text-2xs text-gray-500 flex items-center gap-1.5">
          Report generated {formatIst(report.generatedAt)}
          <button onClick={() => void load()} className="btn-icon p-1" title="Refresh" aria-label="Refresh sync summary"><RefreshCw size={20} /></button>
        </span>
      </div>

      <div className="grid grid-cols-2 md:grid-cols-3 lg:grid-cols-6 gap-2">
        <StatCell label="Scanned" value={scanned} Icon={Mail} hint="Emails processed and recorded in sync history" />
        <StatCell label="Imported" value={report.imported} Icon={CheckCircle2} tone="bull" />
        <StatCell label="Duplicates" value={report.duplicates} Icon={CopyX} tone="muted" hint={report.duplicatesNote} />
        <StatCell label="Unparsed" value={report.unparsed} Icon={FileSearch}
                  tone={report.unparsed > 0 ? 'neutral' : 'muted'} hint="Financial emails no parser could read" />
        <StatCell label="Needs review" value={pendingReview} Icon={Inbox}
                  tone={pendingReview > 0 ? 'neutral' : 'muted'} hint="Uncertain extractions waiting on your decision" />
        <StatCell label="Failed" value={report.failed} Icon={AlertTriangle} tone={report.failed > 0 ? 'bear' : 'muted'} />
      </div>

      {(report.notFinancial ?? 0) > 0 && (
        <p className="mt-2.5 text-2xs text-gray-500">
          <span className="font-mono tabular-nums">{report.notFinancial}</span> emails were read in full and hold no
          transaction (newsletters, OTPs, social and job mail) — not counted as unparsed.
        </p>
      )}
      {report.pdfsAwaitingPassword > 0 && (
        <p className="mt-2.5 flex items-center gap-2 text-2xs text-neutral">
          <Lock size={16} />
          <span><span className="font-mono tabular-nums">{report.pdfsAwaitingPassword}</span> statement PDF(s) still locked — unlock them in the Locked statements tab.</span>
        </p>
      )}
      <p className="text-2xs text-gray-600 mt-3">
        Failed imports are retried automatically on the next sync, so a transient error no longer drops an email
        permanently. Duplicates are refused by content fingerprint — re-syncing or forwarding the same alert cannot
        double-book a transaction.
      </p>
    </section>
  );
}
