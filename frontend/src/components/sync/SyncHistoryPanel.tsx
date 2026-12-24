import { useEffect, useState } from 'react';
import { CheckCircle, Loader, MinusCircle, UserX, X, XCircle } from 'lucide-react';
import { gmailApi } from '../../api/gmail';
import type { ProcessedEmailEntry } from '../../api/gmail';
import { formatIst } from './format';

/** Which parser matched each email, and why anything was skipped or failed. */
export function SyncHistoryPanel({ onClose }: { onClose: () => void }) {
  const [history, setHistory] = useState<ProcessedEmailEntry[] | null>(null);
  const [error, setError] = useState('');
  const [excludeMsg, setExcludeMsg] = useState('');

  useEffect(() => {
    let live = true;
    gmailApi.getHistory(100)
      .then(({ data }) => { if (live) setHistory(data); })
      .catch(() => { if (live) setError('Could not load the sync history.'); });
    return () => { live = false; };
  }, []);

  const exclude = async (sender: string) => {
    try { await gmailApi.addExcludedSender(sender); setExcludeMsg(`Excluded ${sender} — its mail will no longer be imported.`); }
    catch { setExcludeMsg(`Could not exclude ${sender}.`); }
  };

  return (
    <section aria-label="Sync history" className="mt-3 bg-surface-hover rounded-lg p-2.5">
      <div className="row-split mb-1.5">
        <h4 className="text-xs font-semibold text-ink">Sync history <span className="text-2xs text-gray-500 font-normal">· times in IST</span></h4>
        <button onClick={onClose} className="btn-icon p-1" aria-label="Close sync history"><X size={20} /></button>
      </div>
      {excludeMsg && <p role="status" className="text-2xs text-gray-400 mb-1.5">{excludeMsg}</p>}
      <div className="max-h-72 overflow-y-auto">
        {error ? <p role="alert" className="text-xs text-bear py-1">{error}</p>
          : !history ? <div className="flex items-center gap-2 text-xs text-gray-500 py-2"><Loader size={16} className="animate-spin" /> Loading sync history…</div>
          : history.length === 0 ? <p className="text-xs text-gray-600 py-1">No sync history yet — click "Sync now" first.</p>
          : (
            <ul className="space-y-1.5">
              {history.map(h => {
                const Icon = h.status === 'IMPORTED' ? CheckCircle : h.status === 'FAILED' ? XCircle : MinusCircle;
                const color = h.status === 'IMPORTED' ? 'text-bull' : h.status === 'FAILED' ? 'text-bear' : 'text-gray-500';
                return (
                  <li key={h.id} className="flex items-start gap-1.5 text-2xs">
                    <Icon size={16} className={`${color} shrink-0 mt-0.5`} />
                    <div className="min-w-0 flex-1">
                      <span className={color}>{h.status}</span>
                      {h.matchedParser && <span className="text-gray-600"> · {h.matchedParser}</span>}
                      <span className="text-gray-600"> · {h.type}</span>
                      <span className="text-gray-600"> · {formatIst(h.processedAt)}</span>
                      {h.resultSummary && <div className="text-gray-500 truncate">{h.resultSummary}</div>}
                    </div>
                    {h.sender && (
                      <button onClick={() => exclude(h.sender!)} className="btn-icon text-gray-600 hover:text-bear shrink-0 p-1"
                              title={`Exclude sender: ${h.sender}`} aria-label={`Exclude sender ${h.sender}`}>
                        <UserX size={20} />
                      </button>
                    )}
                  </li>
                );
              })}
            </ul>
          )}
      </div>
    </section>
  );
}
