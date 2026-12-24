import { apiClient } from './client';
import type { InvestmentDecision, Confidence, Horizon } from './decision';

/* ── Portfolio context (mirrors backend PortfolioContext) ──────────────── */

export interface PortfolioExposure {
  label: string;
  value: number;
  percentOfTotalAssets: number | null;
  percentOfEquity: number | null;
  holdingCount: number;
  sector: string | null;
}

export interface PortfolioFlag {
  type: 'SINGLE_STOCK' | 'SECTOR' | 'ASSET_ALLOCATION' | 'LEVERAGE';
  label: string;
  percent: number | null;
  severity: 'HIGH' | 'MODERATE';
  message: string;
}

export interface PortfolioContext {
  stocksValue: number; mfValue: number; fdValue: number; rdValue: number;
  epfValue: number; otherAssetsValue: number; cashValue?: number; redemptionProceedsPending?: number; loansOutstanding: number;
  cardDues?: number; totalLiabilities?: number;
  totalAssets: number; netWorth: number;
  equityPercent: number | null; debtPercent: number | null; otherPercent: number | null; cashPercent?: number | null;
  holdingsAtCost?: number; valueAtCost?: number; holdingsStale?: number; valueStale?: number;
  equityInvested: number; equityCurrent: number; equityPnl: number; equityPnlPercent: number | null;
  stockCount: number; mfCount: number;
  topStockExposures: PortfolioExposure[];
  sectorExposures: PortfolioExposure[];
  concentrationFlags: PortfolioFlag[];
  sectorCoveragePercent: number | null;
  sectorScopeNote: string;
  dataQuality: 'FULL' | 'PARTIAL';
  dataGaps: string[];
}

/* ── Action buckets ──────────────────────────────────────────────────────
   Mirrors backend TodaysActionsResponse — every entry carries the decision engine's full
   InvestmentDecision, the same one the stock, fund and advisor screens show. There is no
   gain-based "book profit" bucket: a holding is trimmed only when the engine says PARTIAL SELL. */

export type AssetType = 'STOCK' | 'MF' | 'PORTFOLIO' | 'SUBSCRIPTION';

export interface BuyAction {
  decision: InvestmentDecision;
  symbol: string; name: string; assetType: AssetType;
  currentValue: number; currentPercentOfEquity: number | null;
  /** A ceiling from the position limit, never a suggested buy amount. */
  maxAddWithoutBreachingGuideline: number | null;
  guideline: string;
  suggestedAmount: number | null; sizingBasis: string;
  why: string; risk: string | null;
  confidence: Confidence | null;
  dataAsOf: string | null;
}

export interface SellReduceAction {
  decision: InvestmentDecision;
  symbol: string; name: string; assetType: AssetType;
  currentValue: number; pnlPercent: number | null;
  action: 'FULL_EXIT' | 'REDUCE';
  why: string; risk: string | null; sizing: string | null; taxImpact: string | null;
  confidence: Confidence | null;
}

export interface HoldAction {
  decision: InvestmentDecision;
  symbol: string; name: string; assetType: AssetType;
  currentValue: number; pnlPercent: number | null; why: string;
}

export interface WatchAction {
  /** Absent for portfolio-level items. */
  decision?: InvestmentDecision | null;
  symbol: string | null; name: string; assetType: AssetType;
  condition: string; why: string;
}

export interface NotAnalysed {
  decision?: InvestmentDecision | null;
  symbol: string; name: string; assetType: AssetType; reason: string;
}

export interface TodaysActionsResponse {
  generatedAt: string;
  scopeNote: string;
  horizon: Horizon;
  horizonAssumed: boolean;
  portfolioContext: PortfolioContext;
  buy: BuyAction[];
  sellReduce: SellReduceAction[];
  hold: HoldAction[];
  watch: WatchAction[];
  notAnalysed: NotAnalysed[];
}

export const todaysActionsApi = {
  get: (horizon?: Horizon | null) =>
    apiClient.get<TodaysActionsResponse>('/api/todays-actions', { params: horizon ? { horizon } : undefined }),
};
