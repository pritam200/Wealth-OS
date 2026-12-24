import { describe, it, expect } from 'vitest';
import { render, screen, fireEvent, within } from '@testing-library/react';
import { EvidenceCentre, ScoreTrailView, NewsPanel, MarketContextPanel, ForecastPanel } from '../EvidenceCentre';
import type { Dimension, MarketEvent, NewsDigest, ScenarioForecast, ScoreTrail, Signal } from '../../../api/decision';

const signal = (over: Partial<Signal> = {}): Signal => ({
  id: 'fundamentals.debt-equity', dimension: 'Fundamentals', name: 'Debt / equity', value: '2.40',
  formula: 'Total debt ÷ shareholders’ equity', inputs: [{ name: 'Total debt', value: '₹12,000 Cr', source: 'Yahoo Finance', asOf: '2026-09-30' }],
  threshold: '≤ 0.5 strong · ≥ 2.0 weak', score: -1.5, weight: 1, interpretation: 'Highly leveraged for a non-financial company',
  kind: 'CALCULATION', source: 'Yahoo Finance key statistics', sourceUrl: 'https://finance.yahoo.com/quote/X/key-statistics',
  dataAsOf: '2026-09-30', comparison: 'Sector median 0.6', limitation: 'Latest balance sheet only', ...over,
});

const dims: Dimension[] = [{
  name: 'Fundamentals', score: -0.8, coverage: 0.8, status: 'AVAILABLE', findings: [], evidence: [],
  signals: [signal(), signal({ id: 'fundamentals.52w', name: '52-week range', score: null, value: '₹100–₹180', kind: 'FACT' })],
}];

describe('EvidenceCentre', () => {
  it('lists signals and reveals the full proof on demand', () => {
    render(<EvidenceCentre dimensions={dims} />);
    expect(screen.getByText('Debt / equity')).toBeInTheDocument();
    expect(screen.queryByText('Total debt ÷ shareholders’ equity')).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: /Debt \/ equity/ }));
    expect(screen.getByText('Total debt ÷ shareholders’ equity')).toBeInTheDocument();
    expect(screen.getByText('≤ 0.5 strong · ≥ 2.0 weak')).toBeInTheDocument();
    expect(screen.getByText('Sector median 0.6')).toBeInTheDocument();
    expect(screen.getByText('fundamentals.debt-equity')).toBeInTheDocument();
    expect(screen.getByRole('link', { name: /Yahoo Finance key statistics/ })).toHaveAttribute('href', 'https://finance.yahoo.com/quote/X/key-statistics');
  });

  it('marks negatives with a word, not colour alone, and context as not scored', () => {
    render(<EvidenceCentre dimensions={dims} />);
    expect(screen.getAllByLabelText(/Negative, score/).length).toBeGreaterThan(0);
    expect(screen.getByText('Context — not scored')).toBeInTheDocument();
    expect(screen.getByText(/1 negative signal marked/)).toBeInTheDocument();
  });
});

describe('ScoreTrailView', () => {
  it('shows contributions, excluded dimensions, overrides and the snapshot id', () => {
    const trail: ScoreTrail = {
      steps: [
        { dimension: 'Fundamentals', score: 1, weight: 0.4, contribution: 0.4, coverage: 1, status: 'AVAILABLE', signalCount: 5 },
        { dimension: 'Valuation', score: null, weight: 0.3, contribution: null, coverage: 0, status: 'MISSING', signalCount: 0 },
      ],
      composite: 0.57, coverage: 0.7, baseRule: 'Composite ≥ 0.5 → BUY', adjustments: ['Material negative filing — BUY capped at HOLD'],
      finalLabel: 'HOLD', snapshotId: 'abc123def4567890',
    };
    render(<ScoreTrailView trail={trail} />);
    expect(screen.getByText('+0.400')).toBeInTheDocument();
    expect(screen.getByText('excluded (missing)')).toBeInTheDocument();
    expect(screen.getByText('Material negative filing — BUY capped at HOLD')).toBeInTheDocument();
    expect(screen.getByText('abc123def4567890')).toBeInTheDocument();
  });
});

const event = (over: Partial<MarketEvent> = {}): MarketEvent => ({
  id: 'e1', headline: 'Credit rating downgraded by CRISIL', publisher: 'NSE', url: 'https://nseindia.com/x', publishedAt: '2026-12-20T10:00:00',
  retrievedAt: '2026-12-23T06:00:00Z', category: 'CREDIT_RATING', materiality: 'HIGH', sentiment: 'NEGATIVE', impact: 'Raises borrowing cost',
  horizon: 'MEDIUM', official: true, verification: 'VERIFIED', ageDays: 3, current: true, alsoReportedBy: [], ...over,
});

