import { useCallback, useEffect, useState } from 'react';
import {
  AlertCircle, CheckCircle, ClipboardList, Edit2, FileText, Inbox, KeyRound, Loader, Lock, Mail, MinusCircle,
  Plus, RefreshCw, ShieldQuestion, Trash2, UserX, X, XCircle, ChevronDown, ChevronUp,
} from 'lucide-react';
import { gmailApi } from '../../api/gmail';
import type {
  ExcludedSender, FinancialSender, LearnedTemplate, PendingPdf, PipelineStep, ReconciliationReportDto, SavedPassword,
} from '../../api/gmail';
import { StatTile } from '../shared/StatTile';
import { errorText } from '../../utils/dates';
import { DiagnosticSection } from './DiagnosticSection';
import { formatDay, formatIst } from './format';

const count = (n: number) => <span className="pill-muted font-mono tabular-nums">{n}</span>;
const ROW = 'bg-surface-panel rounded px-2 py-1.5';

/** Encrypted passwords saved from past unlocks. Never shows the password — only replace or remove it. */
export function SavedPasswordsSection() {
  const [items, setItems] = useState<SavedPassword[] | null>(null);
  const [editId, setEditId] = useState<number | null>(null);
  const [editValue, setEditValue] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState('');

  const load = useCallback(async () => {
    try { const { data } = await gmailApi.getSavedPasswords(); setItems(data); setError(''); }
    catch { setError('Could not load the saved passwords.'); }
  }, []);
  useEffect(() => { void load(); }, [load]);

  const save = async (id: number) => {
    if (!editValue) return;
    setBusy(true);
    try { await gmailApi.updateSavedPassword(id, editValue); setEditId(null); setEditValue(''); await load(); }
    catch (e) { setError(errorText(e, 'Could not update that password.')); }
    finally { setBusy(false); }
  };

  const remove = async (id: number) => {
    try { await gmailApi.deleteSavedPassword(id); await load(); }
    catch (e) { setError(errorText(e, 'Could not delete that password.')); }
  };

  return (
    <DiagnosticSection title="Saved passwords" Icon={KeyRound} badge={items ? count(items.length) : undefined}
                       summary="Reused automatically for future statements from the same sender.">
      <p className="text-2xs text-gray-500 mb-2">
        Encrypted passwords saved after a successful statement unlock. The password itself is never shown here.
      </p>
      {!items ? (
        error ? null : <p className="text-2xs text-gray-600">Loading…</p>
      ) : items.length === 0 ? (
        <p className="text-2xs text-gray-600">No saved passwords yet — unlock a statement to save one.</p>
      ) : (
        <ul className="space-y-1.5">
          {items.map(sp => (
            <li key={sp.id} className={ROW}>
              <div className="flex items-center justify-between gap-2">
                <div className="min-w-0">
                  <span className="text-xs text-ink font-mono">{sp.providerKey}</span>
                  <span className="text-2xs text-gray-600 ml-2">last used {formatDay(sp.lastUsedAt)}</span>
                </div>
                <div className="flex items-center gap-2 shrink-0">
                  <button onClick={() => { setEditId(editId === sp.id ? null : sp.id); setEditValue(''); }}
                          className="btn-icon text-gray-600 hover:text-ink p-1" title="Update password"
                          aria-label={`Update password for ${sp.providerKey}`}><Edit2 size={20} /></button>
                  <button onClick={() => remove(sp.id)} className="btn-icon text-gray-600 hover:text-bear p-1"
                          title="Delete saved password" aria-label={`Delete saved password for ${sp.providerKey}`}><Trash2 size={20} /></button>
                </div>
              </div>
              {editId === sp.id && (
                <form className="flex items-center gap-1.5 mt-1.5" onSubmit={e => { e.preventDefault(); void save(sp.id); }}>
                  <input type="password" placeholder="New password" aria-label={`New password for ${sp.providerKey}`}
                         value={editValue} onChange={e => setEditValue(e.target.value)} className="input-field text-xs flex-1 py-1" />
                  <button type="submit" disabled={busy || !editValue} className="btn-primary text-2xs px-2.5 py-1">
                    {busy ? 'Saving…' : 'Save'}
                  </button>
                </form>
              )}
            </li>
          ))}
        </ul>
      )}
      {error && <p role="alert" className="text-2xs text-bear mt-2">{error}</p>}
    </DiagnosticSection>
  );
}

