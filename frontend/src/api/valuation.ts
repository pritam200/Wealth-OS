import { apiClient } from './client';

export interface PriceBand {
  from: string;
  to: string;
  observations: number;
  low: number;
  median: number;
  high: number;
  lastClose: number;
  lastClosePercentile: number;
}

export interface StockValuation {
  symbol: string;
  roce: number | null;
  roceStatus: string;
  fiveYearPriceBand: PriceBand | null;
  peBandStatus: string;
  fundamentalsUpdatedAt: string | null;
  notes: string[];
}

export const valuationApi = {
  get: (symbol: string) =>
    apiClient.get<StockValuation>(`/api/market/valuation/${encodeURIComponent(symbol)}`),
};
