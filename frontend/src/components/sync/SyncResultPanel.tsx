import { useState } from 'react';
import { AlertTriangle, CheckCircle, ChevronDown, ChevronUp, Lock, MinusCircle, UserX, XCircle, Zap } from 'lucide-react';
import type { GmailSyncResult } from '../../api/gmail';

function Fact({ label, value, tone }: { label: string; value: React.ReactNode; tone?: string }) {
  return (
    <div>
      <span className="text-gray-500">{label}</span>
      <div className={`font-medium ${tone ?? 'text-ink'}`}>{value}</div>
    </div>
  );
}

/** What a retry/full-resync just did: headline, reconciliation figures, and a per-email trace. */
export function SyncResultPanel({ result }: { result: GmailSyncResult }) {
  const [expandedEntry, setExpandedEntry] = useState<number | null>(null);
  const rec = result.reconciliation;

  return (
    <div className="space-y-2" aria-live="polite">
      <div className={`flex items-center gap-2 text-xs p-2.5 rounded-lg border ${
        result.imported > 0 ? 'bg-bull/5 border-bull/20 text-bull'
          : result.failed > 0 ? 'bg-bear/5 border-bear/20 text-bear'
          : 'bg-surface-hover border-surface-border text-gray-400'}`}>
        <Zap size={16} />
        <span className="font-semibold">
          {result.imported > 0 ? `${result.imported} items imported`
            : result.failed > 0 ? `${result.failed} failed` : 'No new transactions found'}
        </span>
        {result.skipped > 0 && <span className="text-gray-600">· {result.skipped} skipped</span>}
        {result.failed > 0 && result.imported > 0 && <span className="text-bear">· {result.failed} failed</span>}
      </div>

      {rec && (
        <div className={`rounded-lg border p-3 text-xs ${rec.status === 'OK' ? 'bg-bull/5 border-bull/20' : 'bg-neutral/5 border-neutral/20'}`}>
          <div className="flex items-center gap-2 mb-2">
            {rec.status === 'OK' ? <CheckCircle size={16} className="text-bull" /> : <AlertTriangle size={16} className="text-neutral" />}
            <span className="font-semibold text-ink">
              {rec.headline ?? `Reconciliation: ${rec.status === 'OK' ? 'All records accounted for' : 'Action Required'}`}
            </span>
          </div>
          <div className="grid grid-cols-2 sm:grid-cols-4 gap-2 text-2xs">
            <Fact label="Emails scanned" value={rec.emailsProcessed} />
            <Fact label="Attachments" value={rec.attachmentsProcessed} />
            <Fact label="Transactions found" value={rec.transactionsFound} />
            <Fact label="Imported" value={rec.transactionsImported} tone="text-bull" />
            <Fact label="Duplicates skipped" value={rec.duplicatesSkipped} tone="text-gray-400" />
            <Fact label="Failed" value={rec.failedImports} tone={rec.failedImports > 0 ? 'text-bear' : 'text-gray-400'} />
            {rec.eventsSeen != null && <Fact label="Events accounted for" value={`${rec.eventsAccounted} / ${rec.eventsSeen}`} />}
            {rec.eventsSeen != null && (
              <Fact label="Events unresolved" value={rec.outstandingUnresolved}
                    tone={(rec.outstandingUnresolved ?? 0) > 0 ? 'text-neutral' : 'text-gray-400'} />
            )}
            <Fact label="PDFs pending" value={rec.pdfsPending} tone={rec.pdfsPending > 0 ? 'text-neutral' : 'text-gray-400'} />
          </div>
          {rec.actionItems.length > 0 && (
            <div className="mt-2 space-y-1">
              {rec.actionItems.map((item, i) => (
                <div key={i} className="flex items-start gap-1.5 text-2xs text-neutral">
                  <AlertTriangle size={16} className="shrink-0 mt-0.5" /><span>{item}</span>
                </div>
              ))}
            </div>
          )}
        </div>
      )}

      {result.logEntries && result.logEntries.length > 0 && (
        <div className="bg-surface-hover rounded-lg p-2.5 max-h-80 overflow-y-auto">
          <div className="text-2xs text-gray-500 mb-2 font-semibold uppercase tracking-wider">Sync pipeline trace — click to expand steps</div>
          <ul className="space-y-1">
            {result.logEntries.map((entry, i) => {
              const Icon = entry.status === 'IMPORTED' ? CheckCircle : entry.status === 'FAILED' ? XCircle
                : entry.status === 'PDF_QUEUED' ? Lock : entry.status === 'EXCLUDED' ? UserX : MinusCircle;
              const color = entry.status === 'IMPORTED' ? 'text-bull' : entry.status === 'FAILED' ? 'text-bear'
                : entry.status === 'PDF_QUEUED' ? 'text-neutral' : 'text-gray-500';
              const isExpanded = expandedEntry === i;
              const hasSteps = !!entry.pipelineSteps && entry.pipelineSteps.length > 0;
              return (
                <li key={i} className="rounded bg-surface-panel/50 hover:bg-surface-panel transition-colors">
                  <button className="w-full text-left flex items-start gap-1.5 text-2xs p-1.5" aria-expanded={isExpanded}
                          onClick={() => setExpandedEntry(isExpanded ? null : i)}>
                    <Icon size={16} className={`${color} shrink-0 mt-0.5`} />
                    <div className="min-w-0 flex-1">
                      <div className="flex items-center gap-1.5 flex-wrap">
                        <span className={`font-medium ${color}`}>{entry.status}</span>
                        {entry.matchedParser && <span className="text-brand-light bg-brand/10 px-1 py-0 rounded text-2xs">{entry.matchedParser}</span>}
                        {entry.type && <span className="text-gray-600">{entry.type}</span>}
                        {entry.itemsImported > 0 && <span className="text-bull">+{entry.itemsImported}</span>}
                      </div>
                      <div className="text-gray-500 truncate">{entry.detail || entry.subject}</div>
                    </div>
                    {hasSteps && (isExpanded
                      ? <ChevronUp size={16} className="text-gray-600 shrink-0 mt-0.5" />
                      : <ChevronDown size={16} className="text-gray-600 shrink-0 mt-0.5" />)}
                  </button>
                  {isExpanded && entry.pipelineSteps && (
                    <div className="px-1.5 pb-1.5 ml-4 border-l border-surface-border">
                      <div className="text-2xs text-gray-600 mb-0.5">From: {entry.sender}</div>
                      <div className="text-2xs text-gray-600 mb-1">Subject: {entry.subject}</div>
                      {entry.pipelineSteps.map((step, si) => (
                        <div key={si} className="flex items-start gap-1 text-2xs text-gray-500 py-0.5">
                          <span className="text-gray-600 shrink-0">{si + 1}.</span><span>{step}</span>
                        </div>
                      ))}
                    </div>
                  )}
                </li>
              );
            })}
          </ul>
        </div>
      )}

      {(!result.logEntries || result.logEntries.length === 0) && result.summaries.length > 0 && (
        <ul className="space-y-0.5 px-1">
          {result.summaries.slice(0, 5).map((s, i) => (
            <li key={i} className="text-2xs text-gray-400 flex gap-1.5">
              <CheckCircle size={16} className="mt-0.5 text-bull shrink-0" />{s}
            </li>
          ))}
          {result.summaries.length > 5 && <li className="text-2xs text-gray-600">+{result.summaries.length - 5} more</li>}
        </ul>
      )}
    </div>
  );
}