/** Only mail from banks, brokers, depositories, registrars and fund houses is read; add one that is missing. */
export function SendersReadSection() {
  const [builtIn, setBuiltIn] = useState<string[]>([]);
  const [added, setAdded] = useState<FinancialSender[]>([]);
  const [loaded, setLoaded] = useState(false);
  const [domain, setDomain] = useState('');
  const [error, setError] = useState('');
  const [adding, setAdding] = useState(false);

  const load = useCallback(async () => {
    try {
      const { data } = await gmailApi.getFinancialSenders();
      setBuiltIn(data.builtIn); setAdded(data.added); setLoaded(true);
    } catch { setError('Could not load the sender list.'); }
  }, []);
  useEffect(() => { void load(); }, [load]);

  const add = async () => {
    if (!domain.trim()) return;
    setAdding(true); setError('');
    try { await gmailApi.addFinancialSender(domain.trim()); setDomain(''); await load(); }
    catch (e) { setError(errorText(e, 'Could not add that sender.')); }
    finally { setAdding(false); }
  };

  const remove = async (id: number) => {
    try { await gmailApi.removeFinancialSender(id); await load(); }
    catch { setError('Could not remove that sender.'); }
  };

  return (
    <DiagnosticSection title="Senders read" Icon={Mail} badge={loaded ? count(builtIn.length + added.length) : undefined}
                       summary="The banks, brokers and fund houses whose mail is opened.">
      <p className="text-2xs text-gray-500 mb-2">
        Only mail from these banks, brokers, depositories, registrars and fund houses is read.
        Everything else in your inbox is never opened. Add your bank or broker if it is missing.
      </p>
      {added.length > 0 && (
        <ul className="space-y-1 mb-2">
          {added.map(s => (
            <li key={s.id} className="flex items-center justify-between gap-2 bg-surface-panel rounded px-2 py-1">
              <span className="text-xs text-ink">{s.domain}</span>
              <button onClick={() => remove(s.id)} className="btn-icon text-gray-600 hover:text-bear shrink-0 p-1"
                      title="Remove" aria-label={`Remove ${s.domain}`}><X size={20} /></button>
            </li>
          ))}
        </ul>
      )}
      <form className="flex items-center gap-1.5 mb-2" onSubmit={e => { e.preventDefault(); void add(); }}>
        <input type="text" placeholder="Sender domain or address, e.g. aubank.in" aria-label="Sender domain or address"
               value={domain} onChange={e => setDomain(e.target.value)} className="input-field text-xs flex-1 py-1" />
        <button type="submit" disabled={adding || !domain.trim()} className="btn-primary text-2xs px-2.5 py-1 shrink-0">
          <Plus size={16} /> Add
        </button>
      </form>
      {error && <p role="alert" className="text-2xs text-bear mb-2">{error}</p>}
      <p className="text-2xs text-gray-600 leading-relaxed">Built in: {builtIn.join(', ')}</p>
    </DiagnosticSection>
  );
}

