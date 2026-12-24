import { apiClient } from './client';
import type { PortfolioExposure, PortfolioFlag } from './todaysActions';

/* ── Mirrors backend RebalancingSuggestionsResponse — a read-only concentration report. Drift
   from the user's own target mix is AllocationPlanResponse. Nothing here is ever executed. ── */

export interface AssetClassExposure {
  label: string;
  value: number;
  percentOfTotalAssets: number | null;
}

export interface TaxImpact {
  unitsSold: number;
  grossProceeds: number;
  exitLoad: number;
  shortTermGain: number;
  longTermGain: number;
  exemptionUsed: number;
  tax: number;
  netProceeds: number;
  deferralAdvice: string | null;
  caveats: string[];
}

export interface TrimSuggestion {
  triggerType: 'SINGLE_STOCK' | 'SECTOR' | 'ALLOCATION';
  triggerLabel: string;
  symbol: string;
  name: string;
  currentValue: number;
  currentPercent: number | null;
  basis: string;
  suggestedSellUnits: number;
  suggestedSellValue: number;
  selectionReason: string | null;
  reason: string;
  taxImpact: TaxImpact | null;
  taxImpactGap: string | null;
}

export interface RebalancingSuggestionsResponse {
  generatedAt: string;
  totalAssets: number;
  assetClassBreakdown: AssetClassExposure[];
  sectorBreakdown: PortfolioExposure[];
  concentrationFlags: PortfolioFlag[];
  trimSuggestions: TrimSuggestion[];
  dataGaps: string[];
  scopeNote: string;
}

/* ── Target mix (mirrors backend AllocationPlanResponse) ── */
export type AssetClass = 'EQUITY' | 'DEBT' | 'GOLD' | 'CASH' | 'OTHER';
export const ASSET_CLASSES: AssetClass[] = ['EQUITY', 'DEBT', 'GOLD', 'CASH', 'OTHER'];
export type TargetMix = Partial<Record<AssetClass, number>>;

export interface AllocationDrift {
  assetClass: AssetClass;
  value: number;
  actualPct: number;
  targetPct: number;
  /** Allowed drift: the smaller of 5 points and 25% of the target. */
  bandPts: number;
  driftPts: number;
  outOfBand: boolean;
  /** Rupees to add (positive) or remove (negative) to sit on target. */
  gap: number;
}

export interface NewMoneyPlan {
  amount: number;
  split: TargetMix;
  after: AllocationDrift[];
  /** New money that would reach the target with no sale; null when a 0% class is held. */
  toReachTarget: number | null;
}

export interface AllocationPlanResponse {
  targetsSet: boolean;
  targets: TargetMix;
  measuredTotal: number;
  drift: AllocationDrift[];
  unclassified: { name: string; value: number; reason: string }[];
  newMoney: NewMoneyPlan | null;
  sellAlternatives: TrimSuggestion[];
  notes: string[];
}

export const rebalancingApi = {
  getSuggestions: () => apiClient.get<RebalancingSuggestionsResponse>('/api/rebalancing/suggestions'),
  getTargets: () => apiClient.get<TargetMix>('/api/rebalancing/targets'),
  saveTargets: (t: TargetMix) => apiClient.put<TargetMix>('/api/rebalancing/targets', t),
  getPlan: (newMoney?: number) =>
    apiClient.get<AllocationPlanResponse>('/api/rebalancing/plan', { params: { newMoney } }),
};
