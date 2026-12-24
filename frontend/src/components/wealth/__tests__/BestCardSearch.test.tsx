import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import { BestCardSearch } from '../BestCardSearch';
import { setRewardsPrefs } from '../rewardsPrefs';
import { usePrivacyStore } from '../../../store/privacyStore';
import type { BestCardResponse, CardRanking } from '../../../api/rewards';
import { milestone } from './fixtures';

const bestCard = vi.fn();

vi.mock('../../../api/card', () => ({
  cardApi: { categories: () => Promise.resolve({ data: ['Shopping', 'Dining'] }) },
}));
vi.mock('../../../api/rewards', () => ({
  rewardsApi: {
    bestCard: (q: unknown) => bestCard(q),
    partners: () => Promise.resolve({ data: [
      { partnerKey: 'KRISFLYER', partnerName: 'Singapore Airlines KrisFlyer', kind: 'AIRLINE', unitName: 'mile',
        assumedInrPerUnit: 1, estimate: true, valuationBasis: null, sourceUrl: null },
      { partnerKey: 'AIR_INDIA_MAHARAJA', partnerName: 'Air India Maharaja Club', kind: 'AIRLINE', unitName: 'point',
        assumedInrPerUnit: null, placeholder: true, estimate: true, valuationBasis: 'PLACEHOLDER', sourceUrl: null },
    ] }),
  },
}));

function ranking(over: Partial<CardRanking>): CardRanking {
  return {
    rank: 1, best: true, cardId: 1, cardName: 'HDFC Regalia Gold', issuer: 'HDFC', network: 'Visa', lastFour: '4932',
    eligible: true, ineligibilityNote: null, programKey: 'HDFC_REGALIA_GOLD', programName: 'HDFC Regalia Gold Reward Points',
    currencyName: 'Reward Points', valuationBasis: 'PROGRAM', pointsEarned: 1250, pointsEstimated: false,
    earnRule: '5X on Myntra', rewardValue: 797.5, cashFloorValue: 160.2, bestAvailableValue: 797.5, milestoneValue: 0,
    surcharge: 0, netValue: 797.5, effectivePct: 7.98, cashFloorPct: 1.6,
    route: { label: 'Gold Catalogue', type: 'CATALOGUE', liquidity: 'FLEXIBLE', description: 'Gold Catalogue: ₹0.64 a point',
      valuePerPoint: 0.64, estimate: false, status: 'VERIFIED', sourceUrl: null, note: null },
    cashFloorRoute: { label: 'Statement credit', type: 'STATEMENT_CREDIT', liquidity: 'CASH', description: 'Statement credit: ₹0.13 a point',
      valuePerPoint: 0.13, estimate: false, status: 'PARTIAL', sourceUrl: null, note: null },
    bestRoute: null, variantAssumed: false, alternativeVariants: [], currentBalance: 0,
    caveats: ['Capped at 5,000 points a month.'], milestones: [],
    friction: 0, frictionNotes: [], reminders: [], why: null, ...over,
  };
}

function response(): BestCardResponse {
  return {
    mode: 'BEST_AVAILABLE', goal: null, amount: 10000, category: 'Shopping', date: '2026-12-08',
    rankings: [
      ranking({}),
      ranking({ rank: 2, best: false, cardId: 2, cardName: 'IndusInd', lastFour: null, variantAssumed: true, pointsEarned: 100,
        netValue: 46.5, effectivePct: 0.47, cashFloorValue: 46.5, cashFloorPct: 0.47, caveats: [] }),
    ],
    assumptions: ['Transfer-partner values are estimates, not issuer figures.'],
    partnerAssumptions: {},
  };
}

beforeEach(() => {
  bestCard.mockReset();
  bestCard.mockResolvedValue({ data: response() });
  setRewardsPrefs({ mode: 'BEST_AVAILABLE', goal: 'CASHBACK', partnerValues: {} });
  usePrivacyStore.setState({ masked: false });
});