/** The alert wordings learned from the extractor's reads: each reads that sender's alerts with no model call. */
export function LearnedWordingsSection() {
  const [items, setItems] = useState<LearnedTemplate[] | null>(null);
  const [error, setError] = useState('');

  const load = useCallback(async () => {
    try { const { data } = await gmailApi.getLearnedTemplates(); setItems(data); setError(''); }
    catch { setError('Could not load the learned wordings.'); }
  }, []);
  useEffect(() => { void load(); }, [load]);

  const forget = async (id: number) => {
    try { await gmailApi.forgetLearnedTemplate(id); await load(); }
    catch { setError('Could not remove that wording.'); }
  };

  const saved = (items ?? []).reduce((n, t) => n + t.timesUsed, 0);
  return (
    <DiagnosticSection title="Learned alert wordings" Icon={FileText} badge={items ? count(items.length) : undefined}
                       summary={saved > 0
                         ? <span className="text-bull">{saved} model call{saved === 1 ? '' : 's'} saved so far</span>
                         : 'Alerts read without a model call.'}>
      <p className="text-2xs text-gray-500 mb-2">
        When the model reads a bank alert correctly, its wording is kept with the amount, date and payee left blank.
        The next alert from that sender worded the same way is read from it, without the model, and checked the same way.
        Remove one if it ever reads an alert wrongly.
      </p>
      {items && items.length === 0 && <p className="text-2xs text-gray-600">Nothing learned yet.</p>}
      {items && items.length > 0 && (
        <ul className="space-y-1">
          {items.map(t => (
            <li key={t.id} className={`flex items-start justify-between gap-2 ${ROW}`}>
              <div className="min-w-0">
                <div className="text-xs text-ink">{t.senderDomain} <span className="text-gray-500">· used {t.timesUsed}×</span></div>
                {t.sample && <div className="text-2xs text-gray-500 break-words">{t.sample}</div>}
              </div>
              <button onClick={() => forget(t.id)} className="btn-icon text-gray-600 hover:text-bear shrink-0 p-1"
                      title="Forget this wording" aria-label={`Forget wording from ${t.senderDomain}`}><X size={20} /></button>
            </li>
          ))}
        </ul>
      )}
      {error && <p role="alert" className="text-2xs text-bear mt-2">{error}</p>}
    </DiagnosticSection>
  );
}

/**
 * Excludes emails belonging to someone else sharing the same inbox/broker (e.g. a parent's account)
 * from ever being auto-imported. Matched against sender + subject + body on the backend, so a client
 * code, folio number or account-holder name works as well as an address.
 */
export function ExcludedSendersSection() {
  const [items, setItems] = useState<ExcludedSender[] | null>(null);
  const [pattern, setPattern] = useState('');
  const [label, setLabel] = useState('');
  const [adding, setAdding] = useState(false);
  const [error, setError] = useState('');

  const load = useCallback(async () => {
    try { const { data } = await gmailApi.getExcludedSenders(); setItems(data); setError(''); }
    catch { setError('Could not load the excluded senders.'); }
  }, []);
  useEffect(() => { void load(); }, [load]);

  const add = async () => {
    if (!pattern.trim()) return;
    setAdding(true);
    try {
      await gmailApi.addExcludedSender(pattern.trim(), label.trim() || undefined);
      setPattern(''); setLabel(''); await load();
    } catch (e) { setError(errorText(e, 'Could not add that exclusion.')); }
    finally { setAdding(false); }
  };

  const remove = async (id: number) => {
    try { await gmailApi.removeExcludedSender(id); await load(); }
    catch { setError('Could not remove that exclusion.'); }
  };

  return (
    <DiagnosticSection title="Excluded senders" Icon={UserX} badge={items ? count(items.length) : undefined}
                       summary="Mail that is never imported — e.g. a family member's account.">
      <p className="text-2xs text-gray-500 mb-2">
        Emails matching any pattern below (sender address, client code, folio number, or name) are
        skipped entirely — never imported, never sent to AI, never queued as a PDF. Useful when a
        shared inbox also receives a parent's or family member's account emails.
      </p>
      {items && items.length > 0 && (
        <ul className="space-y-1 mb-2">
          {items.map(es => (
            <li key={es.id} className="flex items-center justify-between gap-2 bg-surface-panel rounded px-2 py-1">
              <div className="min-w-0">
                <span className="text-xs text-ink">{es.pattern}</span>
                {es.label && <span className="text-2xs text-gray-500"> · {es.label}</span>}
              </div>
              <button onClick={() => remove(es.id)} className="btn-icon text-gray-600 hover:text-bear shrink-0 p-1"
                      title="Remove" aria-label={`Remove exclusion ${es.pattern}`}><X size={20} /></button>
            </li>
          ))}
        </ul>
      )}
      <form className="flex items-center gap-1.5 flex-wrap" onSubmit={e => { e.preventDefault(); void add(); }}>
        <input type="text" placeholder="Sender, client code, folio no., or name" aria-label="Pattern to exclude"
               value={pattern} onChange={e => setPattern(e.target.value)} className="input-field text-xs flex-1 min-w-[12rem] py-1" />
        <input type="text" placeholder="Label (optional)" aria-label="Label"
               value={label} onChange={e => setLabel(e.target.value)} className="input-field text-xs w-32 py-1" />
        <button type="submit" disabled={adding || !pattern.trim()} className="btn-primary text-2xs px-2.5 py-1 shrink-0">
          <Plus size={16} /> Add
        </button>
      </form>
      {error && <p role="alert" className="text-2xs text-bear mt-2">{error}</p>}
    </DiagnosticSection>
  );
}

