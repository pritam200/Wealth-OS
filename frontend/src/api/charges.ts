import { apiClient } from './client';

export type ChargeFlagName = 'NEW' | 'INCREASED' | 'UNUSUAL' | 'AVOIDABLE' | 'DISPUTE';
export type ChargeStatusName = 'DETECTED' | 'POSSIBLE' | 'USER_CONFIRMED' | 'REJECTED';

export interface ChargeFlag { flag: ChargeFlagName; reason: string }

export interface Charge {
  id: number;
  institution: string | null;
  accountMask: string | null;
  accountLabel: string | null;
  description: string;
  date: string;
  baseAmount: number;
  gstAmount: number;
  totalAmount: number;
  category: string;
  categoryLabel: string;
  status: ChargeStatusName;
  possible: boolean;
  counted: boolean;
  confidence: number;
  ruleId: string;
  evidence: string | null;
  recurring: boolean;
  expected: boolean;
  flags: ChargeFlag[];
  statementId: number | null;
  sourceType: string;
}

export interface ChargePage {
  items: Charge[];
  page: number;
  size: number;
  totalItems: number;
  countedTotal: number;
  possibleTotal: number;
}

export interface Bucket { key: string; label: string; total: number; base: number; gst: number; count: number }
export interface YearBucket { year: number; total: number; count: number }

export interface AnnualFee {
  institution: string | null;
  accountLabel: string;
  category: string;
  categoryLabel: string;
  lastChargeDate: string;
  lastAmount: number;
  nextRenewal: string;
  estimated: boolean;
  renewalNote: string;
}

export interface Comparison { category: string; categoryLabel: string; accounts: Bucket[]; note: string }

export interface ChargeAlert {
  chargeId: number;
  flag: ChargeFlagName;
  message: string;
  institution: string | null;
  accountLabel: string;
  category: string;
  categoryLabel: string;
  date: string;
  amount: number;
  statementId: number | null;
}

export interface ChargeSummary {
  year: number;
  asOf: string;
  thisMonth: Bucket;
  thisYear: Bucket;
  flaggedCount: number;
  flaggedAmount: number;
  avoidableCount: number;
  avoidableAmount: number;
  possibleCount: number;
  possibleAmount: number;
  byBank: Bucket[];
  byCategory: Bucket[];
  byAccount: Bucket[];
  byMonth: Bucket[];
  yearly: YearBucket[];
  annualFees: AnnualFee[];
  comparison: Comparison[];
  alerts: ChargeAlert[];
  availableYears: number[];
}

export interface ChargeQuery {
  bank?: string;
  account?: string;
  category?: string;
  month?: number | '';
  year?: number | '';
  flag?: ChargeFlagName | '';
  status?: ChargeStatusName | '';
  possibleOnly?: boolean;
  q?: string;
  page?: number;
  size?: number;
}

const clean = <T extends object>(o: T) =>
  Object.fromEntries(Object.entries(o).filter(([, v]) => v !== '' && v !== undefined && v !== null && v !== false));

export const chargesApi = {
  list: (query: ChargeQuery) => apiClient.get<ChargePage>('/api/charges', { params: clean(query) }),
  summary: (year?: number) => apiClient.get<ChargeSummary>('/api/charges/summary', { params: year ? { year } : {} }),
  refresh: () => apiClient.post<{ charges: number; possible: number; removed: number }>('/api/charges/refresh'),
  confirm: (id: number, applyToSimilar = true) => apiClient.post<Charge>(`/api/charges/${id}/confirm`, { applyToSimilar }),
  reject: (id: number, applyToSimilar = true) => apiClient.post<Charge>(`/api/charges/${id}/reject`, { applyToSimilar }),
};
