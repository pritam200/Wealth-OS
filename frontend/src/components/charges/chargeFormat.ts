import type { ChargeFlagName, ChargeStatusName } from '../../api/charges';
import type { Tone } from '../shared/cx';

export const CATEGORY_OPTIONS: ReadonlyArray<{ value: string; label: string }> = [
  { value: 'ACCOUNT_MAINTENANCE', label: 'Account maintenance' },
  { value: 'MIN_BALANCE_PENALTY', label: 'Minimum balance penalty' },
  { value: 'DEBIT_CARD_ANNUAL_FEE', label: 'Debit card annual fee' },
  { value: 'CREDIT_CARD_ANNUAL_FEE', label: 'Credit card annual fee' },
  { value: 'CREDIT_CARD_JOINING_FEE', label: 'Credit card joining fee' },
  { value: 'INTEREST_CHARGES', label: 'Interest charges' },
  { value: 'LATE_PAYMENT_FEE', label: 'Late payment fee' },
  { value: 'FOREIGN_CURRENCY_MARKUP', label: 'Foreign currency markup' },
  { value: 'ATM_WITHDRAWAL_CHARGE', label: 'ATM withdrawal charge' },
  { value: 'CASH_WITHDRAWAL_FEE', label: 'Cash withdrawal fee' },
  { value: 'FUND_TRANSFER_CHARGE', label: 'IMPS / NEFT / RTGS charge' },
  { value: 'UPI_CHARGE', label: 'UPI charge' },
  { value: 'SMS_ALERT_CHARGE', label: 'SMS alert charge' },
  { value: 'CHEQUE_RETURN', label: 'Cheque return charge' },
  { value: 'NACH_ECS_RETURN', label: 'NACH / ECS return charge' },
  { value: 'GST_ON_CHARGES', label: 'GST on charges' },
  { value: 'PROCESSING_FEE', label: 'Processing fee' },
  { value: 'LOAN_CHARGE', label: 'Loan-related charge' },
  { value: 'DEMAT_AMC', label: 'Demat AMC' },
  { value: 'BROKERAGE_STATUTORY', label: 'Brokerage and statutory charges' },
  { value: 'OTHER_BANK_DEDUCTION', label: 'Other bank deduction' },
];

export const FLAG_META: Record<ChargeFlagName, { label: string; tone: Tone }> = {
  NEW: { label: 'New', tone: 'accent' },
  INCREASED: { label: 'Increased', tone: 'neutral' },
  UNUSUAL: { label: 'Unusual', tone: 'neutral' },
  AVOIDABLE: { label: 'Avoidable', tone: 'gold' },
  DISPUTE: { label: 'Possible dispute', tone: 'bear' },
};

export const STATUS_META: Record<ChargeStatusName, { label: string; tone: Tone }> = {
  DETECTED: { label: 'Detected', tone: 'muted' },
  POSSIBLE: { label: 'Possible charge', tone: 'gold' },
  USER_CONFIRMED: { label: 'Confirmed by you', tone: 'bull' },
  REJECTED: { label: 'Not a charge', tone: 'muted' },
};

export const MONTH_NAMES = ['Jan', 'Feb', 'Mar', 'Apr', 'May', 'Jun', 'Jul', 'Aug', 'Sep', 'Oct', 'Nov', 'Dec'];

/** "2026-03" -> "Mar"; anything else is shown as given. */
export function monthLabel(key: string, fallback: string): string {
  const m = /^\d{4}-(\d{2})$/.exec(key);
  if (!m) return fallback;
  return MONTH_NAMES[Number(m[1]) - 1] ?? fallback;
}

export function fmtDate(d: string | null | undefined): string {
  if (!d) return '—';
  const [y, m, day] = d.slice(0, 10).split('-').map(Number);
  if (!y || !m || !day) return d;
  return new Date(Date.UTC(y, m - 1, day)).toLocaleDateString('en-IN', { day: '2-digit', month: 'short', year: 'numeric', timeZone: 'UTC' });
}

export function shortINR(n: number): string {
  if (n >= 1e7) return `₹${(n / 1e7).toFixed(1)}Cr`;
  if (n >= 1e5) return `₹${(n / 1e5).toFixed(1)}L`;
  if (n >= 1e3) return `₹${(n / 1e3).toFixed(1)}k`;
  return `₹${Math.round(n)}`;
}
