import { useState, useEffect, useCallback } from 'react';
import {
  AlertCircle, AlertTriangle, CheckCircle, History, Inbox, Loader, Lock, Mail, RefreshCw, RotateCw, ScanSearch, Unlink,
} from 'lucide-react';
import { gmailApi } from '../api/gmail';
import type { GmailStatus, GmailSyncResult } from '../api/gmail';
import { portfolioApi } from '../api/portfolio';
import { useSyncJob } from '../hooks/useSyncJob';
import { SyncNowPanel, SyncStatusPill } from './SyncNowPanel';
import { OverflowMenu } from './sync/OverflowMenu';
import type { MenuAction } from './sync/OverflowMenu';
import { SyncResultPanel } from './sync/SyncResultPanel';
import { SyncHistoryPanel } from './sync/SyncHistoryPanel';
import { formatIst, timeAgo } from './sync/format';

export type SyncTabId = 'review' | 'locked' | 'waiting' | 'settings';

interface Props {
  /** Called after any sync finishes, so the lists on the page can reload. */
  onSynced?: () => void;
  /** What is waiting on the user, shown as shortcuts under the status line. */
  attention?: { review: number; locked: number; waiting: number };
  onOpenTab?: (tab: SyncTabId) => void;
}

type Confirm = 'full' | 'disconnect' | null;

/**
 * The Data Sync status header: connection state, last sync time (IST), the primary “Sync now”
 * action, and the rarer actions behind a “more” menu. “Sync now” queues a background job and
 * follows it to completion; retry/full resync run the original blocking endpoints.
 */
