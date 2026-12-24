import type { ScheduledInvestmentSummary } from '../../api/scheduledInvestments';
import type { CardResponse } from '../../api/card';

const DAY_MS = 86_400_000;

const parseDay = (iso: string): Date | null => {
  const m = /^(\d{4})-(\d{2})-(\d{2})/.exec(iso);
  return m ? new Date(Number(m[1]), Number(m[2]) - 1, Number(m[3])) : null;
};

const ymd = (d: Date) =>
  `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;

/** Whole calendar days from `today` to `iso` (negative when past). Null for an unparseable date. */
export function daysUntil(iso: string | null | undefined, today: Date = new Date()): number | null {
  if (!iso) return null;
  const target = parseDay(iso);
  if (!target) return null;
  const base = new Date(today.getFullYear(), today.getMonth(), today.getDate());
  return Math.round((target.getTime() - base.getTime()) / DAY_MS);
}

/** "Today", "Tomorrow", "in 5 days" or "3 days ago". */
export function relativeDay(days: number | null): string {
  if (days === null) return '';
  if (days === 0) return 'Today';
  if (days === 1) return 'Tomorrow';
  if (days === -1) return 'Yesterday';
  return days > 0 ? `in ${days} days` : `${-days} days ago`;
}

/** Next calendar date on which `dayOfMonth` falls, on or after `today` (clamped to short months). */
export function nextOccurrence(dayOfMonth: number, today: Date = new Date()): string {
  const make = (y: number, m: number) => {
    const last = new Date(y, m + 1, 0).getDate();
    return new Date(y, m, Math.min(dayOfMonth, last));
  };
  let d = make(today.getFullYear(), today.getMonth());
  const start = new Date(today.getFullYear(), today.getMonth(), today.getDate());
  if (d < start) d = make(today.getFullYear(), today.getMonth() + 1);
  return ymd(d);
}

export interface UpcomingSip {
  key: string;
  label: string;
  amount: number;
  date: string;
  days: number;
  type: string;
  destination: string | null;
}

/**
 * Active schedules ordered by their next debit. The server's own `nextInstallmentDate` wins; a
 * schedule that only carries a due day-of-month falls back to the next occurrence of that day.
 * Schedules with neither are left out rather than given an invented date.
 */
export function pickUpcomingSips(items: readonly ScheduledInvestmentSummary[], today: Date = new Date(), limit = 5): UpcomingSip[] {
  const out: UpcomingSip[] = [];
  for (const i of items) {
    if (i.status && i.status !== 'ACTIVE') continue;
    const date = i.nextInstallmentDate ?? (i.dueDayOfMonth ? nextOccurrence(i.dueDayOfMonth, today) : null);
    if (!date) continue;
    const days = daysUntil(date, today);
    if (days === null || days < 0) continue;
    out.push({ key: `${i.sourceKind}-${i.sourceId}`, label: i.label, amount: i.amount, date, days, type: i.investmentType, destination: i.destination });
  }
  return out.sort((a, b) => a.days - b.days || a.label.localeCompare(b.label)).slice(0, limit);
}

export interface ChargesView {
  month: number;
  year: number;
  flagged: number;
  categories: { label: string; amount: number }[];
  alerts: { title: string; detail: string | null }[];
}

const num = (v: unknown): number | null => (typeof v === 'number' && Number.isFinite(v) ? v : null);
const bucketTotal = (v: unknown): number | null =>
  v && typeof v === 'object' ? num((v as { total?: unknown }).total) : null;

/**
 * Reads `/api/charges/summary` without trusting its shape: the flat form
 * `{ totalThisMonth, totalThisYear, byCategory: [{ label, amount }] }` and the bucketed form
 * `{ thisMonth: { total }, thisYear: { total }, byCategory: [{ label, total }] }` are both accepted.
 * Returns null when no usable figure is present, so the card shows "unavailable" instead of ₹0.
 */
export function readChargesSummary(raw: unknown): ChargesView | null {
  if (!raw || typeof raw !== 'object') return null;
  const r = raw as Record<string, unknown>;
  const month = num(r.totalThisMonth) ?? bucketTotal(r.thisMonth);
  const year = num(r.totalThisYear) ?? bucketTotal(r.thisYear);
  if (month === null && year === null) return null;
  const categories = Array.isArray(r.byCategory)
    ? (r.byCategory as Record<string, unknown>[])
        .map(c => ({ label: String(c.label ?? c.category ?? c.key ?? 'Other'), amount: num(c.amount) ?? num(c.total) ?? 0 }))
        .filter(c => c.amount > 0)
        .sort((a, b) => b.amount - a.amount)
    : [];
  const alerts = Array.isArray(r.alerts)
    ? (r.alerts as Record<string, unknown>[]).map(a => ({
        title: String(a.title ?? a.message ?? 'Unusual charge'),
        detail: (a.detail ?? (a.accountLabel ? `${a.categoryLabel ?? a.category ?? ''} · ${a.accountLabel}` : null)) as string | null,
      }))
    : [];
  return { month: month ?? 0, year: year ?? 0, flagged: num(r.flaggedCount) ?? alerts.length, categories, alerts };
}

export interface CardDue { key: number; name: string; due: number; date: string; days: number }

/** Cards with an outstanding balance due within `horizon` days (or already overdue). */
export function cardDues(cards: readonly CardResponse[], today: Date = new Date(), horizon = 10): CardDue[] {
  const out: CardDue[] = [];
  for (const c of cards) {
    if (!c.currentDue || c.currentDue <= 0 || !c.currentDueDate) continue;
    const days = daysUntil(c.currentDueDate, today);
    if (days === null || days > horizon) continue;
    out.push({ key: c.id, name: c.name, due: c.currentDue, date: c.currentDueDate, days });
  }
  return out.sort((a, b) => a.days - b.days);
}

/** Share of income left after spending, as a whole percent; null when there is no income to compare to. */
export function savingsRate(income: number, expenses: number): number | null {
  if (!(income > 0)) return null;
  return Math.round(((income - expenses) / income) * 100);
}

export interface DashboardAlert { key: string; tone: 'danger' | 'warning' | 'info'; title: string; detail?: string; tab?: number }

export function buildAlerts(input: {
  dues: readonly CardDue[];
  flaggedCharges: number;
  reconciliationIssues: number;
  integrityIssues: number;
  stalePrices: number;
}): DashboardAlert[] {
  const out: DashboardAlert[] = [];
  for (const d of input.dues) {
    out.push({
      key: `due-${d.key}`,
      tone: d.days < 0 ? 'danger' : d.days <= 3 ? 'warning' : 'info',
      title: d.days < 0 ? `${d.name} payment is overdue` : `${d.name} payment due ${relativeDay(d.days).toLowerCase()}`,
      detail: undefined,
      tab: 11,
    });
  }
  if (input.integrityIssues > 0) out.push({ key: 'integrity', tone: 'danger', title: `${input.integrityIssues} holding data issue${input.integrityIssues === 1 ? '' : 's'} to review`, tab: 19 });
  if (input.reconciliationIssues > 0) out.push({ key: 'recon', tone: 'warning', title: `${input.reconciliationIssues} reconciliation issue${input.reconciliationIssues === 1 ? '' : 's'}`, tab: 22 });
  if (input.flaggedCharges > 0) out.push({ key: 'charges', tone: 'warning', title: `${input.flaggedCharges} flagged bank charge${input.flaggedCharges === 1 ? '' : 's'}`, tab: 26 });
  if (input.stalePrices > 0) out.push({ key: 'stale', tone: 'info', title: `${input.stalePrices} holding${input.stalePrices === 1 ? '' : 's'} valued at stale or cost price`, tab: 13 });
  return out;
}
