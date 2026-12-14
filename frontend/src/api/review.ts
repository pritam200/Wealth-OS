import { apiClient } from './client';

export type ReviewStatus = 'PENDING' | 'ACCEPTED' | 'EDITED' | 'REJECTED';

/** Why an item is waiting on the user; assigned by the backend, derived client-side when absent. */
export type ReviewGroup =
  | 'DUPLICATE_SUSPECT' | 'MISSING_HISTORY' | 'NEEDS_DETAILS'
  | 'UNVERIFIED_SENDER' | 'RETRY_PENDING' | 'OTHER';

export interface EmailReviewItem {
  id: number;
  reviewGroup?: ReviewGroup | string;
  gmailMessageId?: string;
  sender?: string;
  subject?: string;
  proposedType?: string;
  confidence?: number;
  reviewReason?: string;
  reasoning?: string;
  evidence?: string;
  extractedFields?: string;
  amount?: number;
  transactionDate?: string;
  counterparty?: string;
  status: ReviewStatus;
  resolvedAt?: string;
  resolutionNote?: string;
  createdAt?: string;
}

export interface ReviewDecision {
  decision: 'ACCEPT' | 'EDIT' | 'REJECT';
  correctedType?: string;
  correctedAmount?: number;
  correctedDate?: string;
  correctedCounterparty?: string;
  correctedCategory?: string;
  note?: string;
  /** ACCEPT and REJECT apply to every item of the same kind, now and later, unless false. */
  rememberForSimilar?: boolean;
  /** On EDIT: generalise the correction to similar emails (merchant, type, amount slot, date). Default true. */
  rememberCorrection?: boolean;
  /** Apply this correction as a standing rule at once, even for amounts and dates. */
  alwaysDoThis?: boolean;
  /** On REJECT: mail like this is never a transaction, so skip it from now on. */
  notATransaction?: boolean;
}

/** A remembered accept/reject, applied to every later item of the same kind. */
export interface ReviewRule {
  id: number;
  decision: 'ACCEPT' | 'REJECT';
  sender?: string;
  subject?: string;
  reviewReason?: string;
  proposedType?: string;
  createdAt?: string;
}

/** Something the importer learned from an earlier answer: a spelling, a kind of email, or a field correction. */
export interface LearnedRule {
  type: 'ALIAS' | 'DOC_KIND' | 'FIELD';
  id: number;
  summary: string;
  status: 'ACTIVE' | 'REVOKED';
  confirmCount: number;
  appliesNow: boolean;
  sourceReviewItemId?: number;
  updatedAt?: string;
}

export const learningApi = {
  rules: () => apiClient.get<LearnedRule[]>('/api/learning/rules'),
  /** Stops a learned rule applying; reversible with restore. */
  forget: (type: string, id: number) => apiClient.delete(`/api/learning/${type}/${id}`),
  restore: (type: string, id: number) => apiClient.post(`/api/learning/${type}/${id}/restore`),
};

/** Emails the classifier could not book confidently. Nothing here has been written to a
 *  financial table yet — accepting one imports it through the normal fingerprint-gated path. */
export const reviewApi = {
  list: (all = false) => apiClient.get<EmailReviewItem[]>('/api/review', { params: { all } }),
  count: () => apiClient.get<{ pending: number }>('/api/review/count'),
  decide: (id: number, decision: ReviewDecision) =>
    apiClient.post<EmailReviewItem>(`/api/review/${id}/decision`, decision),
  /** Item id → kind; items sharing a kind are the same question from the same sender. */
  kinds: () => apiClient.get<Record<string, string>>('/api/review/kinds'),
  rules: () => apiClient.get<ReviewRule[]>('/api/review/rules'),
  forgetRule: (id: number) => apiClient.delete(`/api/review/rules/${id}`),
};
