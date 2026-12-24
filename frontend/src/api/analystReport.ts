import { apiClient } from './client';
import type { FundDecisionRequest, Horizon } from './decision';

export const MISSING = 'MISSING / NOT SCORED';

export interface EngineAudit {
  rating: string; ratingLabel: string; confidence: string | null; horizon: string | null; horizonLabel: string | null;
  horizonAssumed: boolean; composite: number | null; baseRule: string | null; adjustments: string[];
  checksPassed: number; checksTotal: number; failedChecks: string[]; lowConfidenceFallback: boolean;
  singleHoldingCap: string; sectorCap: string; thematicCap: string;
  /** Look-through, Look-through (partial), Direct-only (fallback), Direct-only (no funds held), or Not evaluated. */
  capsBasis: string; capsScope: string;
  /** One line per held fund: which monthly disclosure was used, or why it was not. */
  capsDisclosures: string[];
  /** LOOKTHROUGH_PARTIAL data-quality warnings; they never change the rating. */
  capsWarnings: string[];
  summary: string | null; holdJustification: string | null;
}

/** One input line; `value` null means MISSING / NOT SCORED, with `note` saying why. */
export interface ReportRow { id: string; label: string; value: string | null; asOf: string | null; source: string | null; note: string | null }

export interface ReportNewsItem {
  id: string; date: string; headline: string; publisher: string | null; url: string | null; materiality: string | null;
  sentiment: string | null; engineEffect: string | null;
  classification: 'HOLD_BACK_RISK' | 'NEUTRAL_SUPPORTIVE' | null; commentary: string | null;
}

export interface ReportPillar {
  pillar: string; score: number | null; weightPct: number | null; status: string; coverage: number;
  findings: string[]; commentary: string | null; evidence: string[];
}

export interface Claim { text: string; evidence: string[] }

export interface Narrative {
  executiveVerdict: Claim | null; operatingReality: Claim | null; debtAndSolvency: Claim | null;
  governanceAndLiquidity: Claim | null; compoundingVsCyclicality: Claim | null; balanceSheetTrajectory: Claim | null;
  priceVsFundamentals: Claim | null;
}

export interface AnalystReport {
  status: 'OK' | 'UNAVAILABLE'; statusReason: string | null; assetType: 'STOCK' | 'MUTUAL_FUND';
  symbol: string; name: string | null; ratingDate: string | null; audit: EngineAudit;
  snapshot: ReportRow[]; trend: ReportRow[]; news: ReportNewsItem[]; pillars: ReportPillar[]; scenarios: ReportRow[];
  missingLedger: string[]; narrative: Narrative | null; removedFigures: string[];
  model: string | null; promptVersion: string; generatedAt: string;
}

const LONG = { timeout: 600_000 };

export const analystReportApi = {
  stock: (symbol: string, horizon?: Horizon, refresh = false) =>
    apiClient.get<AnalystReport>(`/api/analyst-report/stock/${encodeURIComponent(symbol)}`, {
      ...LONG, params: { ...(horizon ? { horizon } : {}), refresh },
    }).then(r => r.data),
  fund: (req: FundDecisionRequest, refresh = false) =>
    apiClient.post<AnalystReport>('/api/analyst-report/mf', req, { ...LONG, params: { refresh } }).then(r => r.data),
};
