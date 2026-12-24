import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, fireEvent, waitFor, act } from '@testing-library/react';
import { Activity, TrendingUp } from 'lucide-react';
import { Amount, MaskedSentence } from '../shared/Amount';
import { MASK_TEXT } from '../../hooks/useMasked';
import { usePrivacyStore } from '../../store/privacyStore';
import { VerificationBadge } from '../portfolio/VerificationBadge';
import { LoadFailure } from '../shared/LoadFailure';
import { MoreSheet } from '../layout/MoreSheet';
import type { NavSection } from '../../navigation/types';
import { AiCopilot } from '../ai/AiCopilot';
import { aiApi } from '../../api/ai';
import type { HoldingDto } from '../../types';

function makeHolding(overrides: Partial<HoldingDto> = {}): HoldingDto {
  return {
    id: 1,
    portfolioId: 10,
    symbol: 'INFY.NS',
    name: 'Infosys Ltd',
    quantity: 10,
    averageCost: 1500,
    currentPrice: 1700,
    investedValue: 15000,
    currentValue: 17000,
    pnl: 2000,
    pnlPercent: 13.33,
    weightPercent: 100,
    valuationBasis: 'MARKET',
    ...overrides,
  };
}

describe('Amount and privacy masking', () => {
  beforeEach(() => {
    usePrivacyStore.setState({ masked: true });
  });

  it('masks amounts and rupee values in sentences when masked=true and reveals when toggled', () => {
    render(
      <div>
        <Amount value="₹1,25,000" />
        <MaskedSentence text="Portfolio gained ₹12,500 today" />
      </div>
    );
    expect(screen.getAllByText(MASK_TEXT)).toHaveLength(1);
    expect(screen.getByText(`Portfolio gained ${MASK_TEXT} today`)).toBeInTheDocument();

    act(() => {
      usePrivacyStore.setState({ masked: false });
    });
    expect(screen.getByText('₹1,25,000')).toBeInTheDocument();
    expect(screen.getByText('Portfolio gained ₹12,500 today')).toBeInTheDocument();
  });
});

describe('VerificationBadge', () => {
  it('renders verified, reconciliation warning, and unverified states', () => {
    const { rerender } = render(<VerificationBadge h={makeHolding({ verificationState: 'VERIFIED', verificationSource: 'CDSL CAS', lastVerifiedAt: '2026-11-10T00:00:00Z' })} />);
    expect(screen.getByText(/verified/i)).toBeInTheDocument();

    rerender(<VerificationBadge h={makeHolding({ verificationState: 'NEEDS_RECONCILIATION', institutionQuantity: 12 })} />);
    expect(screen.getByText(/institution shows 12 units/i)).toBeInTheDocument();

    rerender(<VerificationBadge h={makeHolding({ verificationState: 'UNVERIFIED' })} />);
    expect(screen.getByText('unverified')).toBeInTheDocument();
  });
});

describe('LoadFailure', () => {
  it('renders clear failure copy and invokes retry handler', () => {
    const onRetry = vi.fn();
    render(<LoadFailure what="your portfolio holdings" onRetry={onRetry} />);
    expect(screen.getByText('Could not load your portfolio holdings')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /retry/i }));
    expect(onRetry).toHaveBeenCalledTimes(1);
  });
});

describe('Mobile "More" sheet', () => {
  const sections: NavSection[] = [
    { id: 'markets', label: 'Markets', Icon: TrendingUp, tabs: [{ id: 1, label: 'Trends' }, { id: 2, label: 'Stock Analysis' }] },
    { id: 'wealth', label: 'My Wealth', Icon: Activity, tabs: [{ id: 8, label: 'Overview' }] },
  ];

  it('opens as a labelled dialog, invokes onSelect, and closes on tab pick or Escape', () => {
    const onSelect = vi.fn();
    const onClose = vi.fn();
    render(
      <MoreSheet open sections={sections} activeTab={1} onSelect={onSelect} onClose={onClose} onOpenSearch={() => {}} />
    );
    expect(screen.getByRole('dialog', { name: /all pages/i })).toBeInTheDocument();

    fireEvent.click(screen.getByRole('link', { name: 'My Wealth' }));
    expect(onSelect).toHaveBeenCalledWith(8);
    expect(onClose).toHaveBeenCalledTimes(1);

    fireEvent.keyDown(document.activeElement ?? document.body, { key: 'Escape' });
    expect(onClose).toHaveBeenCalledTimes(2);
  });
});

describe('AiCopilot grounding provenance & error transparency', () => {
  it('displays answer provenance metadata on success and explicit backend error on failure', async () => {
    const chatSpy = vi.spyOn(aiApi, 'chat').mockResolvedValueOnce({
      data: {
        summary: 'Nifty moved +0.45% today.',
        sentiment: 'BULLISH',
        keyInsights: [],
        risks: [],
        opportunities: [],
        recommendations: [],
        rawResponse: 'Nifty moved +0.45% today.',
        dataTimestamp: '2026-12-08T10:00:00Z',
        methodology: 'Grounded market snapshot + NumberGuard',
        assumptions: [],
        limitations: ['Intraday feed delayed 15 minutes'],
        dataSources: ['MarketDataService: live quotes'],
        confidence: 'MEDIUM',
      },
    } as any);

    render(<AiCopilot />);
    fireEvent.click(screen.getByText('Why is Nifty falling today?'));

    await waitFor(() => {
      expect(screen.getByText('Nifty moved +0.45% today.')).toBeInTheDocument();
    });
    expect(screen.getByText(/Grounded market snapshot \+ NumberGuard/)).toBeInTheDocument();
    expect(screen.getByText(/Data as of: 8 Dec, 03:30 pm IST/)).toBeInTheDocument();
    expect(screen.getByText(/Confidence: medium/)).toBeInTheDocument();
    expect(screen.getByText(/Intraday feed delayed 15 minutes/)).toBeInTheDocument();

    chatSpy.mockRejectedValueOnce({
      response: { data: { message: 'No configured AI provider is reachable.' } },
    });
    const input = screen.getByPlaceholderText(/Ask about markets/i);
    fireEvent.change(input, { target: { value: 'Check Reliance' } });
    fireEvent.keyDown(input, { key: 'Enter' });

    await waitFor(() => {
      expect(screen.getByText(/Unable to answer right now: No configured AI provider is reachable\./)).toBeInTheDocument();
    });
    chatSpy.mockRestore();
  });
});
