import { apiClient } from './client';

export type RecurringInvestmentType = 'SIP' | 'PPF' | 'NPS' | 'STOCK_SIP' | 'ETF_SIP' | 'BROKER_RECURRING';
export type SipFrequency = 'MONTHLY' | 'WEEKLY' | 'QUARTERLY';

export interface RecurringInvestmentRequest {
  type: RecurringInvestmentType;
  frequency?: SipFrequency;
  label: string;
  linkedSymbol?: string;
  sourceAccountId?: number;
  mandateRef?: string;
  amount: number;
  startDate?: string;
  tenureMonths?: number;
  status?: string;
}

export interface RecurringInvestmentUpdateRequest {
  amount?: number;
  status?: 'ACTIVE' | 'PAUSED' | 'COMPLETED' | 'CANCELLED';
  frequency?: SipFrequency;
  sourceAccountId?: number;
  linkedSymbol?: string;
  label?: string;
  mandateRef?: string;
}

export interface InstallmentStatus {
  dueDate: string;
  /** PARTIAL = bought less than scheduled; FAILED = debit recorded as failed; PAUSED = schedule paused then. */
  status: 'COMPLETED' | 'PARTIAL' | 'FAILED' | 'MISSED' | 'PAUSED' | 'UPCOMING';
  /** The amount the schedule asked for on that date. */
  expectedAmount?: number | null;
  actualAmount: number | null;
  note?: string | null;
}

export interface AmountChange {
  changedAt: string;
  field: string;
  oldValue: string | null;
  newValue: string | null;
}

export interface RecurringInvestmentResponse {
  id: number;
  type: RecurringInvestmentType;
  frequency?: SipFrequency;
  label: string;
  linkedSymbol: string | null;
  sourceAccountId: number | null;
  mandateRef?: string | null;
  amount: number;
  startDate: string;
  nextInstallmentDate?: string | null;
  tenureMonths: number | null;
  status: string;
  installments: InstallmentStatus[];
  completedCount: number;
  missedCount: number;
  partialCount?: number;
  failedCount?: number;
  pausedCount?: number;
  amountHistory: AmountChange[];
}

export const recurringInvestmentApi = {
  list: () => apiClient.get<RecurringInvestmentResponse[]>('/api/recurring-investments'),
  add: (r: RecurringInvestmentRequest) => apiClient.post<RecurringInvestmentResponse>('/api/recurring-investments', r),
  update: (id: number, r: RecurringInvestmentUpdateRequest) =>
    apiClient.patch<RecurringInvestmentResponse>(`/api/recurring-investments/${id}`, r),
  delete: (id: number) => apiClient.delete(`/api/recurring-investments/${id}`),
};
