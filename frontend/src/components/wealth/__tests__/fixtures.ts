import type { Milestone } from '../../../api/rewards';

export function milestone(over: Partial<Milestone> = {}): Milestone {
  return {
    key: 'quarterly_voucher', name: 'Quarterly spends voucher', kind: 'SPEND_REWARD', status: 'IN_PROGRESS',
    applicability: 'CONFIRMED', verification: 'VERIFIED', thresholdInr: 50000, eligibleSpend: 42000, spendRemaining: 8000,
    progressPct: 84, windowStart: '2026-10-01', windowEnd: '2026-12-31', daysLeft: 23, rewardValueInr: 500, rewardPoints: null,
    rewardLabel: '₹500 gift voucher', rewardIsCash: false, unlockedNow: false, previousSpend: null, dataThrough: '2026-12-05',
    counted: false, countedValue: 0, wouldUnlock: false, conditionNote: null, exclusions: ['Fees, charges and interest'],
    notes: [], sourceUrl: 'https://example.com/m.pdf', lastVerifiedAt: '2026-12-08', ...over,
  };
}
