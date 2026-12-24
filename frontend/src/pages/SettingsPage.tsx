import { useEffect, useState, useCallback } from 'react';
import { Settings as SettingsIcon, ShieldCheck, AlertCircle, Trash2 } from 'lucide-react';
import { identityApi } from '../api/identity';
import { llmConfigApi } from '../api/llmConfig';
import { LlmConfigurationPanel } from '../components/settings/LlmConfigurationPanel';
import { authApi } from '../api/auth';
import { useAuthStore } from '../store/authStore';
import type { FinancialIdentityStatus } from '../api/identity';
import { PageHeader } from '../components/shared/PageHeader';
import { useConfirm } from '../components/shared/useConfirm';
import { SectionNav } from '../components/shared/SectionNav';
import { PAGE_ANCHORS } from '../navigation/anchors';

const PAN_FORMAT = /^[A-Za-z]{5}[0-9]{4}[A-Za-z]$/;

/**
 * The server never returns a stored PAN/DOB, so these inputs are write-only: they clear after
 * a successful save rather than re-populating from a value that was never sent back.
 */
function FinancialIdentityCard() {
  const [status, setStatus] = useState<FinancialIdentityStatus | null>(null);
  const [loading, setLoading] = useState(true);
  const [pan, setPan] = useState('');
  const [dateOfBirth, setDateOfBirth] = useState('');
  const [saving, setSaving] = useState(false);
  const [clearing, setClearing] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const load = useCallback(() => {
    setLoading(true);
    identityApi.status()
      .then(r => setStatus(r.data))
      .catch(() => setStatus(null))
      .finally(() => setLoading(false));
  }, []);

  useEffect(() => { load(); }, [load]);

  const save = async () => {
    setError(null);
    const trimmedPan = pan.trim().toUpperCase();
    if (trimmedPan && !PAN_FORMAT.test(trimmedPan)) {
      setError('PAN must be 5 letters, 4 digits, then 1 letter (for example ABCDE1234F)');
      return;
    }
    if (!trimmedPan && !dateOfBirth) {
      setError('Enter a PAN or date of birth to save');
      return;
    }
    setSaving(true);
    try {
      const { data } = await identityApi.save(trimmedPan || undefined, dateOfBirth || undefined);
      setStatus(data);
      setPan('');
      setDateOfBirth('');
    } catch (err: any) {
      setError(err.response?.data?.message ?? 'Could not save — please try again');
    } finally {
      setSaving(false);
    }
  };

  const confirm = useConfirm();
  const clear = async () => {
    if (!(await confirm({ title: 'Remove your saved PAN and date of birth?', description: 'Locked statement PDFs will no longer unlock automatically.', confirmLabel: 'Remove' }))) return;
    setClearing(true);
    setError(null);
    try {
      await identityApi.clear();
      load();
    } catch {
      setError('Could not clear — please try again');
    } finally {
      setClearing(false);
    }
  };

  if (loading) return <div className="card animate-pulse h-40 bg-surface-hover" />;

  return (
    <div className="card">
      <h3 className="section-title"><ShieldCheck size={16} className="text-brand-light" /> Financial Identity</h3>
      <p className="text-xs text-gray-600 mb-3">
        Used only to automatically open password-protected bank/broker statement PDFs from your
        email. Encrypted at rest — never shown back to you or anyone else, only whether a value
        is currently saved.
      </p>

      {status?.message && (
        <div className={`text-xs mb-3 px-3 py-2 rounded-lg border ${
          status.canDerivePasswords
            ? 'border-bull/30 bg-bull/10 text-bull'
            : 'border-surface-border bg-surface-hover/40 text-gray-500'
        }`}>
          {status.message}
        </div>
      )}

      <div className="grid grid-cols-1 sm:grid-cols-2 gap-3 mb-3">
        <div>
          <label className="stat-label block mb-1.5">PAN</label>
          <input
            value={pan}
            onChange={e => setPan(e.target.value)}
            maxLength={10}
            className="input-field uppercase"
            placeholder={status?.panSaved ? 'Saved — enter a new PAN to replace it' : 'ABCDE1234F'}
          />
        </div>
        <div>
          <label className="stat-label block mb-1.5">Date of Birth</label>
          <input
            type="date"
            value={dateOfBirth}
            onChange={e => setDateOfBirth(e.target.value)}
            max={new Date().toISOString().slice(0, 10)}
            className="input-field"
          />
        </div>
      </div>

      {error && (
        <div className="text-xs text-bear flex items-center gap-1.5 mb-3">
          <AlertCircle size={16} /> {error}
        </div>
      )}

      <div className="flex items-center gap-2">
        <button onClick={save} disabled={saving} className="btn-primary text-xs px-3 py-1.5 disabled:opacity-50">
          {saving ? 'Saving...' : 'Save'}
        </button>
        {status?.canDerivePasswords && (
          <button onClick={clear} disabled={clearing} className="btn-ghost text-xs px-3 py-1.5 text-bear hover:text-bear flex items-center gap-1.5">
            <Trash2 size={16} /> {clearing ? 'Clearing...' : 'Clear saved identity'}
          </button>
        )}
      </div>
    </div>
  );
}

