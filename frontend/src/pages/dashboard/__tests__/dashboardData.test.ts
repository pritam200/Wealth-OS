import { describe, it, expect } from 'vitest';
import type { CardResponse } from '../../../api/card';
import type { ScheduledInvestmentSummary } from '../../../api/scheduledInvestments';
import {
  buildAlerts, cardDues, daysUntil, nextOccurrence, pickUpcomingSips, readChargesSummary, relativeDay, savingsRate,
} from '../dashboardData';

const TODAY = new Date(2026, 11, 8);

const sip = (o: Partial<ScheduledInvestmentSummary>): ScheduledInvestmentSummary => ({
  sourceKind: 'RECURRING_INVESTMENT', sourceId: 1, investmentType: 'SIP', label: 'SIP', amount: 1000, frequency: 'MONTHLY',
  dueDayOfMonth: null, sourceAccountId: null, destination: null, status: 'ACTIVE', startDate: '2026-01-01', nextInstallmentDate: null, ...o,
});

describe('dates', () => {
  it('counts whole calendar days and words them', () => {
    expect(daysUntil('2026-12-08', TODAY)).toBe(0);
    expect(daysUntil('2026-12-11', TODAY)).toBe(3);
    expect(daysUntil('2026-12-05', TODAY)).toBe(-3);
    expect(daysUntil(null, TODAY)).toBeNull();
    expect(daysUntil('garbage', TODAY)).toBeNull();
    expect(relativeDay(0)).toBe('Today');
    expect(relativeDay(1)).toBe('Tomorrow');
    expect(relativeDay(4)).toBe('in 4 days');
    expect(relativeDay(-2)).toBe('2 days ago');
  });

  it('finds the next occurrence of a day-of-month, rolling over and clamping short months', () => {
    expect(nextOccurrence(10, TODAY)).toBe('2026-12-10');
    expect(nextOccurrence(8, TODAY)).toBe('2026-12-08');
    expect(nextOccurrence(5, TODAY)).toBe('2027-01-05');
    expect(nextOccurrence(31, new Date(2027, 1, 10))).toBe('2027-02-28');
  });
});

describe('pickUpcomingSips', () => {
  it('orders by next debit, skips paused or undated schedules and prefers the server date', () => {
    const out = pickUpcomingSips([
      sip({ sourceId: 1, label: 'Later', nextInstallmentDate: '2026-12-20' }),
      sip({ sourceId: 2, label: 'Soon', nextInstallmentDate: '2026-12-09' }),
      sip({ sourceId: 3, label: 'Paused', status: 'PAUSED', nextInstallmentDate: '2026-12-09' }),
      sip({ sourceId: 4, label: 'Undated' }),
      sip({ sourceId: 5, label: 'DayOnly', dueDayOfMonth: 15 }),
      sip({ sourceId: 6, label: 'Past', nextInstallmentDate: '2026-11-01' }),
    ], TODAY);
    expect(out.map(o => o.label)).toEqual(['Soon', 'DayOnly', 'Later']);
    expect(out[1].date).toBe('2026-12-15');
  });
});

describe('readChargesSummary', () => {
  it('reads the flat shape', () => {
    const v = readChargesSummary({ totalThisMonth: 100, totalThisYear: 900, flaggedCount: 2, byCategory: [{ category: 'A', label: 'Annual', amount: 50 }, { category: 'B', label: 'Late', amount: 70 }], alerts: [{ title: 'Dup' }] });
    expect(v).toMatchObject({ month: 100, year: 900, flagged: 2 });
    expect(v?.categories.map(c => c.label)).toEqual(['Late', 'Annual']);
    expect(v?.alerts[0].title).toBe('Dup');
  });
  it('reads the bucketed shape', () => {
    const v = readChargesSummary({ thisMonth: { total: 10 }, thisYear: { total: 20 }, byCategory: [{ key: 'x', label: 'X', total: 5 }] });
    expect(v).toMatchObject({ month: 10, year: 20 });
    expect(v?.categories).toEqual([{ label: 'X', amount: 5 }]);
  });
  it('returns null rather than zeroes when nothing usable is present', () => {
    expect(readChargesSummary(null)).toBeNull();
    expect(readChargesSummary({})).toBeNull();
    expect(readChargesSummary('nope')).toBeNull();
  });
});

describe('cards, savings and alerts', () => {
  const card = (o: Partial<CardResponse>): CardResponse => ({
    id: 1, name: 'Card', issuer: 'X', network: 'VISA', lastFour: null, annualFee: 0, pointValue: 1, pointsBalance: 0, billingDay: null, dueDay: null,
    benefits: null, bestFor: null, rewardRates: {}, pointsCashValue: 0, currentDue: null, currentDueDate: null, creditLimit: null, ...o,
  });

  it('lists dues inside the horizon, overdue first', () => {
    const dues = cardDues([
      card({ id: 1, currentDue: 500, currentDueDate: '2026-12-10' }),
      card({ id: 2, currentDue: 900, currentDueDate: '2026-12-05' }),
      card({ id: 3, currentDue: 100, currentDueDate: '2027-02-01' }),
      card({ id: 4, currentDue: 0, currentDueDate: '2026-12-09' }),
    ], TODAY);
    expect(dues.map(d => d.key)).toEqual([2, 1]);
  });

  it('computes savings rate only when there is income', () => {
    expect(savingsRate(1000, 250)).toBe(75);
    expect(savingsRate(0, 100)).toBeNull();
    expect(savingsRate(1000, 1500)).toBe(-50);
  });

  it('builds alerts with the right severity and nothing for a clean slate', () => {
    expect(buildAlerts({ dues: [], flaggedCharges: 0, reconciliationIssues: 0, integrityIssues: 0, stalePrices: 0 })).toEqual([]);
    const a = buildAlerts({ dues: [{ key: 1, name: 'HDFC', due: 10, date: '2026-12-05', days: -3 }], flaggedCharges: 1, reconciliationIssues: 2, integrityIssues: 1, stalePrices: 0 });
    expect(a[0]).toMatchObject({ tone: 'danger', title: 'HDFC payment is overdue' });
    expect(a.map(x => x.key)).toEqual(['due-1', 'integrity', 'recon', 'charges']);
  });
});
