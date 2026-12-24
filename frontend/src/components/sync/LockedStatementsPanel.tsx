import { useMemo, useState } from 'react';
import { CheckCircle2, ChevronDown, ChevronUp, FileLock2, HelpCircle, KeyRound, Loader, Lock, MinusCircle, Users, X, XCircle } from 'lucide-react';
import { gmailApi } from '../../api/gmail';
import type { PendingPdf } from '../../api/gmail';
import { portfolioApi } from '../../api/portfolio';
import { LoadFailure } from '../shared/LoadFailure';
import { formatIst } from './format';
import { groupFamilyStatements, groupLockedStatements, unlockGroup, UNKNOWN_HINT_TEXT } from './lockedGrouping';
import type { LockedGroup, UnlockOutcome } from './lockedGrouping';
import type { PendingPdfsController } from './usePendingPdfs';

const FILES_SHOWN = 3;

const OUTCOME_STYLE: Record<UnlockOutcome['state'], { Icon: typeof CheckCircle2; cls: string }> = {
  unlocked: { Icon: CheckCircle2, cls: 'text-bull' },
  wrong: { Icon: XCircle, cls: 'text-bear' },
  error: { Icon: XCircle, cls: 'text-bear' },
  skipped: { Icon: MinusCircle, cls: 'text-gray-500' },
};

function FileRow({ pdf, outcome, onDismiss }: { pdf: PendingPdf; outcome?: UnlockOutcome; onDismiss: () => void }) {
  const style = outcome ? OUTCOME_STYLE[outcome.state] : null;
  return (
    <li className="flex items-start gap-2 rounded-lg bg-surface-hover/60 px-2.5 py-2">
      <FileLock2 size={16} className="text-gray-500 mt-0.5 shrink-0" />
      <div className="min-w-0 flex-1">
        <div className="text-xs text-ink truncate" title={pdf.filename}>{pdf.filename}</div>
        <div className="text-2xs text-gray-500 truncate" title={pdf.subject}>
          {pdf.subject} · <span>{formatIst(pdf.createdAt)}</span>
        </div>
        {pdf.status === 'PASSWORD_FAILED' && !outcome && (
          <div className="text-2xs text-bear mt-0.5">Saved password failed — enter the current one above.</div>
        )}
        {outcome && style && (
          <div className={`text-2xs mt-0.5 flex items-start gap-1 ${style.cls}`} role="status">
            <style.Icon size={16} className="mt-0.5 shrink-0" /> <span>{outcome.message}</span>
          </div>
        )}
      </div>
      <button onClick={onDismiss} className="btn-icon text-gray-600 hover:text-bear shrink-0 p-1" title="Dismiss this statement"
              aria-label={`Dismiss ${pdf.filename}`}>
        <X size={20} />
      </button>
    </li>
  );
}

export interface UnlockRun {
  id: number;
  senderName: string;
  summary: string;
  rows: { id: number; filename: string; outcome: UnlockOutcome }[];
}

function RunResult({ run, onClose }: { run: UnlockRun; onClose: () => void }) {
  return (
    <section aria-label={`Result for ${run.senderName}`} className="rounded-xl border border-brand/30 bg-brand/5 p-3">
      <div className="flex items-center justify-between gap-2">
        <h4 className="text-xs font-semibold text-ink">{run.senderName}: {run.summary}</h4>
        <button onClick={onClose} className="btn-icon p-1" aria-label={`Dismiss result for ${run.senderName}`}><X size={20} /></button>
      </div>
      <ul className="mt-1.5 space-y-1">
        {run.rows.map(r => {
          const { Icon, cls } = OUTCOME_STYLE[r.outcome.state];
          return (
            <li key={r.id} className={`text-2xs flex items-start gap-1.5 ${cls}`}>
              <Icon size={16} className="mt-0.5 shrink-0" />
              <span className="min-w-0"><span className="text-ink break-all">{r.filename}</span> — {r.outcome.message}</span>
            </li>
          );
        })}
      </ul>
    </section>
  );
}

