import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import { DecisionReport } from '../DecisionReport';
import { DecisionBadge } from '../DecisionBadge';
import type { InvestmentDecision } from '../../../api/decision';

const get = vi.fn();
const post = vi.fn();
vi.mock('../../../api/client', () => ({ apiClient: { get: (...a: unknown[]) => get(...a), post: (...a: unknown[]) => post(...a) } }));

function decision(over: Partial<InvestmentDecision> = {}): InvestmentDecision {
  return {
    instrumentType: 'STOCK', symbol: 'TCS.NS', name: 'Tata Consultancy Services', schemeCode: null,
    price: 4012.5, priceDate: '2026-12-21', priceKind: 'END_OF_DAY', priceSource: 'Yahoo Finance daily close',
    generatedAt: '2026-12-22T06:00:00Z',
    recommendation: 'BUY', recommendationLabel: 'BUY', confidence: 'MEDIUM',
    horizon: 'LONG', horizonLabel: '3–5 years', horizonAssumed: false,
    compositeScore: 0.62, summary: 'Quality business at a reasonable price.', holdJustification: null,
    dimensions: [{
      name: 'Valuation', score: 0.5, coverage: 0.6, status: 'PARTIAL',
      findings: ['P/E 28 is within a normal range for the business', 'Not available: 5-year P/E band'],
      evidence: [
        { kind: 'FACT', label: 'Trailing P/E', value: '28.1', source: 'Yahoo Finance', asOf: '2026-12-21', note: null },
        { kind: 'CALCULATION', label: 'P/E from price ÷ EPS', value: '27.9', source: null, asOf: null, note: null },
      ],
    }],
    keyReasons: ['ROE 45% sustained', 'Net cash balance sheet', 'Earnings growth 9%'],
    risks: ['IT services demand slowdown'],
    actionPlan: { entry: 'Stagger in three tranches', exit: null, positionSizing: 'Up to 5% of assets', stopLoss: null,
      reconsiderIf: ['ROE falls below 20%'], taxAndCost: null },
    alternative: 'A Nifty IT index fund',
    dataQuality: 'PARTIALLY_VERIFIED',
    qualityChecks: [
      { name: 'Price current', passed: true, critical: true, detail: 'Last close 1 session ago' },
      { name: 'Independent price source', passed: false, critical: false, detail: 'Only one provider connected' },
    ],
    dataGaps: ['ROCE', 'Promoter pledging', 'Interest coverage'],
    sources: [{ name: 'NSE quote page', url: 'https://www.nseindia.com/get-quotes/equity?symbol=TCS', asOf: null, role: 'Verify manually' }],
    assumptions: [{ kind: 'ASSUMPTION', label: 'Risk-free rate', value: '6.5%', source: null, asOf: null, note: null }],
    engineVersion: 'decision-engine/1.0.0', methodology: null, disclaimer: 'Not investment advice.',
    ...over,
  };
}

describe('DecisionReport', () => {
  it('labels each piece of evidence as a fact, calculation or assumption', () => {
    render(<DecisionReport d={decision()} />);
    expect(screen.getByText('Fact')).toBeInTheDocument();
    expect(screen.getByText('Calculated')).toBeInTheDocument();
    expect(screen.getByText('Assumption')).toBeInTheDocument();
  });

  it('shows the data date, quality grade, failed checks and linked sources', () => {
    render(<DecisionReport d={decision()} />);
    expect(screen.getByText('2026-12-21')).toBeInTheDocument();
    expect(screen.getByText(/end-of-day, not real-time/)).toBeInTheDocument();
    expect(screen.getByText(/Data: Partially verified/i)).toBeInTheDocument();
    expect(screen.getByText(/Only one provider connected/)).toBeInTheDocument();
    expect(screen.getByRole('link', { name: /NSE quote page/ })).toHaveAttribute('href', expect.stringContaining('nseindia.com'));
  });

  it('gives the reason to hold when the call is HOLD', () => {
    render(<DecisionReport d={decision({ recommendation: 'HOLD', recommendationLabel: 'HOLD', holdJustification: 'Quality intact; valuation full.' })} />);
    expect(screen.getByText('Why hold:')).toBeInTheDocument();
    expect(screen.getByText('Quality intact; valuation full.')).toBeInTheDocument();
  });

  it('shows no confidence or reasons when there is insufficient data', () => {
    render(<DecisionReport d={decision({
      recommendation: 'INSUFFICIENT_DATA', recommendationLabel: 'INSUFFICIENT DATA — DO NOT MAKE A DECISION YET',
      dataQuality: 'INSUFFICIENT', risks: ['No fundamentals'],
    })} />);
    expect(screen.getByText('INSUFFICIENT DATA — DO NOT MAKE A DECISION YET')).toBeInTheDocument();
    expect(screen.queryByText(/Confidence/)).not.toBeInTheDocument();
    expect(screen.queryByText('Key reasons')).not.toBeInTheDocument();
    expect(screen.getByText('Why no decision')).toBeInTheDocument();
  });

  it('flags an assumed horizon', () => {
    render(<DecisionReport d={decision({ horizonAssumed: true })} />);
    expect(screen.getByText(/Assumed — choose your horizon/)).toBeInTheDocument();
  });
});

describe('DecisionBadge', () => {
  it('never shows insufficient data as HOLD', () => {
    render(<DecisionBadge d={decision({ recommendation: 'INSUFFICIENT_DATA', recommendationLabel: 'INSUFFICIENT DATA — DO NOT MAKE A DECISION YET' })} name="TCS" />);
    expect(screen.getByRole('button')).toHaveTextContent('NO DECISION');
    expect(screen.getByRole('button')).not.toHaveTextContent('HOLD');
  });

  it('opens the full report', () => {
    render(<DecisionBadge d={decision()} name="TCS" />);
    fireEvent.click(screen.getByRole('button', { name: /BUY/ }));
    expect(screen.getByRole('dialog')).toBeInTheDocument();
    expect(screen.getByText('ROE 45% sustained')).toBeInTheDocument();
  });
});

describe('decisionApi', () => {
  beforeEach(() => { get.mockReset(); post.mockReset(); });

  it('calls the /api/decision endpoints', async () => {
    const { decisionApi } = await import('../../../api/decision');
    get.mockResolvedValue({ data: decision() });
    post.mockResolvedValue({ data: decision() });
    await decisionApi.stock('TCS.NS', 'SHORT');
    await decisionApi.fund({ schemeCode: '120503' });
    await waitFor(() => expect(get).toHaveBeenCalled());
    expect(get.mock.calls[0][0]).toBe('/api/decision/stock/TCS.NS');
    expect(get.mock.calls[0][1]).toMatchObject({ params: { horizon: 'SHORT' } });
    expect(post.mock.calls[0][0]).toBe('/api/decision/mf');
  });

  it('rejects a response with no recognised recommendation instead of passing it on', async () => {
    const { decisionApi } = await import('../../../api/decision');
    post.mockResolvedValue({ data: {} });
    get.mockResolvedValue({ data: { ...decision(), recommendation: 'MAYBE' } });
    await expect(decisionApi.fund({ schemeCode: '120503' })).rejects.toThrow(/incomplete/);
    await expect(decisionApi.stock('TCS.NS')).rejects.toThrow(/incomplete/);
  });
});
