import type { ProcessingStatus, ReconciliationState, StatementType } from '../../api/statements';
import type { Tone } from '../shared/cx';

export const TYPE_OPTIONS: ReadonlyArray<{ value: StatementType; label: string }> = [
  { value: 'BANK', label: 'Bank account' },
  { value: 'CREDIT_CARD', label: 'Credit card' },
  { value: 'MF_CAS', label: 'Mutual fund CAS' },
  { value: 'BROKER', label: 'Broker' },
  { value: 'DEMAT', label: 'Demat' },
  { value: 'LOAN', label: 'Loan' },
  { value: 'FD', label: 'Fixed deposit' },
  { value: 'OTHER', label: 'Other' },
];

export const PROCESSING: Record<ProcessingStatus, { label: string; tone: Tone }> = {
  RECEIVED: { label: 'Received', tone: 'muted' },
  LOCKED: { label: 'Locked', tone: 'gold' },
  PROCESSING: { label: 'Processing', tone: 'brand' },
  PROCESSED: { label: 'Processed', tone: 'bull' },
  PARTIAL: { label: 'Partial', tone: 'neutral' },
  FAILED: { label: 'Failed', tone: 'bear' },
};

export const RECONCILIATION: Record<ReconciliationState, { label: string; tone: Tone }> = {
  NOT_RECONCILED: { label: 'Not reconciled', tone: 'muted' },
  RECONCILED: { label: 'Reconciled', tone: 'bull' },
  DIFFERENCES: { label: 'Differences found', tone: 'neutral' },
};

export const SOURCE_LABEL: Record<string, string> = {
  GMAIL: 'Gmail',
  MANUAL_UPLOAD: 'Manual upload',
  INTEGRATION: 'Integration',
};

/** Dates arrive as yyyy-MM-dd; they are calendar dates, so no time-zone shift is applied. */
export function fmtDate(d: string | null | undefined): string {
  if (!d) return '—';
  const [y, m, day] = d.slice(0, 10).split('-').map(Number);
  if (!y || !m || !day) return d;
  return new Date(Date.UTC(y, m - 1, day)).toLocaleDateString('en-IN', {
    day: '2-digit', month: 'short', year: 'numeric', timeZone: 'UTC',
  });
}

/** Instants are shown in IST regardless of the browser's zone. */
export function fmtIST(iso: string | null | undefined): string {
  if (!iso) return '—';
  const t = new Date(iso);
  if (Number.isNaN(t.getTime())) return iso;
  return t.toLocaleString('en-IN', {
    day: '2-digit', month: 'short', year: 'numeric', hour: '2-digit', minute: '2-digit', hour12: true,
    timeZone: 'Asia/Kolkata',
  }) + ' IST';
}

export function fmtPeriod(start: string | null, end: string | null): string {
  if (!start && !end) return '—';
  if (start && end) return `${fmtDate(start)} – ${fmtDate(end)}`;
  return fmtDate(start ?? end);
}

export function fmtSize(bytes: number): string {
  if (bytes < 1024) return `${bytes} B`;
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`;
  return `${(bytes / 1024 / 1024).toFixed(1)} MB`;
}

export function maskLabel(mask: string | null | undefined): string {
  return mask ? `•••• ${mask.replace(/^[^0-9A-Za-z]+/, '').slice(-4)}` : '';
}