function GroupCard({ group, outcomes, onUnlocked, onRun, reload, setOutcome }: {
  group: LockedGroup;
  outcomes: Record<number, UnlockOutcome>;
  onUnlocked: () => void;
  onRun: (run: Omit<UnlockRun, 'id'>) => void;
  reload: () => Promise<unknown>;
  setOutcome: (id: number, o: UnlockOutcome) => void;
}) {
  const [password, setPassword] = useState('');
  const [busy, setBusy] = useState(false);
  const [showAll, setShowAll] = useState(false);
  const [summary, setSummary] = useState('');
  const count = group.items.length;
  const files = showAll ? group.items : group.items.slice(0, FILES_SHOWN);
  const inputId = `pw-${group.key.replace(/[^a-z0-9]/gi, '-')}`;

  const run = async () => {
    if (!password || busy) return;
    setBusy(true); setSummary('');
    const names = new Map(group.items.map(p => [p.id, p.filename]));
    const rows: UnlockRun['rows'] = [];
    const res = await unlockGroup(
      group.items.map(p => p.id),
      async id => (await gmailApi.unlockPdf(id, password)).data,
      (id, outcome) => { setOutcome(id, outcome); rows.push({ id, filename: names.get(id) ?? String(id), outcome }); },
    );
    const text =
      `${res.unlocked} of ${count} unlocked` +
      (res.failed ? `, ${res.failed} failed` : '') + (res.skipped ? `, ${res.skipped} not tried` : '') + '.';
    setSummary(text);
    onRun({ senderName: group.senderName, summary: text, rows });
    if (res.unlocked > 0) {
      setPassword('');
      try { await portfolioApi.recalculate(); } catch { /* best-effort refresh of holdings */ }
      onUnlocked();
    }
    await reload();
    setBusy(false);
  };

  return (
    <section aria-label={`${group.senderName} locked statements`}
             className={`rounded-xl border p-3 ${group.failedCount > 0 ? 'border-bear/30 bg-bear/5' : 'border-surface-border bg-surface-card/40'}`}>
      <div className="flex items-start justify-between gap-2 flex-wrap">
        <div className="min-w-0">
          <h4 className="text-sm font-semibold text-ink flex items-center gap-1.5">
            <Lock size={16} className="text-neutral shrink-0" />
            <span className="truncate" title={group.senderAddress || undefined}>{group.senderName}</span>
          </h4>
          <p className="text-2xs text-gray-500 mt-0.5">
            <span className="font-mono tabular-nums">{count}</span> locked statement{count === 1 ? '' : 's'}
            {group.failedCount > 0 && <span className="text-bear"> · saved password no longer works</span>}
          </p>
        </div>
        <p className={`text-2xs flex items-center gap-1 ${group.hint ? 'text-brand-light' : 'text-gray-500'}`}>
          {group.hint ? <KeyRound size={16} /> : <HelpCircle size={16} />}
          {group.hint ? <>Password: {group.hintText}</> : UNKNOWN_HINT_TEXT}
        </p>
      </div>

      <form className="flex items-center gap-2 flex-wrap mt-2.5" onSubmit={e => { e.preventDefault(); void run(); }}>
        <label htmlFor={inputId} className="sr-only">Password for {group.senderName}</label>
        <input id={inputId} type="password" autoComplete="off" placeholder="Password" value={password}
               onChange={e => setPassword(e.target.value)} disabled={busy}
               className="input-field text-xs w-48 py-1.5" />
        <button type="submit" disabled={busy || !password} className="btn-primary text-xs px-3 py-1.5">
          {busy ? <><Loader size={16} className="animate-spin" /> Unlocking…</>
            : count > 1 ? `Unlock all ${count} & import` : 'Unlock & import'}
        </button>
        {summary && <span role="status" className="text-2xs text-gray-400">{summary}</span>}
      </form>

      <ul className="space-y-1.5 mt-2.5">
        {files.map(p => (
          <FileRow key={p.id} pdf={p} outcome={outcomes[p.id]}
                   onDismiss={() => { void gmailApi.dismissPdf(p.id).then(reload).catch(() => {}); }} />
        ))}
      </ul>
      {count > FILES_SHOWN && (
        <button onClick={() => setShowAll(s => !s)} aria-expanded={showAll} className="btn-ghost text-2xs mt-1.5 px-2 py-1">
          {showAll ? <>Show fewer <ChevronUp size={16} /></> : <>Show all {count} files <ChevronDown size={16} /></>}
        </button>
      )}
    </section>
  );
}

