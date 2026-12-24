import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import { PointsWalletPanel } from '../PointsWalletPanel';
import { setRewardsPrefs } from '../rewardsPrefs';
import { usePrivacyStore } from '../../../store/privacyStore';
import type { Milestone, WalletCard, WalletResponse } from '../../../api/rewards';
import { milestone } from './fixtures';

const wallet = vi.fn();
const setIssueDate = vi.fn();

vi.mock('../../../api/rewards', () => ({
  rewardsApi: {
    wallet: (q: unknown) => wallet(q),
    setIssueDate: (id: number, d: string | null) => setIssueDate(id, d),
  },
}));
vi.mock('../../../api/card', () => ({ cardApi: { categories: () => Promise.resolve({ data: [] }) } }));

function card(over: Partial<WalletCard> = {}): WalletCard {
  return {
    cardId: 1, cardName: 'HDFC MoneyBack+', issuer: 'HDFC', lastFour: '4286', programKey: 'HDFC_MONEYBACK_PLUS',
    programName: 'HDFC MoneyBack+ CashPoints', currencyName: 'CashPoints', balance: 4000, variantAssumed: false,
    alternativeVariants: [], chosenValue: 800, chosenRoute: null, cashFloorValue: 800, cashFloorRoute: null,
    bestValue: 800, bestRoute: null, options: [], expiryMonths: 24, caveats: [], milestones: [milestone()], ...over,
  };
}

function response(over: Partial<WalletResponse> = {}): WalletResponse {
  return {
    mode: 'BEST_AVAILABLE', goal: null, cards: [card()], totalChosenValue: 800, totalCashFloorValue: 800, totalBestValue: 800,
    notes: ['Balances come from your reward ledger.'], partnerAssumptions: {}, unvaluedCards: [], ...over,
  };
}

beforeEach(() => {
  wallet.mockReset();
  setIssueDate.mockReset();
  wallet.mockResolvedValue({ data: response() });
  setRewardsPrefs({ mode: 'BEST_AVAILABLE', goal: 'CASHBACK', partnerValues: {} });
  usePrivacyStore.setState({ masked: false });
});

describe('PointsWalletPanel', () => {
  it('is the only wallet: one Points Wallet heading, with valued cards and a milestone bar', async () => {
    render(<PointsWalletPanel />);
    await screen.findByText('HDFC MoneyBack+ ·· 4286');
    expect(screen.getAllByRole('heading', { name: /wallet/i })).toHaveLength(1);
    expect(screen.getByRole('progressbar', { name: 'Quarterly spends voucher progress' })).toBeTruthy();
    expect(screen.getByText('₹8,000 to go · 23d')).toBeTruthy();
  });

  it('keeps cards outside the valuation data in a labelled "Not valued yet" section at their saved rate', async () => {
    wallet.mockResolvedValue({ data: response({ unvaluedCards: [
      { cardId: 9, cardName: 'SBI Cashback', issuer: 'SBI', lastFour: '1111', network: 'Visa', balance: 2000,
        savedPointValue: 0.25, savedValue: 500, reason: "This card's reward programme is not in the valuation data." },
      { cardId: 10, cardName: 'Empty card', issuer: 'X', lastFour: null, network: null, balance: 0,
        savedPointValue: 0.25, savedValue: 0, reason: 'none' },
    ] }) });
    render(<PointsWalletPanel />);
    const section = await screen.findByRole('region', { name: 'Not valued yet' });
    expect(section.textContent).toContain('SBI Cashback ·· 1111');
    expect(section.textContent).toContain('₹500');
    expect(section.textContent).toContain('saved rate');
    expect(section.textContent).not.toContain('Empty card');
  });

  it('hides rupee amounts, including milestone and saved-rate figures, while privacy masking is on', async () => {
    usePrivacyStore.setState({ masked: true });
    wallet.mockResolvedValue({ data: response({ unvaluedCards: [
      { cardId: 9, cardName: 'SBI Cashback', issuer: 'SBI', lastFour: '1111', network: 'Visa', balance: 2000,
        savedPointValue: 0.25, savedValue: 500, reason: 'not covered' }] }) });
    render(<PointsWalletPanel />);
    await screen.findByText('SBI Cashback ·· 1111');
    expect(screen.queryByText(/8,000/)).toBeNull();
    expect(screen.queryByText(/500/)).toBeNull();
  });

  it('asks for the issue date when a milestone needs it, saves it and reloads the wallet', async () => {
    const needs: Milestone = milestone({ key: 'welcome', name: 'Welcome voucher', kind: 'WELCOME', status: 'NEEDS_ISSUE_DATE',
      progressPct: null, eligibleSpend: null, spendRemaining: null });
    wallet.mockResolvedValue({ data: response({ cards: [card({ milestones: [needs] })] }) });
    setIssueDate.mockResolvedValue({ data: {} });
    render(<PointsWalletPanel />);
    fireEvent.click(await screen.findByRole('button', { name: /all redemption routes and milestones/i }));
    fireEvent.change(await screen.findByLabelText('Card issued on'), { target: { value: '2026-11-20' } });
    fireEvent.click(screen.getByRole('button', { name: 'Save date' }));
    await waitFor(() => expect(setIssueDate).toHaveBeenCalledWith(1, '2026-11-20'));
    await waitFor(() => expect(wallet.mock.calls.length).toBe(2));
  });
});