describe('NewsPanel', () => {
  it('separates old items from current ones and reports failed sources', () => {
    const news: NewsDigest = {
      events: [event(), event({ id: 'e2', headline: 'Old board meeting', current: false, ageDays: 90, materiality: 'LOW', sentiment: 'NEUTRAL' })],
      sourcesOk: ['NSE announcements'], sourcesFailed: ['Google News'], droppedUndated: 2, droppedOld: 1, droppedUnrelated: 0, mergedDuplicates: 3,
      retrievedAt: '2026-12-23T06:00:00Z', method: 'rules',
    };
    render(<NewsPanel news={news} />);
    expect(screen.getByText('Credit rating downgraded by CRISIL')).toBeInTheDocument();
    expect(screen.getByLabelText('Material negative event')).toBeInTheDocument();
    expect(screen.getAllByText('Exchange filing').length).toBe(2);
    expect(screen.getByText(/Older than 30 days — not current \(1\)/)).toBeInTheDocument();
    expect(screen.getByText(/Could not reach: Google News/)).toBeInTheDocument();
    expect(screen.getByText(/3 syndicated copies merged/)).toBeInTheDocument();
  });
});

describe('MarketContextPanel', () => {
  it('states the regime in words and lists what is not connected', () => {
    render(<MarketContextPanel m={{
      index: 'Nifty 50', level: 23500, asOf: '2026-12-22', sma200: 24000, aboveSma200: false, return1M: -0.03, return3M: -0.08,
      return12M: 0.02, drawdownFromHigh: -0.12, volatility1Y: 0.14, vix: 21.4, vixAsOf: '2026-12-22', regime: 'CORRECTION',
      interpretation: 'Index is 12% below its high.', unavailable: ['FII/DII flows'], source: 'Yahoo Finance ^NSEI', sourceUrl: 'https://finance.yahoo.com/quote/%5ENSEI',
    }} />);
    expect(screen.getByText('Nifty 50: Correction')).toBeInTheDocument();
    expect(screen.getByText('Below 200-day average')).toBeInTheDocument();
    expect(screen.getByText(/Not connected: FII\/DII flows/)).toBeInTheDocument();
  });
});

describe('ForecastPanel', () => {
  it('shows ranges with calibration and explains unavailable horizons', () => {
    const f: ScenarioForecast = {
      status: 'AVAILABLE', method: 'Empirical windows', asOf: '2026-12-22', startValue: 100,
      horizons: [
        { horizon: '3 months', days: 91, status: 'AVAILABLE', windows: 120, independentWindows: 10, bear: -0.1, base: 0, bull: 0.12,
          bearValue: 90, baseValue: 100, bullValue: 112, lossFrequency: null, calibration: { tests: 40, coverage: 0.8, medianAbsError: 0.06, verdict: 'Well calibrated' },
          note: 'Daily volatility 1.2% (19.0% a year) over the last 120 sessions.', method: 'VOLATILITY' },
        { horizon: '12 months', days: 365, status: 'AVAILABLE', windows: 400, independentWindows: 8, bear: -0.2, base: 0.1, bull: 0.35,
          bearValue: 80, baseValue: 110, bullValue: 135, lossFrequency: 0.25, calibration: { tests: 30, coverage: 0.77, medianAbsError: 0.12, verdict: 'Roughly calibrated' }, note: null, method: 'EMPIRICAL' },
        { horizon: '5 years', days: 1826, status: 'INSUFFICIENT_HISTORY', windows: 0, independentWindows: 0, bear: null, base: null, bull: null,
          bearValue: null, baseValue: null, bullValue: null, lossFrequency: null, calibration: null, note: 'Needs at least 3 independent 5-year windows', method: 'EMPIRICAL' },
      ],
      assumptions: ['History is a guide, not a promise'], limitations: ['No valuation reversion'],
    };
    render(<ForecastPanel f={f} />);
    expect(screen.getByText(/Not a price target/)).toBeInTheDocument();
    const row = screen.getByText('12 months').closest('tr')!;
    expect(within(row).getByText('(-20.0%)')).toBeInTheDocument();
    expect(within(row).getByText('77% of 30 tests')).toBeInTheDocument();
    expect(screen.getByText('Needs at least 3 independent 5-year windows')).toBeInTheDocument();
    const near = screen.getByText('3 months').closest('tr')!;
    expect(within(near).getByText('Volatility band')).toBeInTheDocument();
    expect(within(near).getByText('120 daily returns')).toBeInTheDocument();
    expect(within(row).getByText('Past windows')).toBeInTheDocument();
  });
});
