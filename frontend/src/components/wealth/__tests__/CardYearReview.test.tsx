import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, fireEvent } from '@testing-library/react';
import { CardYearReview } from '../CardYearReview';
import { CardTermsCatalog } from '../CardTermsCatalog';
import { clearQueryCache } from '../../../data/queryCache';
import { usePrivacyStore } from '../../../store/privacyStore';
import type { CardResponse, OptimizerResult } from '../../../api/card';
import type { CardCatalog } from '../../../api/rewards';

const optimizer = vi.fn();
const cardCatalog = vi.fn();

vi.mock('../../../api/card', () => ({ cardApi: { optimizer: () => optimizer() } }));
vi.mock('../../../api/rewards', () => ({ rewardsApi: { cardCatalog: (id: number) => cardCatalog(id) } }));

function review(over: Partial<OptimizerResult> = {}): OptimizerResult {
  return {
    spendWindow: { days: 90, observedSpend: 100000, projectedAnnualSpend: 405000, coverage: 0.7, note: null, byCategory: [] },
    portfolio: [{
      cardId: 1, cardName: 'HDFC Regalia Gold', annualFee: 2500, annualFeeWithGst: 2950, projectedAnnualRewards: 4200,
      netValue: 1250, breakEvenSpend: null, feeWaiverSpend: 400000, feeWaiverProgress: 0.7, verdict: 'KEEP',
      verdictBasis: 'Projected rewards 4200.00 exceed the 2950.00 fee (incl. GST) by 1250.00.',
      rewardBasis: 'ISSUER_EARN_TABLE', notes: [],
    }],
    totalAnnualFees: 2950, totalProjectedRewards: 4200, totalNetValue: 1250, trustworthy: true,
    caveats: ['Categories are inferred from merchant names, not from card-network MCCs.'],
    uncategorisedPct: 30,
    allocation: {
      rows: [{ category: 'Dining', annualSpend: 120000, cardId: 1, cardName: 'HDFC Regalia Gold', annualValue: 1800,
        effectivePct: 1.5, basis: 'ISSUER_EARN_TABLE', runnerUp: 'Some Bank Card', runnerUpValue: 120 }],
      thresholds: [{ cardId: 1, cardName: 'HDFC Regalia Gold', milestoneKey: 'quarterly_voucher', name: 'Quarterly spends voucher',
        kind: 'SPEND_REWARD', window: 'CALENDAR_QUARTER', threshold: 150000, plannedPerWindow: 30000, shortfall: 120000,
        reached: false, rewardLabel: '₹1,500 voucher', rewardInr: 1500, note: '' }],
      annualValue: 1800, notes: [],
    },
    ...over,
  };
}

const card = { id: 1, name: 'HDFC Regalia Gold', lastFour: '4932' } as CardResponse;

function catalog(): CardCatalog {
  return {
    cardId: 1, cardName: 'HDFC Regalia Gold', programKey: 'HDFC_REGALIA_GOLD', programName: 'HDFC Regalia Gold Reward Points',
    productKeys: ['HDFC_REGALIA_GOLD'], variantAssumed: false,
    buckets: [
      { bucket: 'ACTION_TRIGGERED_PERKS', label: 'Perks you must trigger', verified: 1, notVerified: 0, rows: [{
        key: 'boarding_edge', title: 'Boarding Edge', detail: 'Upload the boarding pass on SmartBuy.', status: 'VERIFIED',
        cycle: 'CALENDAR_QUARTER', sourceUrl: 'https://www.hdfc.bank.in/x.pdf', verifiedOn: '2026-12-24',
        effectiveFrom: '2026-05-15', effectiveTo: null, origin: 'TERMS', notes: 'Primary cardholder only.' }] },
      { bucket: 'ACCESS_PERKS', label: 'Access perks', verified: 0, notVerified: 1, rows: [{
        key: 'lounge_intl', title: 'International lounge access', detail: '6 visits a year', status: 'PENDING_VERIFICATION',
        cycle: null, sourceUrl: null, verifiedOn: null, effectiveFrom: null, effectiveTo: null, origin: 'PIPELINE', notes: null }] },
      { bucket: 'FRICTION_COSTS', label: 'Fees and friction costs', verified: 0, notVerified: 0, rows: [] },
    ],
    changelog: [{ date: '2026-12-24', kind: 'SOURCE_CONFLICT', title: '₹5 lakh flight voucher not in the terms',
      detail: 'Shown, not counted.', status: 'PARTIAL', sourceUrl: null, material: true }],
    notes: ['Only verified rows feed the rankings.'],
  };
}

beforeEach(() => {
  clearQueryCache();
  optimizer.mockReset();
  cardCatalog.mockReset();
  usePrivacyStore.setState({ masked: false });
});

describe('CardYearReview', () => {
  it('shows the verdict with the fee including GST, the uncategorised warning, and the spend plan gap', async () => {
    optimizer.mockResolvedValue({ data: review() });
    render(<CardYearReview />);
    expect(await screen.findByText('Keep')).toBeTruthy();
    expect(screen.getAllByText('Fee with GST').length).toBe(1);
    expect(screen.getAllByText('₹2,950').length).toBeGreaterThan(0);
    expect(screen.getByRole('note').textContent).toContain('30%');
    expect(screen.getByText('Dining')).toBeTruthy();
    expect(screen.getByText(/beats Some Bank Card by/)).toBeTruthy();
    expect(screen.getByText(/₹1,20,000 short/)).toBeTruthy();
  });

  it('gives no uncategorised warning when nearly all spend is categorised', async () => {
    optimizer.mockResolvedValue({ data: review({ uncategorisedPct: 4 }) });
    render(<CardYearReview />);
    await screen.findByText('Keep');
    expect(screen.queryByRole('note')).toBeNull();
  });

  it('hides rupee amounts while privacy masking is on', async () => {
    usePrivacyStore.setState({ masked: true });
    optimizer.mockResolvedValue({ data: review() });
    render(<CardYearReview />);
    await screen.findByText('Keep');
    expect(screen.queryByText(/4,200/)).toBeNull();
    expect(screen.queryByText(/1,20,000 short/)).toBeNull();
  });
});

describe('CardTermsCatalog', () => {
  it('lists each bucket with its status, source and cycle, and says when a bucket is empty', async () => {
    cardCatalog.mockResolvedValue({ data: catalog() });
    render(<CardTermsCatalog cards={[card]} />);
    expect(await screen.findByText('Boarding Edge')).toBeTruthy();
    expect(screen.getByText('Verified')).toBeTruthy();
    expect(screen.getByText('Calendar quarter')).toBeTruthy();
    expect(screen.getByRole('link', { name: /hdfc.bank.in/ }).getAttribute('href')).toBe('https://www.hdfc.bank.in/x.pdf');

    fireEvent.click(screen.getByRole('button', { name: /Access perks/ }));
    expect(screen.getByText('Pending verification')).toBeTruthy();
    expect(screen.getByText('Read by the benefits refresh')).toBeTruthy();

    fireEvent.click(screen.getByRole('button', { name: /Fees and friction costs/ }));
    expect(screen.getByText(/Nothing is assumed in their place/)).toBeTruthy();

    expect(screen.getByText('Sources disagree')).toBeTruthy();
    expect(cardCatalog).toHaveBeenCalledWith(1);
  });
});