function DeleteAccountCard() {
  const logout = useAuthStore(s => s.logout);
  const [open, setOpen] = useState(false);
  const [password, setPassword] = useState('');
  const [confirmText, setConfirmText] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const remove = async () => {
    setBusy(true); setError(null);
    try {
      await authApi.deleteAccount(password);
      logout();
    } catch (err: any) {
      setError(err.response?.data?.message ?? 'Could not delete the account — please try again');
      setBusy(false);
    }
  };

  return (
    <div className="card p-5 space-y-3 border border-bear/30">
      <div className="flex items-center gap-2 text-bear font-semibold text-sm"><Trash2 size={16} /> Delete account</div>
      <p className="text-xs text-gray-500">
        Permanently deletes your account and everything in it: holdings, transactions, connected mailboxes,
        saved PAN and every report. This cannot be undone. Download anything you need first.
      </p>
      {!open ? (
        <button onClick={() => setOpen(true)} className="btn-ghost text-xs px-3 py-1.5 text-bear hover:text-bear">Delete my account…</button>
      ) : (
        <div className="space-y-2 max-w-sm">
          <input type="password" autoComplete="current-password" placeholder="Your password" value={password}
            onChange={e => setPassword(e.target.value)} className="input w-full" />
          <input placeholder='Type DELETE to confirm' value={confirmText}
            onChange={e => setConfirmText(e.target.value)} className="input w-full" />
          {error && <p className="text-xs text-bear flex items-center gap-1"><AlertCircle size={16} /> {error}</p>}
          <div className="flex gap-2">
            <button onClick={remove} disabled={busy || !password || confirmText !== 'DELETE'}
              className="btn-primary text-xs px-3 py-1.5 bg-bear disabled:opacity-40">
              {busy ? 'Deleting…' : 'Permanently delete'}
            </button>
            <button onClick={() => { setOpen(false); setPassword(''); setConfirmText(''); setError(null); }} className="btn-ghost text-xs px-3 py-1.5">Cancel</button>
          </div>
        </div>
      )}
    </div>
  );
}

type SettingsTab = 'account' | 'llm';

export function SettingsPage() {
  const [tab, setTab] = useState<SettingsTab>('account');
  // Admin-only: the server refuses the configuration to anyone else, so the tab isn't offered.
  const [canConfigureLlm, setCanConfigureLlm] = useState(false);

  useEffect(() => {
    llmConfigApi.access().then(r => setCanConfigureLlm(r.data.canConfigure)).catch(() => setCanConfigureLlm(false));
  }, []);

  return (
    <div className="space-y-4">
      <PageHeader art="settings" Icon={SettingsIcon} title="Settings" subtitle="Account and data-sync preferences" />

      {canConfigureLlm && (
        <div role="tablist" className="flex gap-1 border-b border-surface-border">
          {([['account', 'Account'], ['llm', 'LLM Configuration']] as [SettingsTab, string][]).map(([id, label]) => (
            <button key={id} role="tab" aria-selected={tab === id} onClick={() => setTab(id)}
              className={`px-3 py-2 text-xs font-semibold border-b-2 -mb-px transition-colors ${tab === id ? 'border-brand text-brand-light' : 'border-transparent text-gray-500 hover:text-ink'}`}>
              {label}
            </button>
          ))}
        </div>
      )}

      {tab === 'llm' && canConfigureLlm ? <LlmConfigurationPanel /> : (
        <>
          <SectionNav items={PAGE_ANCHORS[18]} />
          <div id="settings-identity" className="scroll-mt-anchor"><FinancialIdentityCard /></div>
          <div id="settings-danger" className="scroll-mt-anchor"><DeleteAccountCard /></div>
        </>
      )}
    </div>
  );
}
