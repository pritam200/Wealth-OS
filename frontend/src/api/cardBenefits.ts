import { apiClient } from './client';

export type VerificationStatus = 'VERIFIED' | 'PARTIAL' | 'UNVERIFIED' | 'DISCONTINUED';
export type ChangeType = 'ADDED' | 'CHANGED' | 'REMOVED' | 'DISCONTINUED';
export type RefreshStatus = 'RUNNING' | 'SUCCEEDED' | 'PARTIAL' | 'FAILED' | 'SKIPPED';

export interface Benefit {
  id: number; productKey: string; cardName: string; cardVariant: string | null;
  benefitName: string; benefitCategory: string; benefitDescription: string | null; benefitValue: string | null;
  eligibilityRequirements: string | null; minimumSpendingRequirement: string | null; spendingPeriod: string | null;
  usageFrequency: string | null; redemptionProcess: string | null; expiryDate: string | null;
  applicableExclusions: string | null; officialSourceUrl: string | null; sourceDocument: string | null;
  effectiveFrom: string | null; effectiveTo: string | null; lastVerifiedAt: string | null;
  verificationStatus: VerificationStatus; conflictNote: string | null; removedAt: string | null;
}

export interface ProductBenefits {
  productKey: string; cardName: string; variant: string | null;
  /** True while the user has not confirmed which variant they hold: these are possibilities, not facts. */
  candidate: boolean;
  lastRefreshedAt: string | null;
  benefits: Benefit[];
}

export interface VariantOption { productKey: string; cardName: string; variant: string | null }

export interface CardBenefits {
  cardId: number; cardName: string; issuer: string | null; lastFour: string | null;
  supported: boolean; variantConfirmed: boolean; productKey: string | null;
  candidates: VariantOption[]; products: ProductBenefits[];
}

export interface BenefitVersion {
  id: number; benefitId: number | null; productKey: string; benefitName: string; benefitCategory: string;
  changeType: ChangeType; material: boolean; changedFieldsJson: string | null; sourceUrl: string | null;
  runId: number | null; createdAt: string;
}

export interface RefreshRun {
  id: number; trigger: string; status: RefreshStatus; startedAt: string; finishedAt: string | null;
  sourcesChecked: number; sourcesChanged: number; sourcesFailed: number; productsProcessed: number;
  benefitsAdded: number; benefitsChanged: number; benefitsRemoved: number; benefitsDiscontinued: number;
  errors: string | null; sourceResultsJson: string | null;
}

export interface RefreshStatusInfo {
  scheduleEnabled: boolean; cron: string | null; zone: string | null; running: boolean; lastRun: RefreshRun | null;
}

export interface RefreshResponse { started: boolean; runId: number | null; message: string }

export const cardBenefitsApi = {
  all: () => apiClient.get<CardBenefits[]>('/api/cards/benefits'),
  history: (cardId: number, limit = 50) =>
    apiClient.get<BenefitVersion[]>(`/api/cards/${cardId}/benefits/history`, { params: { limit } }),
  chooseVariant: (cardId: number, productKey: string) =>
    apiClient.put<CardBenefits>(`/api/cards/${cardId}/benefits/variant`, { productKey }),
  refresh: (cardId?: number) =>
    apiClient.post<RefreshResponse>(cardId == null ? '/api/cards/benefits/refresh' : `/api/cards/${cardId}/benefits/refresh`),
  run: (id: number) => apiClient.get<RefreshRun>(`/api/cards/benefits/runs/${id}`),
  status: () => apiClient.get<RefreshStatusInfo>('/api/cards/benefits/status'),
};
