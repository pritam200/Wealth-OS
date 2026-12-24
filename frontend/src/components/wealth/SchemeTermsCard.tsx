import { useCallback, useEffect, useState } from 'react';
import { schemeTermsApi } from '../../api/redemption';
import type { SchemeTerms, SchemeTermsUpdate } from '../../api/redemption';
import { LoadFailure } from '../shared/LoadFailure';
import { errorText } from '../../utils/dates';

const TAX_LABEL: Record<string, string> = {
  EQUITY_ORIENTED: 'Equity-oriented',
  SPECIFIED: 'Specified (debt) fund',
  OTHER: 'Other non-equity',
  UNKNOWN: 'Unknown',
};

function TermsRow({ t, onSaved }: { t: SchemeTerms; onSaved: () => void }) {
  const [editing, setEditing] = useState(false);
  const [days, setDays] = useState('');
  const [percent, setPercent] = useState('');
  const [treatment, setTreatment] = useState('');
  const [source, setSource] = useState('');
  const [error, setError] = useState<string | null>(null);

  const start = () => {
    setDays(t.exitLoadDays != null ? String(t.exitLoadDays) : '');
    setPercent(t.exitLoadPercent != null ? String(t.exitLoadPercent) : '');
    setTreatment(t.taxTreatmentEntered ? t.taxTreatment : '');
    setSource(t.source ?? '');
    setError(null);
    setEditing(true);
  };
  const save = () => {
    const u: SchemeTermsUpdate = {
      exitLoadDays: days.trim() === '' ? null : Number(days),
      exitLoadPercent: percent.trim() === '' ? null : Number(percent),
      taxTreatment: treatment === '' ? null : treatment as SchemeTermsUpdate['taxTreatment'],
      source,
    };
    schemeTermsApi.save(t.schemeCode, u)
      .then(() => { setEditing(false); onSaved(); })
      .catch(e => setError(errorText(e, 'Could not save these terms.')));
  };

  return (
    <div className="border border-surface-border/40 rounded-lg p-2.5 text-2xs">
      <div className="flex items-start justify-between gap-2">
        <div className="min-w-0">
          <div className="text-ink font-semibold truncate">{t.schemeName ?? t.schemeCode}</div>
          <div className="text-gray-600 truncate">{t.amfiCategory ?? 'AMFI category not found'}</div>
        </div>
        {!editing && <button onClick={start} className="btn-ghost text-2xs shrink-0">Edit</button>}
      </div>
      {!editing ? (
        <div className="mt-1.5 space-y-0.5 text-gray-500">
          <div>Exit load: <span className={t.exitLoadDays == null ? 'text-neutral' : 'text-gray-300'}>{t.exitLoad}</span></div>
          <div>
            Tax type: <span className={t.taxTreatment === 'UNKNOWN' ? 'text-neutral' : 'text-gray-300'}>{TAX_LABEL[t.taxTreatment] ?? t.taxTreatment}</span>
            {t.taxBasis && <span className="text-gray-600"> — {t.taxBasis}</span>}
          </div>
          {t.source && <div className="text-gray-600">Source: {t.source}</div>}
        </div>
      ) : (
        <div className="mt-2 space-y-2">
          <div className="grid grid-cols-2 md:grid-cols-3 gap-2">
            <label className="text-gray-500">Exit load within (days)
              <input type="number" min="0" max="1095" value={days} onChange={e => setDays(e.target.value)} className="input-field text-2xs w-full mt-0.5" />
            </label>
            <label className="text-gray-500">Exit load rate (%)
              <input type="number" min="0" max="10" step="0.05" value={percent} onChange={e => setPercent(e.target.value)} className="input-field text-2xs w-full mt-0.5" />
            </label>
            <label className="text-gray-500">Tax type
              <select value={treatment} onChange={e => setTreatment(e.target.value)} className="input-field text-2xs w-full mt-0.5">
                <option value="">From AMFI category</option>
                <option value="EQUITY_ORIENTED">Equity-oriented (65%+ Indian equity)</option>
                <option value="SPECIFIED">Specified (65%+ debt)</option>
                <option value="OTHER">Other non-equity</option>
              </select>
            </label>
          </div>
          <label className="block text-gray-500">Where these come from (required)
            <input value={source} maxLength={300} onChange={e => setSource(e.target.value)}
                   placeholder="e.g. SID dated 1 Apr 2026, or factsheet for Nov 2026" className="input-field text-2xs w-full mt-0.5" />
          </label>
          <p className="text-gray-600">No exit load: enter 0 days and 0%. Leave both blank if you don't know.</p>
          <div className="flex gap-2">
            <button onClick={save} className="btn-secondary text-2xs py-1">Save</button>
            <button onClick={() => setEditing(false)} className="btn-ghost text-2xs">Cancel</button>
          </div>
          {error && <p className="text-bear">{error}</p>}
        </div>
      )}
    </div>
  );
}

/** Exit-load schedule and tax type per held fund, entered from the scheme's own documents. */
export function SchemeTermsCard() {
  const [terms, setTerms] = useState<SchemeTerms[] | null>(null);
  const [failed, setFailed] = useState(false);
  const load = useCallback(() => {
    setFailed(false);
    schemeTermsApi.held().then(r => setTerms(r.data)).catch(() => setFailed(true));
  }, []);
  useEffect(() => { load(); }, [load]);

  if (failed) return <LoadFailure what="your funds' exit loads and tax types" onRetry={load} />;
  if (!terms) return <div className="h-10 animate-pulse bg-surface-hover rounded" />;
  if (terms.length === 0) return <p className="text-center text-gray-600 py-4 text-xs">No funds held.</p>;
  return (
    <div className="space-y-2">
      <p className="text-2xs text-gray-500">
        Exit loads differ by scheme and are not published in a feed, so nothing is assumed until you enter them.
        The tax type decides whether gains get equity rates or the slab rate.
      </p>
      {terms.map(t => <TermsRow key={t.schemeCode} t={t} onSaved={load} />)}
    </div>
  );
}
