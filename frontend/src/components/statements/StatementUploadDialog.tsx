import { useState } from 'react';
import { Upload } from 'lucide-react';
import { statementsApi } from '../../api/statements';
import type { StatementType, UploadResult } from '../../api/statements';
import { errorText } from '../../utils/dates';
import { Button } from '../shared';
import { Alert } from '../shared/Alert';
import { Dialog } from '../shared/Dialog';
import { Input, Select } from '../shared/Field';
import { TYPE_OPTIONS } from './statementFormat';

const ACCEPT = '.pdf,.csv,.xls,.xlsx';

export interface StatementUploadDialogProps {
  open: boolean;
  onClose: () => void;
  onUploaded: (result: UploadResult) => void;
}

/** Manual upload. The original is stored as-is whatever happens next, so a failed parse never loses the file. */
export function StatementUploadDialog({ open, onClose, onUploaded }: StatementUploadDialogProps) {
  const [file, setFile] = useState<File | null>(null);
  const [type, setType] = useState<StatementType | ''>('');
  const [institution, setInstitution] = useState('');
  const [last4, setLast4] = useState('');
  const [password, setPassword] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const reset = () => { setFile(null); setType(''); setInstitution(''); setLast4(''); setPassword(''); setError(null); };
  const close = () => { if (!busy) { reset(); onClose(); } };

  const submit = async () => {
    if (!file) { setError('Choose a PDF, CSV or Excel file first.'); return; }
    setBusy(true);
    setError(null);
    try {
      const res = await statementsApi.upload(file, { type, institution: institution.trim(), accountLast4: last4.trim(), password });
      reset();
      onUploaded(res.data);
    } catch (e) {
      setError(errorText(e, 'The upload failed.'));
    } finally {
      setBusy(false);
    }
  };

  return (
    <Dialog
      open={open}
      onClose={close}
      dismissible={!busy}
      title="Upload a statement"
      description="PDF, CSV or Excel. The file is kept exactly as you upload it."
      footer={(
        <>
          <Button onClick={close} disabled={busy}>Cancel</Button>
          <Button variant="primary" Icon={Upload} loading={busy} onClick={submit}>Upload</Button>
        </>
      )}
    >
      <div className="space-y-3">
        {error && <Alert tone="danger">{error}</Alert>}
        <div>
          <label htmlFor="statement-file" className="block text-xs font-semibold text-gray-300 mb-1">File</label>
          <input
            id="statement-file" type="file" accept={ACCEPT} className="input-field"
            onChange={e => setFile(e.target.files?.[0] ?? null)}
          />
        </div>
        <Select label="Statement type" value={type} onChange={e => setType(e.target.value as StatementType | '')} hint="Leave on automatic to let the app work it out from the file.">
          <option value="">Detect automatically</option>
          {TYPE_OPTIONS.map(o => <option key={o.value} value={o.value}>{o.label}</option>)}
        </Select>
        <div className="grid grid-cols-2 gap-3">
          <Input label="Institution (optional)" value={institution} onChange={e => setInstitution(e.target.value)} />
          <Input label="Last 4 digits (optional)" inputMode="numeric" maxLength={4} value={last4} onChange={e => setLast4(e.target.value.replace(/\D/g, ''))} />
        </div>
        <Input label="PDF password (optional)" type="password" autoComplete="off" value={password} onChange={e => setPassword(e.target.value)} hint="Used once to read the file; it is not stored." />
      </div>
    </Dialog>
  );
}