describe('BestCardSearch', () => {
  it('hides rupee amounts while privacy masking is on', async () => {
    usePrivacyStore.setState({ masked: true });
    render(<BestCardSearch />);
    fireEvent.click(await screen.findByRole('button', { name: /find best card/i }));
    await screen.findByText('Use this');
    expect(screen.queryByText(/₹0.64/)).toBeNull();
    expect(screen.queryByText(/797/)).toBeNull();
  });

  it('shows the best card with points, effective return, redemption route and cash floor', async () => {
    render(<BestCardSearch />);
    fireEvent.click(await screen.findByRole('button', { name: /find best card/i }));
    expect(await screen.findByText('Use this')).toBeTruthy();
    expect(screen.getByText(/HDFC Regalia Gold/)).toBeTruthy();
    expect(screen.getByText('7.98% effective')).toBeTruthy();
    expect(screen.getAllByText(/Gold Catalogue: ₹0.64 a point/).length).toBeGreaterThan(0);
    expect(screen.getAllByText(/Guaranteed cash value/).length).toBeGreaterThan(0);
    expect(screen.getByText('Variant assumed')).toBeTruthy();
  });

  it('sends the chosen valuation mode, and re-ranks when the toggle changes', async () => {
    render(<BestCardSearch />);
    fireEvent.click(await screen.findByRole('button', { name: /find best card/i }));
    await screen.findByText('Use this');
    expect(bestCard.mock.calls[0][0]).toMatchObject({ mode: 'BEST_AVAILABLE', amount: 10000 });

    fireEvent.click(screen.getByRole('tab', { name: 'Guaranteed cash' }));
    await waitFor(() => expect(bestCard.mock.calls.length).toBe(2));
    expect(bestCard.mock.calls[1][0]).toMatchObject({ mode: 'CASH_FLOOR' });
  });

  it('reveals a card\'s caveats on demand', async () => {
    render(<BestCardSearch />);
    fireEvent.click(await screen.findByRole('button', { name: /find best card/i }));
    await screen.findByText('Use this');
    expect(screen.queryByText('Capped at 5,000 points a month.')).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: /1 note/ }));
    expect(screen.getByText('Capped at 5,000 points a month.')).toBeTruthy();
  });

  it('sends user-set mile values with the request', async () => {
    render(<BestCardSearch />);
    fireEvent.click(await screen.findByRole('button', { name: /airline mile values/i }));
    fireEvent.change(await screen.findByLabelText(/KrisFlyer · ₹ per mile/), { target: { value: '1.8' } });
    fireEvent.click(screen.getByRole('button', { name: /find best card/i }));
    await waitFor(() => expect(bestCard).toHaveBeenCalled());
    expect(bestCard.mock.calls.at(-1)?.[0]).toMatchObject({ partnerValues: { KRISFLYER: 1.8 } });
  });

  it('shows milestone progress as one compact bar in the ranked row, with what is left and the days remaining', async () => {
    bestCard.mockResolvedValue({ data: { ...response(), rankings: [ranking({ milestones: [milestone()] })] } });
    render(<BestCardSearch />);
    fireEvent.click(await screen.findByRole('button', { name: /find best card/i }));
    await screen.findByText('Use this');
    const row = await screen.findByTestId('milestone-row');
    expect(row.className).toContain('h-10');
    expect(row.textContent).toContain('Quarterly spends voucher');
    expect(row.textContent).toContain('₹8,000 to go · 23d');
    const bar = screen.getByRole('progressbar', { name: 'Quarterly spends voucher progress' });
    expect(bar.getAttribute('aria-valuenow')).toBe('84');
  });

  it('labels a counted milestone as conditional and an unverified one as unverified', async () => {
    bestCard.mockResolvedValue({ data: { ...response(), rankings: [ranking({
      milestoneValue: 500,
      milestones: [milestone({ counted: true, countedValue: 500, wouldUnlock: true }),
        milestone({ key: 'first_year_bonus', name: 'First-year spend bonus', verification: 'PARTIAL', progressPct: 20, spendRemaining: 400000 })],
    })] } });
    render(<BestCardSearch />);
    fireEvent.click(await screen.findByRole('button', { name: /find best card/i }));
    await screen.findByText('Use this');
    expect(screen.getByText(/\+₹500 conditional/)).toBeTruthy();
    expect(screen.getByText('Unverified')).toBeTruthy();
  });

  it('hides milestone amounts while privacy masking is on', async () => {
    usePrivacyStore.setState({ masked: true });
    bestCard.mockResolvedValue({ data: { ...response(), rankings: [ranking({ milestones: [milestone()] })] } });
    render(<BestCardSearch />);
    fireEvent.click(await screen.findByRole('button', { name: /find best card/i }));
    await screen.findByText('Use this');
    const row = await screen.findByTestId('milestone-row');
    expect(row.textContent).not.toContain('8,000');
  });

  it('shows no bar when there is no data, rather than a made-up zero', async () => {
    bestCard.mockResolvedValue({ data: { ...response(), rankings: [ranking({
      milestones: [milestone({ status: 'NO_DATA', progressPct: null, eligibleSpend: null, spendRemaining: null })],
    })] } });
    render(<BestCardSearch />);
    fireEvent.click(await screen.findByRole('button', { name: /find best card/i }));
    await screen.findByText('Use this');
    expect(screen.queryByRole('progressbar')).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: /milestone/ }));
    expect(screen.getByText(/Not counted: Fees, charges and interest/)).toBeTruthy();
  });

  it('shows why the top card won, its fees, and the perk reminders without opening the notes', async () => {
    bestCard.mockResolvedValue({ data: { ...response(), rankings: [ranking({
      why: 'Beats IndusInd by ₹751.00 (₹751.00 more in rewards).',
      friction: 236, frictionNotes: ['Forex markup 2% + GST: ₹236.00.'],
      reminders: ['Boarding Edge: upload the boarding pass on SmartBuy. Window: 3 days before to 6 days after the trip.'],
    })] } });
    render(<BestCardSearch />);
    fireEvent.change(await screen.findByLabelText('Currency'), { target: { value: 'FOREIGN_CURRENCY' } });
    fireEvent.click(screen.getByRole('button', { name: /find best card/i }));
    await screen.findByText('Use this');
    expect(bestCard.mock.calls.at(-1)?.[0]).toMatchObject({ foreignSpend: 'FOREIGN_CURRENCY' });
    expect(screen.getByText(/Beats IndusInd by/)).toBeTruthy();
    expect(screen.getByText(/after ₹236/)).toBeTruthy();
    expect(screen.getByRole('list', { name: 'Reminders for this purchase' }).textContent).toContain('3 days before to 6 days after');
    fireEvent.click(screen.getByRole('button', { name: /2 notes/ }));
    expect(screen.getByText('Forex markup 2% + GST: ₹236.00.')).toBeTruthy();
  });

  it('does not send a currency choice for an ordinary rupee purchase', async () => {
    render(<BestCardSearch />);
    fireEvent.click(await screen.findByRole('button', { name: /find best card/i }));
    await waitFor(() => expect(bestCard).toHaveBeenCalled());
    expect(bestCard.mock.calls[0][0].foreignSpend).toBeUndefined();
  });

  it('explains an unset placeholder partner instead of showing a made-up value', async () => {
    render(<BestCardSearch />);
    fireEvent.click(await screen.findByRole('button', { name: /airline mile values/i }));
    const input = await screen.findByLabelText(/Maharaja Club · ₹ per point/);
    expect((input as HTMLInputElement).placeholder).toBe('Set a value');
    expect(screen.getByText(/Placeholder: no value is assumed, so this route is left out until you set one/)).toBeTruthy();

    fireEvent.change(input, { target: { value: '0.8' } });
    expect(screen.queryByText(/Placeholder: no value is assumed/)).toBeNull();
    expect(screen.getAllByText('Your value.').length).toBeGreaterThan(0);
  });
});
