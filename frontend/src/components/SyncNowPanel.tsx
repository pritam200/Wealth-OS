import { RefreshCw, CheckCircle2, AlertTriangle, Clock } from 'lucide-react';
import type { SyncJob } from '../api/gmail';

/** The job's status as a pill, or null before any job has been queued. */
export function SyncStatusPill({ job }: { job: SyncJob | null }) {
  if (!job) return null;
  switch (job.status) {
    case 'QUEUED':    return <span className="pill-muted"><Clock size={16} /> Queued</span>;
    case 'RUNNING':   return <span className="pill-info"><RefreshCw size={16} className="animate-spin" /> Running</span>;
    case 'SUCCEEDED': return <span className="pill-bull"><CheckCircle2 size={16} /> Done</span>;
    case 'PARTIAL_SUCCESS': return <span className="pill-neutral"><AlertTriangle size={16} /> Done, some emails failed</span>;
    case 'RECONCILIATION_REQUIRED': return <span className="pill-neutral"><AlertTriangle size={16} /> Done, needs your attention</span>;
    case 'FAILED':    return <span className="pill-bear"><AlertTriangle size={16} /> Failed</span>;
    default:          return <span className="pill-muted">{job.status}</span>;
  }
}

/**
 * Live progress of a queued sync.
 *
 * The status shown is the job's server-side state, so closing the tab or losing the connection
 * doesn't abandon the work — it keeps running on the worker and the next load picks the outcome
 * back up from sync history.
 */
export function SyncNowPanel({ job, running, progress, error }: {
  job: SyncJob | null; running: boolean; progress: number | null; error: string;
}) {
  const showBar = !!job && (job.itemsTotal ?? 0) > 0;
  const showSummary = !!job && !running && job.status !== 'FAILED' && !!job.resultSummary;
  // An attempt count above 1 means it failed and was retried — worth surfacing rather than hiding,
  // since a silently-retrying sync looks identical to a slow one.
  const retrying = running && !!job && (job.attempts ?? 0) > 1;
  if (!showBar && !showSummary && !retrying && !error) return null;

  return (
    <div className="mt-3 space-y-1.5" aria-live="polite">
      {showBar && job && (
        <div>
          <div className="flex items-center justify-between text-2xs text-gray-500 mb-1">
            <span>
              <span className="font-mono tabular-nums">{job.itemsProcessed ?? 0}</span>
              {' / '}
              <span className="font-mono tabular-nums">{job.itemsTotal}</span> messages
            </span>
            {progress != null && <span className="font-mono tabular-nums">{progress.toFixed(0)}%</span>}
          </div>
          <div className="w-full h-1.5 rounded-full bg-surface-hover overflow-hidden" role="progressbar"
               aria-label="Sync progress" aria-valuemin={0} aria-valuemax={100} aria-valuenow={Math.round(progress ?? 0)}>
            <div className="h-full rounded-full bg-brand transition-all" style={{ width: `${progress ?? 0}%` }} />
          </div>
        </div>
      )}
      {showSummary && <p className="text-2xs text-gray-500 font-mono">{job!.resultSummary}</p>}
      {retrying && (
        <p className="text-2xs text-neutral">
          Retry <span className="font-mono tabular-nums">{job!.attempts}</span> — a previous attempt failed and was requeued.
        </p>
      )}
      {error && (
        <p role="alert" className="text-2xs text-bear flex items-start gap-1.5">
          <AlertTriangle size={16} className="shrink-0 mt-0.5" /> {error}
        </p>
      )}
    </div>
  );
}
