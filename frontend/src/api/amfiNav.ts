import { apiClient } from './client';

export interface AmfiNavResult {
  schemeName: string;
  schemeCode: string;
  nav: number;
  asOf: string;
}

export interface MfPerformanceMetrics {
  schemeCode: string;
  return1Y: number | null;
  return3YCagr: number | null;
  return5YCagr: number | null;
  annualisedVolatility: number | null;
  maxDrawdownPercent: number | null;
  sharpeRatio: number | null;
  sortinoRatio: number | null;
  rolling1YAvg: number | null;
  rolling1YMin: number | null;
  rolling1YMax: number | null;
  rolling3YAvg: number | null;
  rolling3YMin: number | null;
  rolling3YMax: number | null;
  rolling5YAvg: number | null;
  rolling5YMin: number | null;
  rolling5YMax: number | null;
  firstNavDate: string | null;
  lastNavDate: string | null;
  observationCount: number;
  dataQuality: 'FULL' | 'PARTIAL' | 'INSUFFICIENT';
}

// Free official AMFI daily NAV lookup by fuzzy scheme-name match — real data source for
// mutual fund current price, instead of manual-only entry.
export interface FundComparison {
  schemeCode: string;
  benchmarkSymbol: string;
  benchmarkName: string;
  benchmarkAvailable: boolean;
  benchmarkLastDate: string | null;
  benchmarkObservations: number;
  fund1Y: number | null;
  benchmark1Y: number | null;
  excess1Y: number | null;
  fund3YCagr: number | null;
  benchmark3YCagr: number | null;
  excess3YCagr: number | null;
  fund5YCagr: number | null;
  benchmark5YCagr: number | null;
  excess5YCagr: number | null;
  expenseRatioPercent: number | null;
  expenseRatioStatus: 'RECORDED' | 'NOT_RECORDED';
  expenseRatioSource: string | null;
  expenseRatioAsOf: string | null;
  constituentOverlapPercent: number | null;
  constituentOverlapStatus: string;
  notes: string[];
}

export const amfiNavApi = {
  comparison: (schemeCode: string) =>
    apiClient.get<FundComparison>(`/api/mf-nav/${encodeURIComponent(schemeCode)}/comparison`),
  lookup: (name: string) => apiClient.get<AmfiNavResult>('/api/mf-nav', { params: { name } }),
  performance: (schemeCode: string) =>
    apiClient.get<MfPerformanceMetrics>(`/api/mf-nav/${encodeURIComponent(schemeCode)}/performance`),
};
