import { apiClient } from './client';
import type { Confidence, Horizon, MarketContext, NewsDigest, Recommendation } from './decision';

export interface RedFlag { code: string; severity: 'HIGH' | 'MEDIUM'; message: string; signalId: string | null }

export interface LensView {
  id: string; title: string; description: string; criteria: string; available: boolean;
  unavailableReason: string | null; members: string[];
}

export interface PersonalFit {
  symbolOrCode: string; recommendation: Recommendation; recommendationLabel: string; held: boolean;
  suggestedAmount: number | null; sectorPctNow: number | null; sectorPctAfter: number | null;
  fitScore: number; notes: string[]; holdJustification: string | null;
}

export interface StockMetrics {
  pe: number | null; pb: number | null; roe: number | null; debtToEquity: number | null; dividendYield: number | null;
  revenueGrowth: number | null; earningsGrowth: number | null; profitMargin: number | null; cashConversion: number | null;
  freeCashflowCr: number | null; volatility1Y: number | null; maxDrawdown3Y: number | null;
  relativeStrength12M: number | null; return12M: number | null; rsi14: number | null;
  aboveSma200: boolean | null; sma200Rising: boolean | null; breakout: boolean; high52: number | null; low52: number | null;
}

export interface StockCandidate {
  symbol: string; name: string | null; sector: string | null; industry: string | null;
  marketCapCr: number | null; capBand: 'LARGE' | 'MID' | 'SMALL' | null; price: number | null; priceDate: string | null;
  recommendation: Recommendation; recommendationLabel: string; confidence: Confidence | null; composite: number | null;
  dataQuality: string | null; scores: Record<string, number | null>; metrics: StockMetrics; redFlags: RedFlag[];
  lenses: string[]; lensReasons: Record<string, string>; snapshotId: string | null; financial: boolean;
}

export interface ScanStatus {
  state: 'SCANNING' | 'READY' | 'NOT_STARTED'; startedAt: string | null; finishedAt: string | null;
  universe: number; scanned: number; failed: number; insufficient: number;
}

export interface StockDiscovery {
  status: ScanStatus; market: MarketContext | null; lenses: LensView[]; candidates: StockCandidate[];
  best: StockCandidate[]; forYou: PersonalFit[]; horizon: Horizon; methodology: string; limitations: string[];
}

export interface FundMetrics {
  return1Y: number | null; return3Y: number | null; return5Y: number | null; rolling3YAvg: number | null;
  rolling3YMin: number | null; volatility: number | null; maxDrawdown3Y: number | null; sharpe: number | null;
  sortino: number | null; lastNavDate: string | null; historyYears: number | null;
}

export interface FundCandidate {
  schemeCode: string; name: string; category: string; bucket: string; recommendation: Recommendation;
  recommendationLabel: string; confidence: Confidence; composite: number | null; dataQuality: string;
  scores: Record<string, number | null>; percentiles: Record<string, number | null>; metrics: FundMetrics;
  redFlags: RedFlag[]; lenses: string[]; lensReasons: Record<string, string>;
  trackedIndex: string | null; trackingGapVsPeers: number | null; reasons: string[];
}

export interface FundCategory {
  category: string; bucket: string; universe: number; withHistory: number; loading: boolean;
  builtAt: string | null; candidates: FundCandidate[];
}

export interface FundDiscovery {
  bucket: string; categories: FundCategory[]; lenses: LensView[]; best: FundCandidate[]; forYou: PersonalFit[];
  market: MarketContext | null; horizon: Horizon; methodology: string; limitations: string[];
}

export interface MarketIntel { market: MarketContext; news: NewsDigest }

export const FUND_BUCKETS: { value: string; label: string }[] = [
  { value: 'LARGE_CAP', label: 'Large cap' },
  { value: 'FLEXI_CAP', label: 'Flexi cap' },
  { value: 'MID_CAP', label: 'Mid cap' },
  { value: 'SMALL_CAP', label: 'Small cap' },
  { value: 'LARGE_AND_MID_CAP', label: 'Large & mid cap' },
  { value: 'MULTI_CAP', label: 'Multi cap' },
  { value: 'ELSS', label: 'ELSS (tax saving)' },
  { value: 'INDEX', label: 'Index funds & ETFs' },
  { value: 'HYBRID', label: 'Hybrid' },
  { value: 'DEBT', label: 'Debt' },
  { value: 'LIQUID', label: 'Liquid' },
  { value: 'INTERNATIONAL', label: 'International' },
  { value: 'SECTORAL_THEMATIC', label: 'Sectoral / thematic' },
  { value: 'OTHER', label: 'Other (incl. value/contra, FoF)' },
];

export const discoverApi = {
  stocks: (horizon?: Horizon, signal?: AbortSignal) =>
    apiClient.get<StockDiscovery>('/api/discover/stocks', { params: horizon ? { horizon } : {}, signal }),
  funds: (bucket: string, horizon?: Horizon, signal?: AbortSignal) =>
    apiClient.get<FundDiscovery>('/api/discover/funds', { params: { bucket, ...(horizon ? { horizon } : {}) }, signal }),
  market: (signal?: AbortSignal) => apiClient.get<MarketIntel>('/api/discover/market', { signal }),
};
