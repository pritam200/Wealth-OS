import { apiClient } from './client';

export type Recommendation = 'STRONG_BUY' | 'BUY' | 'HOLD' | 'PARTIAL_SELL' | 'SELL' | 'AVOID' | 'INSUFFICIENT_DATA';
export type Confidence = 'HIGH' | 'MEDIUM' | 'LOW';
export type Horizon = 'SHORT' | 'MEDIUM' | 'LONG' | 'VERY_LONG';
export type DataGrade = 'VERIFIED' | 'PARTIALLY_VERIFIED' | 'INSUFFICIENT';
export type EvidenceKind = 'FACT' | 'CALCULATION' | 'ASSUMPTION' | 'OPINION';

export interface Evidence {
  kind: EvidenceKind; label: string; value: string | null;
  source: string | null; asOf: string | null; note: string | null;
}

export interface Dimension {
  name: string;
  /** −2…+2; null when the dimension could not be assessed. */
  score: number | null;
  coverage: number;
  status: 'AVAILABLE' | 'PARTIAL' | 'MISSING';
  findings: string[];
  evidence: Evidence[];
  /** Each measured input behind the score — the Evidence Centre. */
  signals?: Signal[];
}

export interface SignalInput { name: string; value: string | null; source: string | null; asOf: string | null }

export interface Signal {
  /** Stable across runs: `<dimension>.<signal>`. */
  id: string; dimension: string; name: string; value: string | null;
  formula: string | null; inputs: SignalInput[]; threshold: string | null;
  /** Component score −2…+2; null for context that is shown but not scored. */
  score: number | null; weight: number; interpretation: string | null; kind: EvidenceKind;
  source: string | null; sourceUrl: string | null; dataAsOf: string | null;
  comparison: string | null; limitation: string | null;
}

export interface ScoreTrailStep {
  dimension: string; score: number | null; weight: number; contribution: number | null;
  coverage: number; status: string; signalCount: number;
}

export interface ScoreTrail {
  steps: ScoreTrailStep[]; composite: number | null; coverage: number; baseRule: string;
  adjustments: string[]; finalLabel: string; snapshotId: string;
}

export type Materiality = 'HIGH' | 'MEDIUM' | 'LOW';
export type Verification = 'VERIFIED' | 'CORROBORATED' | 'UNVERIFIED';

export interface MarketEvent {
  id: string; headline: string; publisher: string; url: string | null; publishedAt: string | null; retrievedAt: string;
  category: string; materiality: Materiality; sentiment: 'POSITIVE' | 'NEGATIVE' | 'NEUTRAL'; impact: string;
  horizon: string; official: boolean; verification: Verification; ageDays: number; current: boolean; alsoReportedBy: string[];
}

export interface NewsDigest {
  events: MarketEvent[]; sourcesOk: string[]; sourcesFailed: string[];
  droppedUndated: number; droppedOld: number; droppedUnrelated: number; mergedDuplicates: number;
  retrievedAt: string; method: string;
}

export interface MarketContext {
  index: string; level: number | null; asOf: string | null; sma200: number | null; aboveSma200: boolean | null;
  return1M: number | null; return3M: number | null; return12M: number | null; drawdownFromHigh: number | null;
  volatility1Y: number | null; vix: number | null; vixAsOf: string | null;
  regime: 'UPTREND' | 'SIDEWAYS' | 'DOWNTREND' | 'CORRECTION' | 'BEAR_MARKET' | 'UNKNOWN';
  interpretation: string; unavailable: string[]; source: string; sourceUrl: string;
}

export interface ForecastCalibration { tests: number; coverage: number | null; medianAbsError: number | null; verdict: string }

export interface ForecastBand {
  horizon: string; days: number; status: 'AVAILABLE' | 'INSUFFICIENT_HISTORY'; windows: number; independentWindows: number;
  bear: number | null; base: number | null; bull: number | null;
  bearValue: number | null; baseValue: number | null; bullValue: number | null;
  lossFrequency: number | null; calibration: ForecastCalibration | null; note: string | null;
  /** VOLATILITY up to 6 months (σ of the last 120 sessions), EMPIRICAL from 12 months (past windows). */
  method: 'VOLATILITY' | 'EMPIRICAL';
}

export interface ScenarioForecast {
  status: 'AVAILABLE' | 'INSUFFICIENT_HISTORY' | 'STALE_DATA' | 'DATA_QUALITY_WARNING';
  method: string; asOf: string | null; startValue: number | null;
  horizons: ForecastBand[]; assumptions: string[]; limitations: string[];
  /** Why no range is shown, when the price series was refused. */
  note?: string | null;
}

export interface ConcentrationDisclosure {
  schemeCode: string | null; fundName: string | null; asOf: string | null;
  status: 'USED' | 'STALE' | 'MISSING'; fundPctOfAssets: number | null;
}

/** What the single-stock and sector caps were measured on. Percentages are null when unknown. */
export interface Concentration {
  basis: 'LOOK_THROUGH' | 'LOOK_THROUGH_PARTIAL' | 'DIRECT_ONLY_FALLBACK' | 'DIRECT_ONLY';
  singleStockPctOfAssets: number | null; directPctOfAssets: number | null; viaFundsPctOfAssets: number | null;
  sectorPctOfEquity: number | null; directSectorPctOfEquity: number | null; sector: string | null;
  matchedBy: 'ISIN' | 'NAME' | null; disclosures: ConcentrationDisclosure[]; warnings: string[];
}

export const CONCENTRATION_LABEL: Record<Concentration['basis'], string> = {
  LOOK_THROUGH: 'Look-through', LOOK_THROUGH_PARTIAL: 'Look-through (partial)',
  DIRECT_ONLY_FALLBACK: 'Direct-only (fallback)', DIRECT_ONLY: 'Direct-only (no funds held)',
};