/**
 * The persistent, queryable reconciliation report — distinct from the one-shot panel shown right after
 * a sync. It reads the full ProcessedEmail + PendingPdf history, so it survives page loads, and every
 * Failed/Unparsed row links back to the exact source email/attachment that caused it.
 */
export function ReconciliationReportSection() {
  const [report, setReport] = useState<ReconciliationReportDto | null>(null);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const load = useCallback(async () => {
    setLoading(true); setError(null);
    try { const { data } = await gmailApi.getReconciliationReport(); setReport(data); }
    catch { setError('Could not load the reconciliation report.'); }
    setLoading(false);
  }, []);

  return (
    <DiagnosticSection title="Reconciliation report" Icon={ClipboardList} onFirstOpen={() => void load()}
                       summary="Every email that failed or went unparsed, traced to its source.">
      <div className="flex justify-end mb-2">
        <button onClick={() => void load()} disabled={loading} className="btn-ghost text-2xs px-2 py-1">
          {loading ? <Loader size={16} className="animate-spin" /> : <RefreshCw size={16} />} Refresh
        </button>
      </div>
      {loading && !report && (
        <div className="text-xs text-gray-500 flex items-center gap-1.5 py-3"><Loader size={16} className="animate-spin" /> Loading reconciliation report…</div>
      )}
      {error && <div role="alert" className="text-xs text-bear flex items-center gap-1.5"><AlertCircle size={16} /> {error}</div>}
      {report && (
        <div className="space-y-2.5">
          <div className="grid grid-cols-2 sm:grid-cols-4 gap-2">
            <StatTile label="Imported" value={String(report.imported)} Icon={CheckCircle} tone="bull" sensitive={false}
                      sub="Includes topped-up holdings — see note below" />
            <StatTile label="Failed" value={String(report.failed)} Icon={XCircle} tone="bear" sensitive={false} />
            <StatTile label="Unparsed" value={String(report.unparsed)} Icon={MinusCircle} tone="neutral" sensitive={false} />
            <StatTile label="Duplicate" value={report.duplicates == null ? 'Unknown' : String(report.duplicates)}
                      Icon={ShieldQuestion} tone="neutral" sensitive={false}
                      sub={report.duplicates == null ? 'Not determinable — see note' : undefined} />
            <StatTile label="Reconciled" value={report.reconciled == null ? 'Unknown' : String(report.reconciled)}
                      Icon={RefreshCw} tone="neutral" sensitive={false}
                      sub={report.reconciled == null ? 'Not determinable — see note' : 'Recovered by a recent fix'} />
            <StatTile label="Excluded" value={String(report.excluded)} Icon={UserX} tone="neutral" sensitive={false}
                      sub="Intentional — not a gap" />
            <StatTile label="Not financial" value={String(report.notFinancial ?? 0)} Icon={MinusCircle} tone="neutral" sensitive={false}
                      sub="Read in full, no transaction" />
            <StatTile label="PDFs awaiting password" value={String(report.pdfsAwaitingPassword)}
                      Icon={Lock} tone="gold" sensitive={false} />
            <StatTile label="Generated (IST)" value={formatIst(report.generatedAt)} Icon={Inbox} tone="neutral" sensitive={false} />
          </div>

          <div className="bg-surface-hover rounded-lg p-2.5 space-y-1.5 text-2xs text-gray-500">
            <p><span className="text-gray-300 font-medium">Updated</span> — {report.updatedNote}</p>
            <p><span className="text-gray-300 font-medium">Duplicate</span> — {report.duplicatesNote}</p>
            <p><span className="text-gray-300 font-medium">Reconciled</span> — {report.reconciledNote}</p>
          </div>

          <div>
            <div className="text-2xs text-gray-500 mb-1.5 font-semibold uppercase tracking-wider">
              Failed / Unparsed — traced to source ({report.details.length})
            </div>
            {report.details.length === 0 ? (
              <p className="text-xs text-gray-600 py-2">Nothing failed or went unparsed.</p>
            ) : (
              <div className="max-h-80 overflow-y-auto space-y-1">
                {report.details.map((d, i) => (
                  <div key={`${d.gmailMessageId}-${i}`} className="bg-surface-hover rounded p-2 text-2xs">
                    <div className="flex items-center gap-1.5 flex-wrap">
                      <span className={d.status === 'Failed' ? 'text-bear font-medium' : 'text-gray-400 font-medium'}>{d.status}</span>
                      <span className="text-gray-600 bg-surface-panel/60 px-1 py-0 rounded">{d.source}</span>
                      {d.matchedParser && <span className="text-brand-light bg-brand/10 px-1 py-0 rounded">{d.matchedParser}</span>}
                      {d.processedAt && <span className="text-gray-600">{formatIst(d.processedAt)}</span>}
                    </div>
                    <div className="text-gray-300 truncate mt-0.5">
                      {d.subject ?? <span className="text-gray-600 italic">subject not recorded</span>}
                    </div>
                    <div className="text-gray-600 truncate">{d.sender}</div>
                    {d.reason && <div className="text-gray-500 mt-0.5">{d.reason}</div>}
                    <div className="text-gray-600 mt-0.5">Gmail message: {d.gmailMessageId}</div>
                  </div>
                ))}
              </div>
            )}
          </div>
        </div>
      )}
    </DiagnosticSection>
  );
}

