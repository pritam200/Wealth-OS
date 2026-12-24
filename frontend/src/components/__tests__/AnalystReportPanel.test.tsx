import { describe, it, expect, vi } from 'vitest';
import { render, screen, fireEvent, waitFor } from '@testing-library/react';
import { AnalystReportPanel } from '../decision/AnalystReportPanel';
import { analystReportApi, MISSING, type AnalystReport } from '../../api/analystReport';
import type { InvestmentDecision } from '../../api/decision';

const decision = {
  instrumentType: 'STOCK', symbol: 'ABC.NS', schemeCode: null, horizon: 'LONG', horizonAssumed: false,
} as unknown as InvestmentDecision;

const report: AnalystReport = {
  status: 'UNAVAILABLE', statusReason: 'The AI provider could not be reached.', assetType: 'STOCK',
  symbol: 'ABC.NS', name: 'ABC Ltd', ratingDate: '2026-12-23',
  audit: {
    rating: 'HOLD', ratingLabel: 'HOLD', confidence: 'MEDIUM', horizon: 'LONG', horizonLabel: '3–5 years', horizonAssumed: false,
    composite: 0.2, baseRule: null, adjustments: [], checksPassed: 5, checksTotal: 6, failedChecks: ['Fundamentals fresh'],
    lowConfidenceFallback: false, singleHoldingCap: 'Not triggered', sectorCap: 'Not triggered', thematicCap: 'Not applicable',
    capsBasis: 'Look-through (partial)', capsScope: 'Direct and through funds.',
    capsDisclosures: ['Fund A (100001): disclosure of 2026-11-30 used', 'Fund B (100002): disclosure of 2026-09-30 is too old — not used'],
    capsWarnings: ['LOOKTHROUGH_PARTIAL: Fund B\'s latest disclosure is dated 2026-09-30, 85 days old (limit 45), so its underlying stocks are not counted (direct-only for this fund).'], summary: null, holdJustification: null,
  },
  snapshot: [{ id: 'S1', label: 'Interest coverage (EBIT ÷ interest)', value: null, asOf: null, source: null, note: 'Interest expense is not in the connected data' }],
  trend: [], news: [], pillars: [], scenarios: [], missingLedger: ['Interest coverage — not connected'],
  narrative: null, removedFigures: [], model: null, promptVersion: 'analyst-report-v1', generatedAt: '2026-12-23T12:00:00Z',
};

describe('AnalystReportPanel', () => {
  it('calls the model only on request and shows missing inputs plainly', async () => {
    const spy = vi.spyOn(analystReportApi, 'stock').mockResolvedValue(report);
    render(<AnalystReportPanel d={decision} />);
    expect(spy).not.toHaveBeenCalled();

    fireEvent.click(screen.getByRole('button', { name: /generate analyst report/i }));
    await waitFor(() => expect(screen.getByText('The AI provider could not be reached.')).toBeInTheDocument());
    expect(spy).toHaveBeenCalledWith('ABC.NS', 'LONG', false);
    expect(screen.getAllByText(MISSING).length).toBeGreaterThan(0);
    expect(screen.getByText(/No AI commentary/)).toBeInTheDocument();
    expect(screen.getByText('HOLD · confidence MEDIUM')).toBeInTheDocument();
    expect(screen.getByText('Look-through (partial)')).toBeInTheDocument();
    expect(screen.getByText(/disclosure of 2026-11-30 used/)).toBeInTheDocument();
    expect(screen.getByText(/85 days old \(limit 45\)/)).toBeInTheDocument();
  });
});