export interface QualityCheck { name: string; passed: boolean; critical: boolean; detail: string }

export interface ActionPlan {
  entry: string | null; exit: string | null; positionSizing: string | null; stopLoss: string | null;
  reconsiderIf: string[] | null; taxAndCost: string | null;
}

export interface Source { name: string; url: string | null; asOf: string | null; role: string | null }

export interface InvestmentDecision {
  instrumentType: 'STOCK' | 'MUTUAL_FUND';
  symbol: string; name: string | null; schemeCode: string | null;
  price: number | null; priceDate: string | null; priceKind: string | null; priceSource: string | null;
  generatedAt: string;
  recommendation: Recommendation; recommendationLabel: string;
  confidence: Confidence; horizon: Horizon; horizonLabel: string; horizonAssumed: boolean;
  compositeScore: number | null; summary: string; holdJustification: string | null;
  dimensions: Dimension[]; keyReasons: string[]; risks: string[];
  scoreTrail?: ScoreTrail | null; news?: NewsDigest | null; marketContext?: MarketContext | null;
  forecast?: ScenarioForecast | null;
  actionPlan: ActionPlan | null; alternative: string | null;
  dataQuality: DataGrade; qualityChecks: QualityCheck[]; dataGaps: string[];
  concentration?: Concentration | null;
  sources: Source[]; assumptions: Evidence[];
  engineVersion: string; methodology: string | null; disclaimer: string | null;
}

export interface FundDecisionRequest { symbol?: string; fundName?: string; schemeCode?: string; horizon?: Horizon }

export interface RecommendationOutcome {
  id: number; symbol: string; name: string | null; instrumentType: string; recommendation: Recommendation;
  confidence: Confidence; horizon: Horizon; recordedAt: string; priceThen: number | null; priceNow: number | null;
  returnPct: number | null; benchmarkReturnPct: number | null; excessPct: number | null; daysElapsed: number;
  verdict: 'CORRECT' | 'INCORRECT' | 'TOO_EARLY' | 'NO_CALL'; currentRecommendation: Recommendation | null;
  thesisStillValid: boolean | null; summary: string | null;
}

/**
 * A response without a known recommendation (a partial body from a proxy or an older backend) is
 * rejected here, so every caller takes its existing error path instead of rendering a verdict
 * it cannot describe.
 */
function requireDecision<R extends { data: unknown }>(res: R): R {
  const rec = (res.data as Partial<InvestmentDecision> | null)?.recommendation;
  if (!rec || !(rec in RECOMMENDATION_META)) throw new Error('The analysis response was incomplete.');
  return res;
}

export const decisionApi = {
  stock: (symbol: string, horizon?: Horizon, signal?: AbortSignal) =>
    apiClient.get<InvestmentDecision>(`/api/decision/stock/${encodeURIComponent(symbol)}`, { params: horizon ? { horizon } : {}, signal })
      .then(requireDecision),
  fund: (req: FundDecisionRequest, signal?: AbortSignal) =>
    apiClient.post<InvestmentDecision>('/api/decision/mf', req, { signal }).then(requireDecision),
  history: () => apiClient.get<RecommendationOutcome[]>('/api/decision/history'),
  scenarios: (symbol: string, signal?: AbortSignal) =>
    apiClient.get<ScenarioForecast>('/api/decision/scenarios', { params: { symbol }, signal }).then(r => r.data),
  scenarioIndices: () => apiClient.get<Record<string, string>>('/api/decision/scenarios/indices').then(r => r.data),
};

export const HORIZONS: { value: Horizon; label: string }[] = [
  { value: 'SHORT', label: '0–1 yr' },
  { value: 'MEDIUM', label: '1–3 yrs' },
  { value: 'LONG', label: '3–5 yrs' },
  { value: 'VERY_LONG', label: '5–10+ yrs' },
];

export type Tone = 'buy' | 'hold' | 'sell' | 'none';

/** Display metadata. INSUFFICIENT_DATA is deliberately styled unlike HOLD so "no decision" never reads as "do nothing". */
export const RECOMMENDATION_META: Record<Recommendation, { label: string; short: string; tone: Tone }> = {
  STRONG_BUY:        { label: 'Strong buy',   short: 'STRONG BUY',   tone: 'buy' },
  BUY:               { label: 'Buy',          short: 'BUY',          tone: 'buy' },
  HOLD:              { label: 'Hold',         short: 'HOLD',         tone: 'hold' },
  PARTIAL_SELL:      { label: 'Partial sell', short: 'PARTIAL SELL', tone: 'sell' },
  SELL:              { label: 'Sell',         short: 'SELL',         tone: 'sell' },
  AVOID:             { label: 'Avoid',        short: 'AVOID',        tone: 'sell' },
  INSUFFICIENT_DATA: { label: 'Insufficient data — do not make a decision yet', short: 'NO DECISION', tone: 'none' },
};

export const TONE_CLASS: Record<Tone, string> = {
  buy:  'text-bull bg-bull/10 border-bull/30',
  hold: 'text-gray-300 bg-surface-hover border-surface-border',
  sell: 'text-bear bg-bear/10 border-bear/30',
  none: 'text-gray-500 bg-transparent border-dashed border-gray-700',
};

export const GRADE_META: Record<DataGrade, { label: string; cls: string }> = {
  VERIFIED:           { label: 'Verified',           cls: 'text-bull border-bull/30' },
  PARTIALLY_VERIFIED: { label: 'Partially verified', cls: 'text-neutral border-neutral/30' },
  INSUFFICIENT:       { label: 'Insufficient',       cls: 'text-bear border-bear/30' },
};
