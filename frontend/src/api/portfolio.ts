import { apiClient } from './client';
import type { Portfolio, PortfolioSummary, TransactionDto } from '../types';

export interface IntegrityIssue {
  holdingId: number;
  symbol: string;
  name: string;
  type: 'UNVERIFIABLE_NAME' | 'DUPLICATE_FOLIO' | 'DUPLICATE_DISPLAY_NAME' | 'DUPLICATE_SYMBOL' | 'DUPLICATE_ISIN' | string;
  description: string;
  currentValue: number;
}

export interface IntegrityReport {
  totalHoldings: number;
  issueCount: number;
  issues: IntegrityIssue[];
}

export interface MergedGroup {
  symbol: string;
  keptHoldingId: number;
  removedHoldingIds: string[];
}

export interface MergeSummary {
  groupsMerged: number;
  holdingsMerged: number;
  groups: MergedGroup[];
  /** Groups not merged because the rows share an identical trade. */
  skipped?: string[];
}

export interface TimeWeightedReturn {
  from: string; to: string;
  cumulativePercent: number | null; annualisedPercent: number | null;
  periodsUsed: number; periodsSkipped: number;
  /** Holdings left out of one or more months, with the reason. */
  excluded: string[];
}

export const portfolioApi = {
  list: () =>
    apiClient.get<Portfolio[]>('/api/portfolios'),

  create: (name: string, description?: string) =>
    apiClient.post<Portfolio>('/api/portfolios', { name, description }),

  getSummary: (id: number) =>
    apiClient.get<PortfolioSummary>(`/api/portfolios/${id}/summary`),

  /** Every portfolio the user owns, totalled on the server — use this, not a sum of getSummary calls. */
  getCombinedSummary: () =>
    apiClient.get<PortfolioSummary>('/api/portfolios/combined-summary'),

  /** Time-weighted return over the last `months` months, all holdings; annualised only from a year. */
  timeWeightedReturn: (months = 12) =>
    apiClient.get<TimeWeightedReturn>('/api/portfolios/time-weighted-return', { params: { months } }).then(r => r.data),

  addHolding: (portfolioId: number, data: {
    symbol: string; name: string; quantity: number;
    price: number; transactionDate: string; charges?: number;
    folio?: string; broker?: string; isin?: string;
  }) => apiClient.post(`/api/portfolios/${portfolioId}/holdings`, data),

  removeHolding: (portfolioId: number, holdingId: number) =>
    apiClient.delete(`/api/portfolios/${portfolioId}/holdings/${holdingId}`),

  sellHolding: (portfolioId: number, holdingId: number, quantity: number, salePrice: number, tradeDate?: string) =>
    apiClient.post(`/api/portfolios/${portfolioId}/holdings/${holdingId}/sell`, { quantity, salePrice, tradeDate }),

  transferHolding: (fromPortfolioId: number, holdingId: number, toPortfolioId: number, quantity: number, transferDate?: string) =>
    apiClient.post(`/api/portfolios/${fromPortfolioId}/holdings/${holdingId}/transfer`, { toPortfolioId, quantity, transferDate }),

  recordDemerger: (portfolioId: number, body: { symbol: string; newSymbol: string; ratioFrom: number; ratioTo: number; costApportionmentShare: number; effectiveDate?: string }) =>
    apiClient.post(`/api/portfolios/${portfolioId}/corporate-actions/demerger`, body),

  updateHolding: (portfolioId: number, holdingId: number,
    patch: { quantity?: number; averageCost?: number; currentPrice?: number; investedAmount?: number; broker?: string; folio?: string; buyDate?: string; xirr?: number }) =>
    apiClient.put(`/api/portfolios/${portfolioId}/holdings/${holdingId}`, patch),

  recalculate: () => apiClient.post('/api/portfolios/recalculate', {}),
  rebuild: () => apiClient.post<{ status: string; holdingsFixed: number }>('/api/portfolios/rebuild', {}),

  getTransactions: (portfolioId: number, holdingId: number) =>
    apiClient.get<TransactionDto[]>(`/api/portfolios/${portfolioId}/holdings/${holdingId}/transactions`),

  getRecentMfTransactions: (days = 7) =>
    apiClient.get<TransactionDto[]>('/api/portfolios/mf-transactions', { params: { days } }),

  integrityCheck: () =>
    apiClient.get<IntegrityReport>('/api/portfolios/integrity-check'),

  // Safely merges holdings that hold the exact same symbol across more than one portfolio
  // (the portfolio-fragmentation bug) into one, combining quantity/average cost and
  // preserving every transaction — never touches merely similarly-named holdings.
  mergeDuplicateSymbols: () =>
    apiClient.post<MergeSummary>('/api/portfolios/merge-duplicate-symbols', {}),
};