/** Family members' statements found in the inbox: shown so nothing looks lost, never unlocked or imported. */
function FamilySection({ groups }: { groups: LockedGroup[] }) {
  const [open, setOpen] = useState(false);
  const total = groups.reduce((n, g) => n + g.items.length, 0);
  return (
    <section aria-label="Family members' statements" className="rounded-xl border border-surface-border bg-surface-card/20 p-3">
      <button onClick={() => setOpen(o => !o)} aria-expanded={open}
              className="w-full flex items-center justify-between gap-2 text-left">
        <span className="text-sm font-semibold text-ink flex items-center gap-1.5">
          <Users size={16} className="text-gray-500 shrink-0" />
          Family members' statements (not imported)
          <span className="font-mono tabular-nums text-2xs text-gray-500">{total}</span>
        </span>
        {open ? <ChevronUp size={16} /> : <ChevronDown size={16} />}
      </button>
      <p className="text-2xs text-gray-500 mt-1">
        Addressed to someone else in your family, so no password is tried and nothing is added to your portfolio.
      </p>
      {open && (
        <ul className="space-y-2 mt-2.5">
          {groups.map(g => (
            <li key={g.key} className="rounded-lg bg-surface-hover/60 px-2.5 py-2">
              <div className="text-xs text-ink">
                <span className="font-medium">{g.holderName ?? 'Family member'}</span>
                <span className="text-gray-500"> · {g.senderName}</span>
                <span className="text-gray-500"> · <span className="font-mono tabular-nums">{g.items.length}</span> file{g.items.length === 1 ? '' : 's'}</span>
              </div>
              <ul className="mt-1 space-y-0.5">
                {g.items.map(p => (
                  <li key={p.id} className="text-2xs text-gray-500 truncate" title={p.subject}>
                    {p.filename} · {formatIst(p.createdAt)}
                  </li>
                ))}
              </ul>
            </li>
          ))}
        </ul>
      )}
    </section>
  );
}

/**
 * Financial emails whose PDF attachment (broker contract note, margin or account statement)
 * couldn't be read automatically. They are grouped by sender and password format, so one password
 * is typed once and tried on every statement in the group. A successful unlock saves the password
 * (encrypted) for that sender, so future statements open on their own.
 */
export function LockedStatementsPanel({ ctl, onChanged }: { ctl: PendingPdfsController; onChanged?: () => void }) {
  const groups = useMemo(() => groupLockedStatements(ctl.items), [ctl.items]);
  const familyGroups = useMemo(() => {
    const byId = new Map<number, PendingPdf>();
    for (const p of [...(ctl.family ?? []), ...ctl.items]) byId.set(p.id, p);
    return groupFamilyStatements([...byId.values()]);
  }, [ctl.family, ctl.items]);
  const family = familyGroups.length > 0 && <FamilySection groups={familyGroups} />;
  const [outcomes, setOutcomes] = useState<Record<number, UnlockOutcome>>({});
  const [runs, setRuns] = useState<UnlockRun[]>([]);
  const addRun = (run: Omit<UnlockRun, 'id'>) => setRuns(prev => [{ ...run, id: Date.now() + prev.length }, ...prev].slice(0, 5));
  const setOutcome = (id: number, o: UnlockOutcome) => setOutcomes(prev => ({ ...prev, [id]: o }));

  if (ctl.loading) {
    return <div className="space-y-2" aria-busy="true" aria-label="Loading locked statements">
      {[0, 1].map(i => <div key={i} className="card animate-pulse h-24 bg-surface-hover" />)}
    </div>;
  }
  if (ctl.failed) return <LoadFailure what="locked statements" onRetry={() => void ctl.reload()} />;

  const results = runs.length > 0 && (
    <div className="space-y-2">
      {runs.map(r => <RunResult key={r.id} run={r} onClose={() => setRuns(prev => prev.filter(x => x.id !== r.id))} />)}
    </div>
  );

  if (groups.length === 0) {
    return (
      <div className="space-y-3">
        {results}
        <div className="text-center py-10">
        <CheckCircle2 size={24} className="mx-auto text-bull mb-2" />
        <p className="text-sm text-ink font-medium">No locked statements</p>
        <p className="text-xs text-gray-500 mt-1">Password-protected statements that can't be opened automatically will show up here.</p>
        </div>
        {family}
      </div>
    );
  }

  return (
    <div className="space-y-3">
      <p className="text-2xs text-gray-500">
        Enter a password once per sender — it is tried on every statement below it. Unlocking saves the password
        (encrypted), so future statements from the same sender import automatically.
      </p>
      {results}
      {groups.map(g => (
        <GroupCard key={g.key} group={g} outcomes={outcomes} reload={ctl.reload} onRun={addRun}
                   setOutcome={setOutcome} onUnlocked={() => onChanged?.()} />
      ))}
      {family}
    </div>
  );
}