export function GmailConnect({ onSynced, attention, onOpenTab }: Props) {
  const [status, setStatus] = useState<GmailStatus | null>(null);
  const [statusFailed, setStatusFailed] = useState(false);
  const [legacyBusy, setLegacyBusy] = useState<'retry' | 'full' | null>(null);
  const [lastResult, setLastResult] = useState<GmailSyncResult | null>(null);
  const [polling, setPolling] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [showHistory, setShowHistory] = useState(false);
  const [authExpired, setAuthExpired] = useState(false);
  const [confirm, setConfirm] = useState<Confirm>(null);

  const loadStatus = useCallback(async () => {
    try {
      const { data } = await gmailApi.getStatus();
      setStatus(data);
      setStatusFailed(false);
      setAuthExpired(!!data.needsReconnect);
    } catch {
      setStatusFailed(true);
    }
  }, []);

  const job = useSyncJob(() => { void loadStatus(); onSynced?.(); });

  useEffect(() => { void loadStatus(); }, [loadStatus]);

  // Poll for connection after OAuth redirect
  useEffect(() => {
    if (!polling) return;
    const t = setInterval(() => { void loadStatus(); }, 3000);
    return () => clearInterval(t);
  }, [polling, loadStatus]);

  useEffect(() => {
    if (polling && status?.connected && !status.needsReconnect) setPolling(false);
  }, [polling, status]);

  // Detect redirect back from Google OAuth via hash
  useEffect(() => {
    const hash = window.location.hash;
    if (hash === '#gmail-connected') {
      window.location.hash = '';
      void loadStatus();
    } else if (hash.startsWith('#gmail-error')) {
      window.location.hash = '';
      setError('Gmail connection failed. Please try again.');
    }
  }, [loadStatus]);

  // Google rejects an expired/revoked token with "token expired ... reconnect"; only signing in
  // again fixes it, so offer that right where the failure is shown.
  const tokenDead = authExpired || /token expired|reconnect|invalid_grant/i.test(`${job.error} ${job.job?.lastError ?? ''}`);

  const handleConnect = async () => {
    setError(null);
    try {
      const { data } = await gmailApi.getAuthUrl();
      if (data.error) { setError(data.error as unknown as string); return; }
      setPolling(true);
      window.open(data.url, '_blank', 'width=500,height=600');
    } catch (e: any) {
      const serverError = e?.response?.data?.error;
      setError(serverError || (e?.request ? 'Could not reach the backend. Is it running?' : 'Could not get auth URL.'));
    }
  };

  const legacySync = async (mode: 'retry' | 'full') => {
    setLegacyBusy(mode);
    setLastResult(null);
    setError(null);
    try {
      const { data } = mode === 'full' ? await gmailApi.fullResync() : await gmailApi.retryFailed();
      setLastResult(data);
      if (data.error) {
        setError(data.error);
        if (/token expired|reconnect/i.test(data.error)) setAuthExpired(true);
      }
      await loadStatus();
      if (data.imported > 0) {
        try { await portfolioApi.recalculate(); } catch { /* best-effort refresh of holdings */ }
      }
      onSynced?.();
    } catch {
      setError('Sync failed — could not reach the backend.');
    }
    setLegacyBusy(null);
  };

  const handleDisconnect = async () => {
    setConfirm(null);
    try {
      await gmailApi.disconnect();
      setStatus(null);
      setLastResult(null);
      await loadStatus();
    } catch {
      setError('Could not disconnect Gmail.');
    }
  };

  if (!status) {
    return statusFailed
      ? (
        <div className="card flex items-center justify-between gap-3">
          <p className="text-xs text-bear flex items-center gap-1.5"><AlertCircle size={16} /> Could not load the Gmail connection status.</p>
          <button onClick={() => void loadStatus()} className="btn-ghost text-xs"><RotateCw size={16} /> Retry</button>
        </div>
      )
      : <div className="card animate-pulse h-24 bg-surface-hover" aria-busy="true" aria-label="Loading connection status" />;
  }

  const busy = job.running || legacyBusy !== null;

  const actions: MenuAction[] = [
    { key: 'retry', label: 'Retry failed', Icon: RotateCw, disabled: busy,
      hint: 'Re-process emails that previously failed or were skipped', onSelect: () => void legacySync('retry') },
    { key: 'rescan', label: 'Re-scan last 30 days', Icon: ScanSearch, disabled: busy,
      hint: 'Ignore the sync watermark and read the last 30 days again', onSelect: () => void job.start({ full: true, lookback: '30d' }) },
    { key: 'full', label: 'Full resync…', Icon: RefreshCw, disabled: busy,
      hint: 'Delete all sync history and re-process every email from the past year', onSelect: () => setConfirm('full') },
    { key: 'history', label: showHistory ? 'Hide sync history' : 'Sync history', Icon: History,
      hint: 'See which parser matched each email, and why anything was skipped', onSelect: () => setShowHistory(s => !s) },
    { key: 'reconnect', label: 'Reconnect Gmail', Icon: Mail, disabled: polling,
      hint: 'Sign in to Google again to replace the stored token (keeps your data)', onSelect: () => void handleConnect() },
    { key: 'disconnect', label: 'Disconnect Gmail…', Icon: Unlink, danger: true, onSelect: () => setConfirm('disconnect') },
  ];

  const shortcuts = attention && [
    { tab: 'review' as const, n: attention.review, label: 'to review', Icon: Inbox },
    { tab: 'locked' as const, n: attention.locked, label: 'locked', Icon: Lock },
    { tab: 'waiting' as const, n: attention.waiting, label: 'waiting to retry', Icon: RotateCw },
  ].filter(s => s.n > 0);

  return (
    <div className="card border border-brand/20">
      <div className="flex items-start justify-between gap-3 flex-wrap">
        <div className="flex items-center gap-3 min-w-0">
          <div className={`p-2.5 rounded-xl shrink-0 ${status.connected && !tokenDead ? 'bg-bull/10' : 'bg-surface-hover'}`}>
            <Mail size={20} className={status.connected && !tokenDead ? 'text-bull' : 'text-gray-400'} />
          </div>
          <div className="min-w-0">
            <div className="flex items-center gap-2 flex-wrap">
              <h3 className="font-semibold text-ink text-sm">Gmail sync</h3>
              {!status.connected ? <span className="pill-muted">Not connected</span>
                : tokenDead ? <span className="pill-bear"><AlertTriangle size={16} /> Needs reconnect</span>
                : <span className="pill-bull"><CheckCircle size={16} /> Connected</span>}
              <SyncStatusPill job={job.job} />
            </div>
            {status.connected ? (
              <p className="text-xs text-gray-500 mt-0.5">
                {status.connectedEmail && <span className="text-gray-400">{status.connectedEmail} · </span>}
                Last synced <span title={formatIst(status.lastSyncAt)}>{timeAgo(status.lastSyncAt)}</span>
                {status.lastSyncAt && <span className="text-gray-600"> ({formatIst(status.lastSyncAt)})</span>}
                {' · '}<span className="font-mono tabular-nums">{status.importedCount}</span> items imported
              </p>
            ) : (
              <p className="text-xs text-gray-500 mt-0.5">Auto-import trades, FDs &amp; SIPs from your bank and broker emails.</p>
            )}
          </div>
        </div>

        <div className="flex items-center gap-2 shrink-0">
          {status.connected ? (
            <>
              <button onClick={() => void job.start()} disabled={busy} className="btn-primary text-xs px-4 py-2">
                {job.running ? <Loader size={16} className="animate-spin" /> : <RefreshCw size={16} />}
                {job.running ? 'Syncing…' : legacyBusy ? 'Working…' : 'Sync now'}
              </button>
              <OverflowMenu actions={actions} label="More sync actions" />
            </>
          ) : (
            <button onClick={() => void handleConnect()} className="btn-primary text-xs px-4 py-2">
              {polling ? <Loader size={16} className="animate-spin" /> : <Mail size={16} />}
              {polling ? 'Waiting…' : 'Connect Gmail'}
            </button>
          )}
        </div>
      </div>

      {status.connected && shortcuts && shortcuts.length > 0 && onOpenTab && (
        <div className="flex items-center gap-1.5 flex-wrap mt-3" aria-label="Needs your attention">
          {shortcuts.map(s => (
            <button key={s.tab} onClick={() => onOpenTab(s.tab)} className="pill-neutral hover:bg-neutral/20 cursor-pointer transition-colors">
              <s.Icon size={16} /> <span className="font-mono tabular-nums">{s.n}</span> {s.label}
            </button>
          ))}
        </div>
      )}

      <SyncNowPanel job={job.job} running={job.running} progress={job.progress} error={job.error} />

      {confirm === 'full' && (
        <div role="alertdialog" aria-label="Confirm full resync" className="mt-3 rounded-lg border border-neutral/30 bg-neutral/5 p-2.5 text-xs">
          <p className="text-ink">Full resync deletes all sync history and re-processes every email from the past year. This can take several minutes.</p>
          <div className="flex gap-2 mt-2">
            <button className="btn-primary text-2xs px-3 py-1.5" onClick={() => { setConfirm(null); void legacySync('full'); }}>Yes, run full resync</button>
            <button className="btn-ghost text-2xs px-2 py-1" onClick={() => setConfirm(null)}>Cancel</button>
          </div>
        </div>
      )}
      {confirm === 'disconnect' && (
        <div role="alertdialog" aria-label="Confirm disconnect" className="mt-3 rounded-lg border border-bear/30 bg-bear/5 p-2.5 text-xs">
          <p className="text-ink">Disconnect Gmail? No new mail will be read until you connect again.</p>
          <div className="flex gap-2 mt-2">
            <button className="btn-secondary text-2xs px-3 py-1.5 text-bear" onClick={() => void handleDisconnect()}>Yes, disconnect</button>
            <button className="btn-ghost text-2xs px-2 py-1" onClick={() => setConfirm(null)}>Cancel</button>
          </div>
        </div>
      )}

      {status.connected && tokenDead && (
        <div className="mt-3 flex items-center justify-between gap-3 flex-wrap rounded-lg border border-bear/30 bg-bear/5 p-2.5">
          <div className="flex items-start gap-1.5 text-xs text-bear">
            <AlertTriangle size={16} className="shrink-0 mt-0.5" />
            <span>
              Google has expired or revoked Gmail access, so no new emails can be read.
              Reconnect to resume syncing — your imported data and saved passwords are kept.
            </span>
          </div>
          <button onClick={() => void handleConnect()} className="btn-primary text-xs px-3 py-1.5 shrink-0">
            {polling ? <Loader size={16} className="animate-spin" /> : <Mail size={16} />}
            {polling ? 'Waiting…' : 'Reconnect Gmail'}
          </button>
        </div>
      )}

      {lastResult && !legacyBusy && <div className="mt-3"><SyncResultPanel result={lastResult} /></div>}
      {showHistory && <SyncHistoryPanel onClose={() => setShowHistory(false)} />}

      {error && (
        <p role="alert" className="mt-2 flex items-center gap-1.5 text-xs text-bear"><AlertCircle size={16} /> {error}</p>
      )}
      {polling && (
        <p role="status" className="mt-2 text-xs text-gray-500 flex items-center gap-1.5">
          <Loader size={16} className="animate-spin" /> Waiting for Google authorization in the popup…
        </p>
      )}
    </div>
  );
}
