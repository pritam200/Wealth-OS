import { apiClient } from './client';

export interface Reinvestment {
  id: number;
  amount: number;
  date: string;
  targetFund: string | null;
  note: string | null;
}

export interface MfRedemption {
  id: number;
  symbol: string;
  fundName: string | null;
  unitsRedeemed: number;
  navAtRedemption: number;
  redeemedAmount: number;
  investedValueAtRedemption: number;
  redemptionDate: string;
  holdingPeriodDays: number;
  gainType: 'STCG' | 'LTCG';
  capitalGain: number;
  /** For SPECIFIED/OTHER funds short-term gains are priced at the 30% slab — a ceiling. */
  estimatedTax: number;
  /** Fund tax type used for this sale; null/UNKNOWN for sales booked before it was known. */
  taxTreatment?: FundTaxType | null;
  reinvestedAmount: number;
  status: 'ACTIVE' | 'COMPLETED';
  reinvestments: Reinvestment[];
  cashRemaining: number;
  folio?: string | null;
  redemptionType?: 'REDEMPTION' | 'SWITCH_OUT' | string;
  /** IN_PROGRESS: units have left the fund and the payout is on its way to the bank. */
  proceedsStatus?: 'IN_PROGRESS' | 'SETTLED';
  /** Proceeds estimated at the applicable NAV while the payout is in progress. */
  estimatedProceeds?: number | null;
  /** Date the bank credit landed. */
  settlementDate?: string | null;
}

export const isProceedsInProgress = (r: Pick<MfRedemption, 'proceedsStatus'>) => r.proceedsStatus === 'IN_PROGRESS';

/** The rupees still on their way to the bank for an in-progress redemption; 0 once settled. */
export const pendingProceeds = (r: MfRedemption) =>
  isProceedsInProgress(r) ? (r.estimatedProceeds ?? r.redeemedAmount ?? 0) : 0;

export interface DeploymentTranche {
  label: string;
  amount: number;
  percentOfTotal: number;
  trigger: string;
}

export interface DeploymentPlan {
  tranches: DeploymentTranche[];
  suitableFunds: string[];
  basis: string;
}

export interface ReinvestmentRequest {
  amount: number;
  date?: string;
  targetFund?: string;
  note?: string;
}

export type FundTaxType = 'EQUITY_ORIENTED' | 'SPECIFIED' | 'OTHER' | 'UNKNOWN';
export const isSlabTaxedFund = (t?: string | null) => t === 'SPECIFIED' || t === 'OTHER';

/* ── Per-scheme terms the user enters from the scheme documents (mirrors SchemeTermsService.View) ── */
export interface SchemeTerms {
  schemeCode: string;
  schemeName: string | null;
  amfiCategory: string | null;
  exitLoadDays: number | null;
  exitLoadPercent: number | null;
  /** e.g. "1% if redeemed within 365 days", or a "Not entered" prompt. */
  exitLoad: string;
  taxTreatment: FundTaxType;
  taxTreatmentEntered: boolean;
  taxBasis: string | null;
  source: string | null;
  updatedAt: string | null;
}
export interface SchemeTermsUpdate {
  exitLoadDays: number | null;
  exitLoadPercent: number | null;
  taxTreatment: Exclude<FundTaxType, 'UNKNOWN'> | null;
  source: string;
}
export const schemeTermsApi = {
  held: () => apiClient.get<SchemeTerms[]>('/api/mf/terms'),
  save: (schemeCode: string, u: SchemeTermsUpdate) =>
    apiClient.put<SchemeTerms>(`/api/mf/terms/${encodeURIComponent(schemeCode)}`, u),
};

export const redemptionApi = {
  list: () => apiClient.get<MfRedemption[]>('/api/redemptions'),
  getDeploymentPlan: (id: number) => apiClient.get<DeploymentPlan>(`/api/redemptions/${id}/deployment-plan`),
  recordReinvestment: (id: number, req: ReinvestmentRequest) =>
    apiClient.post<MfRedemption>(`/api/redemptions/${id}/reinvestments`, req),
};