const STEP_LABELS: Record<string, string> = {
  email_detected: 'Email Detected',
  attachment_detected: 'Attachment Detected',
  password_found: 'Password Found',
  pdf_downloaded: 'PDF Downloaded',
  pdf_unlocked: 'PDF Unlocked',
  parser_tried: 'Parser Attempted',
  trades_extracted: 'Trades Extracted',
  holdings_updated: 'Holdings Updated',
  dashboard_updated: 'Dashboard Updated',
};

const STATUS_BADGE: Record<string, string> = {
  IMPORTED: 'bg-bull/15 text-bull',
  IN_REVIEW: 'bg-neutral/15 text-neutral',
  NO_TRANSACTION: 'bg-gray-500/15 text-gray-400',
  FAILED: 'bg-bear/15 text-bear',
  NEEDS_PASSWORD: 'bg-neutral/15 text-neutral',
  PASSWORD_FAILED: 'bg-neutral/15 text-neutral',
  DISMISSED: 'bg-gray-500/15 text-gray-400',
};

function parseSteps(raw: string | null): PipelineStep[] {
  if (!raw) return [];
  try { return JSON.parse(raw); } catch { return []; }
}

function StepIcon({ status }: { status: string }) {
  if (status === 'OK') return <CheckCircle size={16} className="text-bull shrink-0" />;
  if (status === 'FAIL' || status === 'ERROR') return <XCircle size={16} className="text-bear shrink-0" />;
  if (status === 'EMPTY') return <MinusCircle size={16} className="text-neutral shrink-0" />;
  return <MinusCircle size={16} className="text-gray-500 shrink-0" />;
}

