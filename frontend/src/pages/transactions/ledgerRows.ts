import type { ExpenseResponse } from '../../api/expense';
import type { IncomeResponse } from '../../api/income';

/** Display-only classification of a cash-flow entry. Nothing here changes amounts or what is stored. */
export type TxType = 'INCOME' | 'EXPENSE' | 'INVESTMENT' | 'TRANSFER' | 'CHARGE';
export type TxSource = 'STATEMENT' | 'EMAIL' | 'MANUAL';
export type SortKey = 'date' | 'description' | 'category' | 'amount';
export type SortDir = 'asc' | 'desc';

export interface TxRow {
  key: string;
  id: number;
  kind: 'expense' | 'income';
  type: TxType;
  date: string;
  description: string;
  merchant: string | null;
  category: string;
  /** Signed: money in is positive, money out negative, so sorting by amount reads naturally. */
  signedAmount: number;
  account: string;
  source: TxSource;
  sourceId: string | null;
  isRefund: boolean;
  duplicate: boolean;
  /** Reconciliation state when the API supplies one; null otherwise (never guessed). */
  reconciliation: string | null;
  /** Counted in spending totals (false for transfers, card bills and investment debits). */
  counted: boolean;
  note: string | null;
}

export const TYPE_LABEL: Record<TxType, string> = {
  INCOME: 'Income', EXPENSE: 'Expense', INVESTMENT: 'Investment', TRANSFER: 'Transfer', CHARGE: 'Charge',
};

export function classifyExpense(e: Pick<ExpenseResponse, 'category' | 'spending'>): TxType {
  if (e.category === 'Investment') return 'INVESTMENT';
  if (e.category === 'Account Transfer') return 'TRANSFER';
  if (e.category === 'Bank Charges') return 'CHARGE';
  return e.spending === false ? 'TRANSFER' : 'EXPENSE';
}

// Fields the new statement pipeline may add to a row. Read defensively: absent today on most APIs.
type Extras = { sourceStatementId?: string | number | null; sourceEmailId?: string | null; reconciliationStatus?: string | null; reconStatus?: string | null; duplicateOfId?: number | null };

function sourceOf(x: Extras): { source: TxSource; id: string | null } {
  if (x.sourceStatementId != null && x.sourceStatementId !== '') return { source: 'STATEMENT', id: String(x.sourceStatementId) };
  if (x.sourceEmailId) return { source: 'EMAIL', id: x.sourceEmailId };
  return { source: 'MANUAL', id: null };
}

export function toRows(
  expenses: readonly ExpenseResponse[],
  incomes: readonly IncomeResponse[],
  accountName: (id: number | null | undefined) => string | null,
): TxRow[] {
  const out: TxRow[] = [];
  for (const e of expenses) {
    const x = e as ExpenseResponse & Extras;
    const src = sourceOf(x);
    out.push({
      key: `e${e.id}`, id: e.id, kind: 'expense', type: classifyExpense(e), date: e.expenseDate,
      description: e.description, merchant: e.merchant, category: e.category,
      signedAmount: -e.amount, account: accountName(e.cashAccountId) ?? e.paymentMethod ?? '—',
      source: src.source, sourceId: src.id, isRefund: e.amount < 0 || e.refundOfExpenseId != null,
      duplicate: e.alreadyRecorded === true || x.duplicateOfId != null,
      reconciliation: x.reconciliationStatus ?? x.reconStatus ?? null,
      counted: e.spending !== false, note: e.note,
    });
  }
  for (const i of incomes) {
    const x = i as IncomeResponse & Extras;
    const src = sourceOf(x);
    out.push({
      key: `i${i.id}`, id: i.id, kind: 'income', type: 'INCOME', date: i.incomeDate,
      description: i.payer ? `${i.source} from ${i.payer}` : i.description, merchant: i.payer, category: i.source,
      signedAmount: i.amount, account: i.paymentMethod ?? '—',
      source: src.source, sourceId: src.id, isRefund: false,
      duplicate: i.alreadyRecorded === true || x.duplicateOfId != null,
      reconciliation: x.reconciliationStatus ?? x.reconStatus ?? null,
      counted: true, note: i.note,
    });
  }
  return out;
}

export interface TxFilters {
  query: string;
  type: TxType | 'ALL';
  category: string;
  account: string;
  source: TxSource | 'ALL';
  from: string;
  to: string;
}
export const EMPTY_FILTERS: TxFilters = { query: '', type: 'ALL', category: '', account: '', source: 'ALL', from: '', to: '' };

export function filterRows(rows: readonly TxRow[], f: TxFilters): TxRow[] {
  const q = f.query.trim().toLowerCase();
  return rows.filter(r =>
    (f.type === 'ALL' || r.type === f.type) &&
    (!f.category || r.category === f.category) &&
    (!f.account || r.account === f.account) &&
    (f.source === 'ALL' || r.source === f.source) &&
    (!f.from || r.date >= f.from) &&
    (!f.to || r.date <= f.to) &&
    (!q || `${r.description} ${r.merchant ?? ''} ${r.category} ${r.account} ${r.note ?? ''}`.toLowerCase().includes(q)),
  );
}

export function sortRows(rows: readonly TxRow[], key: SortKey, dir: SortDir): TxRow[] {
  const m = dir === 'asc' ? 1 : -1;
  const cmp = (a: TxRow, b: TxRow): number => {
    switch (key) {
      case 'amount': return a.signedAmount - b.signedAmount;
      case 'description': return a.description.localeCompare(b.description);
      case 'category': return a.category.localeCompare(b.category);
      default: return a.date.localeCompare(b.date);
    }
  };
  // Tie-break on id so equal keys keep a stable, deterministic order across re-renders.
  return [...rows].sort((a, b) => m * cmp(a, b) || b.id - a.id);
}

export function paginate<T>(rows: readonly T[], page: number, size: number): { rows: T[]; pages: number; page: number } {
  const pages = Math.max(1, Math.ceil(rows.length / size));
  const p = Math.min(Math.max(1, page), pages);
  return { rows: rows.slice((p - 1) * size, p * size), pages, page: p };
}

/** Per-type totals for the filtered rows. Outflows are summed as positive magnitudes; a refund (negative expense) reduces its type's total. */
export function totalsByType(rows: readonly TxRow[]): Record<TxType, number> {
  const t: Record<TxType, number> = { INCOME: 0, EXPENSE: 0, INVESTMENT: 0, TRANSFER: 0, CHARGE: 0 };
  for (const r of rows) t[r.type] += r.type === 'INCOME' ? r.signedAmount : -r.signedAmount;
  return t;
}
