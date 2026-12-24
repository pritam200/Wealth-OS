import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import { DiscoverPage } from '../DiscoverPage';
import { invalidateAll } from '../../../data/queryCache';
import type { StockCandidate, StockDiscovery } from '../../../api/discover';

const get = vi.fn();
vi.mock('../../../api/client', () => ({ apiClient: { get: (...a: unknown[]) => get(...a), post: vi.fn() } }));

const metrics = {
  pe: 22, pb: 4, roe: 0.24, debtToEquity: 0.2, dividendYield: 0.012, revenueGrowth: 0.15, earningsGrowth: 0.18, profitMargin: 0.2,
  cashConversion: 1.1, freeCashflowCr: 500, volatility1Y: 0.22, maxDrawdown3Y: 0.25, relativeStrength12M: 0.05, return12M: 0.18,
  rsi14: 55, aboveSma200: true, sma200Rising: true, breakout: false, high52: 120, low52: 80,
};

const cand = (over: Partial<StockCandidate>): StockCandidate => ({
  symbol: 'AAA', name: 'Alpha Ltd', sector: 'Technology', industry: null, marketCapCr: 150000, capBand: 'LARGE', price: 100, priceDate: '2026-12-22',
  recommendation: 'BUY', recommendationLabel: 'BUY', confidence: 'MEDIUM', composite: 0.8, dataQuality: 'PARTIALLY_VERIFIED', scores: {},
  metrics, redFlags: [], lenses: ['FUNDAMENTALLY_STRONG'], lensReasons: { FUNDAMENTALLY_STRONG: 'ROE 24%, low debt' }, snapshotId: 's1', financial: false, ...over,
});

const discovery: StockDiscovery = {
  status: { state: 'READY', startedAt: null, finishedAt: '2026-12-23T01:00:00Z', universe: 3, scanned: 3, failed: 0, insufficient: 0 },
  market: null,
  lenses: [
    { id: 'FUNDAMENTALLY_STRONG', title: 'Fundamentally strong', description: 'High returns on capital', criteria: 'ROE ≥ 15%', available: true, unavailableReason: null, members: ['AAA'] },
    { id: 'TURNAROUND', title: 'Turnaround', description: 'Recovering businesses', criteria: 'n/a', available: false, unavailableReason: 'Needs multi-year statements', members: [] },
  ],
  candidates: [
    cand({}),
    cand({ symbol: 'BBB', name: 'Beta Ltd', recommendation: 'AVOID', recommendationLabel: 'AVOID', composite: -1.2, lenses: [], lensReasons: {},
      metrics: { ...metrics, roe: 0.05, pe: -3 },
      redFlags: [{ code: 'LOSS_MAKING', severity: 'HIGH', message: 'Loss-making over the last year.', signalId: null }] }),
    cand({ symbol: 'CCC', name: 'Gamma Ltd', sector: 'Energy', recommendation: 'HOLD', recommendationLabel: 'HOLD', composite: 0.2, lenses: [], lensReasons: {} }),
  ],
  best: [cand({})], forYou: [], horizon: 'LONG', methodology: 'Rule-based.', limitations: ['No ROCE'],
};

beforeEach(() => {
  invalidateAll();
  get.mockReset();
  get.mockImplementation((url: string) => {
    if (url === '/api/discover/stocks') return Promise.resolve({ data: discovery });
    return Promise.reject(new Error(`unexpected ${url}`));
  });
});

describe('DiscoverPage — stocks', () => {
  it('shows top ideas, red flags in words and disables unavailable lenses with the reason', async () => {
    render(<DiscoverPage />);
    expect(await screen.findByText('Top-rated stocks right now')).toBeInTheDocument();
    expect(screen.getByText('1 red flag')).toBeInTheDocument();
    const turnaround = screen.getByRole('button', { name: /Turnaround — unavailable/ });
    expect(turnaround).toBeDisabled();
    expect(turnaround).toHaveAttribute('title', expect.stringContaining('Needs multi-year statements'));
    expect(screen.getByText('loss')).toBeInTheDocument();
  });

  it('filters by lens, ROE and red flags without treating missing metrics as zero', async () => {
    render(<DiscoverPage />);
    await screen.findByText('Screener');
    expect(screen.getByText(/^3 matches\b/)).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /Fundamentally strong \(1\)/ }));
    expect(screen.getByText(/^1 match\b/)).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'All' }));
    fireEvent.click(screen.getByLabelText('Hide red-flagged'));
    expect(screen.getByText(/^2 matches\b/)).toBeInTheDocument();
    fireEvent.click(screen.getByLabelText('Hide red-flagged'));
    fireEvent.change(screen.getByLabelText('Min ROE %'), { target: { value: '20' } });
    await waitFor(() => expect(screen.getByText(/^2 matches\b/)).toBeInTheDocument());
  });
});