function DebugRow({ pdf, expanded, onToggle }: { pdf: PendingPdf; expanded: boolean; onToggle: () => void }) {
  const steps = parseSteps(pdf.pipelineSteps);
  return (
    <div className="bg-surface-hover rounded-lg border border-surface-border/50">
      <button onClick={onToggle} aria-expanded={expanded} className="w-full flex items-center gap-2 p-2.5 text-left">
        <div className="min-w-0 flex-1">
          <div className="flex items-center gap-2 mb-0.5 flex-wrap">
            <span className={`px-1.5 py-0.5 rounded text-2xs font-semibold ${STATUS_BADGE[pdf.status] ?? 'bg-surface-hover text-gray-400'}`}>{pdf.status}</span>
            <span className="text-2xs text-gray-500 truncate">{pdf.filename}</span>
            {pdf.tradesExtracted != null && (
              <span className="text-2xs text-gray-500">{pdf.tradesExtracted} found / {pdf.tradesImported ?? 0} imported</span>
            )}
          </div>
          <div className="text-xs text-gray-300 truncate">{pdf.subject}</div>
          <div className="text-2xs text-gray-600">{pdf.sender} · {formatIst(pdf.createdAt)}</div>
        </div>
        {expanded ? <ChevronUp size={16} className="text-gray-500 shrink-0" /> : <ChevronDown size={16} className="text-gray-500 shrink-0" />}
      </button>
      {expanded && (
        <div className="px-2.5 pb-2.5 space-y-2 border-t border-surface-border/30 pt-2">
          {steps.length > 0 ? (
            <div className="space-y-1">
              {steps.map((s, i) => (
                <div key={i} className="flex items-start gap-1.5 text-2xs">
                  <StepIcon status={s.status} />
                  <span className="text-gray-400 w-28 shrink-0">{STEP_LABELS[s.step] || s.step}</span>
                  <span className={s.status === 'OK' ? 'text-gray-300' : s.status === 'FAIL' || s.status === 'ERROR' ? 'text-bear' : 'text-neutral'}>
                    {s.detail}
                  </span>
                </div>
              ))}
            </div>
          ) : (
            <p className="text-2xs text-gray-600">
              {pdf.status === 'NEEDS_PASSWORD'
                ? 'Waiting for password — no pipeline steps recorded yet.'
                : 'No pipeline steps recorded for this entry.'}
            </p>
          )}
          {pdf.resultSummary && <div className="text-2xs text-gray-500 bg-surface rounded p-1.5 mt-1">{pdf.resultSummary}</div>}
          {pdf.textSnippet && (
            <details className="text-2xs">
              <summary className="text-gray-600 cursor-pointer hover:text-gray-400">
                PDF text snippet ({pdf.textSnippet.length} chars shown)
              </summary>
              <pre className="mt-1 text-gray-500 bg-surface rounded p-1.5 overflow-x-auto whitespace-pre-wrap max-h-32 overflow-y-auto font-mono text-[10px]">
                {pdf.textSnippet}
              </pre>
            </details>
          )}
        </div>
      )}
    </div>
  );
}

/** Every PDF attachment the sync saw, with the pipeline step-by-step — for working out why a note didn't import. */
export function ContractNoteDebugSection() {
  const [items, setItems] = useState<PendingPdf[] | null>(null);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState('');
  const [expanded, setExpanded] = useState<number | null>(null);

  const load = useCallback(async () => {
    setLoading(true); setError('');
    try { const { data } = await gmailApi.getContractNoteDebug(); setItems(data); }
    catch { setError('Could not load the contract note pipeline data.'); }
    setLoading(false);
  }, []);

  return (
    <DiagnosticSection title="Contract note debug view" Icon={FileText} onFirstOpen={() => void load()}
                       summary="Step-by-step pipeline for each PDF attachment.">
      <div className="flex justify-end mb-2">
        <button onClick={() => void load()} disabled={loading} className="btn-ghost text-2xs px-2 py-1">
          {loading ? <Loader size={16} className="animate-spin" /> : <RefreshCw size={16} />} Refresh
        </button>
      </div>
      {loading && !items && (
        <div className="text-xs text-gray-500 flex items-center gap-1.5 py-3"><Loader size={16} className="animate-spin" /> Loading contract note pipeline data…</div>
      )}
      {error && <div role="alert" className="text-xs text-bear flex items-center gap-1.5"><AlertCircle size={16} /> {error}</div>}
      {items && items.length === 0 && <p className="text-xs text-gray-600 py-3">No PDF attachments detected from any emails yet.</p>}
      {items && items.length > 0 && (
        <div className="space-y-1.5 max-h-96 overflow-y-auto">
          {items.map(pdf => (
            <DebugRow key={pdf.id} pdf={pdf} expanded={expanded === pdf.id} onToggle={() => setExpanded(expanded === pdf.id ? null : pdf.id)} />
          ))}
        </div>
      )}
    </DiagnosticSection>
  );
}
