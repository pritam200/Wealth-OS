import { describe, it, expect } from 'vitest';
import type { ExpenseResponse } from '../../../api/expense';
import type { IncomeResponse } from '../../../api/income';
import {
  EMPTY_FILTERS, classifyExpense, filterRows, paginate, sortRows, toRows, totalsByType,
} from '../ledgerRows';

const expense = (o: Partial<ExpenseResponse>): ExpenseResponse => ({
  id: 1, description: 'Lunch', amount: 500, category: 'Food', expenseDate: '2026-12-01', merchant: 'Cafe', paymentMethod: 'UPI',
  cashAccountId: null, sourceEmailId: null, note: null, createdAt: '2026-12-01T00:00:00Z', refundOfExpenseId: null, spending: true, ...o,
});
const income = (o: Partial<IncomeResponse>): IncomeResponse => ({
  id: 1, description: 'Salary', amount: 100000, source: 'Salary', incomeDate: '2026-12-01', payer: 'Acme', paymentMethod: null,
  sourceEmailId: null, note: null, createdAt: '2026-12-01T00:00:00Z', ...o,
});

describe('classifyExpense', () => {
  it('separates investments, transfers and bank charges from spending', () => {
    expect(classifyExpense({ category: 'Investment', spending: false })).toBe('INVESTMENT');
    expect(classifyExpense({ category: 'Account Transfer', spending: false })).toBe('TRANSFER');
    expect(classifyExpense({ category: 'Bank Charges', spending: true })).toBe('CHARGE');
    expect(classifyExpense({ category: 'Food', spending: true })).toBe('EXPENSE');
    expect(classifyExpense({ category: 'Food', spending: false })).toBe('TRANSFER');
  });
});

describe('toRows', () => {
  it('signs money out negative and money in positive, and flags refunds and duplicates', () => {
    const rows = toRows(
      [expense({ id: 1 }), expense({ id: 2, amount: -200, refundOfExpenseId: 1 }), expense({ id: 3, alreadyRecorded: true })],
      [income({ id: 9 })],
      () => null,
    );
    const byKey = Object.fromEntries(rows.map(r => [r.key, r]));
    expect(byKey.e1.signedAmount).toBe(-500);
    expect(byKey.e2.isRefund).toBe(true);
    expect(byKey.e2.signedAmount).toBe(200);
    expect(byKey.e3.duplicate).toBe(true);
    expect(byKey.i9.signedAmount).toBe(100000);
    expect(byKey.i9.type).toBe('INCOME');
  });

  it('reads the source-statement indicator only from fields the API supplies', () => {
    const [manual, email, statement] = toRows(
      [
        expense({ id: 1 }),
        expense({ id: 2, sourceEmailId: 'gmail-1' }),
        { ...expense({ id: 3 }), sourceStatementId: 44 } as ExpenseResponse,
      ],
      [],
      () => null,
    );
    expect(manual.source).toBe('MANUAL');
    expect(email.source).toBe('EMAIL');
    expect(statement.source).toBe('STATEMENT');
    expect(statement.sourceId).toBe('44');
    expect(manual.reconciliation).toBeNull();
  });
});

describe('filter, sort, paginate', () => {
  const rows = toRows(
    [expense({ id: 1, amount: 100, expenseDate: '2026-12-01' }), expense({ id: 2, amount: 900, category: 'Travel', merchant: 'Uber', expenseDate: '2026-12-05' })],
    [income({ id: 3, amount: 5000, incomeDate: '2026-12-03' })],
    () => null,
  );

  it('filters by query, type, category and date range', () => {
    expect(filterRows(rows, { ...EMPTY_FILTERS, query: 'uber' })).toHaveLength(1);
    expect(filterRows(rows, { ...EMPTY_FILTERS, type: 'INCOME' })).toHaveLength(1);
    expect(filterRows(rows, { ...EMPTY_FILTERS, category: 'Travel' })[0].id).toBe(2);
    expect(filterRows(rows, { ...EMPTY_FILTERS, from: '2026-12-02', to: '2026-12-04' }).map(r => r.id)).toEqual([3]);
  });

  it('sorts by amount and date in both directions with a stable tie-break', () => {
    expect(sortRows(rows, 'amount', 'asc').map(r => r.signedAmount)).toEqual([-900, -100, 5000]);
    expect(sortRows(rows, 'date', 'desc').map(r => r.date)).toEqual(['2026-12-05', '2026-12-03', '2026-12-01']);
  });

  it('clamps the page into range', () => {
    const many = Array.from({ length: 53 }, (_, i) => i);
    expect(paginate(many, 1, 25).rows).toHaveLength(25);
    expect(paginate(many, 3, 25).rows).toHaveLength(3);
    expect(paginate(many, 99, 25).page).toBe(3);
    expect(paginate([], 0, 25)).toEqual({ rows: [], pages: 1, page: 1 });
  });

  it('totals outflows as positive magnitudes and nets refunds against them', () => {
    const t = totalsByType(toRows([expense({ id: 1, amount: 500 }), expense({ id: 2, amount: -100, refundOfExpenseId: 1 })], [income({ amount: 7 })], () => null));
    expect(t.EXPENSE).toBe(400);
    expect(t.INCOME).toBe(7);
  });
});
