import { apiClient } from './client';

export type StatementType = 'BANK' | 'CREDIT_CARD' | 'MF_CAS' | 'BROKER' | 'DEMAT' | 'LOAN' | 'FD' | 'OTHER';
export type StatementFormat = 'PDF' | 'CSV' | 'XLS' | 'XLSX' | 'OTHER';
export type ProcessingStatus = 'RECEIVED' | 'LOCKED' | 'PROCESSING' | 'PROCESSED' | 'PARTIAL' | 'FAILED';
export type ReconciliationState = 'NOT_RECONCILED' | 'RECONCILED' | 'DIFFERENCES';

export interface StatementSummary {
  id: number;
  type: StatementType;
  typeLabel: string;
  institution: string | null;
  accountMask: string | null;
  periodStart: string | null;
  periodEnd: string | null;
  statementDate: string | null;
  importedAt: string;
  originalFilename: string | null;
  format: StatementFormat;
  source: 'GMAIL' | 'MANUAL_UPLOAD' | 'INTEGRATION';
  processingStatus: ProcessingStatus;
  reconciliationStatus: ReconciliationState;
  processingNote: string | null;
  extractedCount: number;
  importedCount: number;
  duplicateCount: number;
  failedCount: number;
  passwordProtected: boolean;
  sizeBytes: number;
  arrivalCount: number;
  exactDuplicate: boolean;
  probableDuplicate: boolean;
  probableDuplicateOfId: number | null;
  lastProcessedAt: string | null;
}

export interface StatementArrival {
  id: number;
  source: string;
  gmailMessageId: string | null;
  originalFilename: string | null;
  sender: string | null;
  subject: string | null;
  receivedAt: string | null;
  importedAt: string;
}

export interface DuplicateRef {
  id: number;
  relation: 'EXACT' | 'PROBABLE' | string;
  institution: string | null;
  accountMask: string | null;
  periodStart: string | null;
  periodEnd: string | null;
  originalFilename: string | null;
  importedAt: string;
}

export interface StatementDetail {
  statement: StatementSummary;
  sha256: string;
  arrivals: StatementArrival[];
  duplicates: DuplicateRef[];
  linkedCount: number;
  linkedByType: Record<string, number>;
}

export interface LinkedTransaction {
  entityType: string;
  entityId: number;
  date: string | null;
  description: string | null;
  amount: number | null;
  direction: string | null;
}

export interface TransactionsPage { total: number; items: LinkedTransaction[] }
export interface FailedRow { rowIndex: number; rawText: string | null; reason: string }
export interface TablePreview { kind: 'PDF' | 'TABLE' | 'NONE'; rows: string[][]; truncated: boolean }
export interface PageResponse<T> { items: T[]; page: number; size: number; total: number; totalPages: number }

export interface ReprocessResult {
  statementId: number;
  processingStatus: ProcessingStatus;
  reconciliationStatus: ReconciliationState;
  extracted: number;
  imported: number;
  duplicates: number;
  failed: number;
  message: string | null;
}

export interface UploadResult {
  statement: StatementDetail;
  newStatement: boolean;
  exactDuplicate: boolean;
  message: string;
  processing: ReprocessResult | null;
}

export interface BackfillResult {
  storedFromForwardedMail: number;
  storedFromGmail: number;
  alreadyStored: number;
  originalsUnavailable: number;
  linksAdded: number;
  notes: string[];
}

export interface StatementQuery {
  q?: string;
  type?: StatementType | '';
  year?: number | '';
  institution?: string;
  status?: ProcessingStatus | '';
  page?: number;
  size?: number;
}

const clean = <T extends object>(o: T) =>
  Object.fromEntries(Object.entries(o).filter(([, v]) => v !== '' && v !== undefined && v !== null));

export const statementsApi = {
  list: (query: StatementQuery) =>
    apiClient.get<PageResponse<StatementSummary>>('/api/statements', { params: clean(query) }),
  institutions: () => apiClient.get<{ institutions: string[] }>('/api/statements/institutions'),
  detail: (id: number) => apiClient.get<StatementDetail>(`/api/statements/${id}`),
  /** The original bytes, exactly as stored. The caller turns them into a blob URL for inline viewing. */
  file: (id: number) => apiClient.get<Blob>(`/api/statements/${id}/file`, { responseType: 'blob' }),
  download: (id: number) => apiClient.get<Blob>(`/api/statements/${id}/download`, { responseType: 'blob' }),
  preview: (id: number) => apiClient.get<TablePreview>(`/api/statements/${id}/preview`),
  transactions: (id: number, limit = 500) =>
    apiClient.get<TransactionsPage>(`/api/statements/${id}/transactions`, { params: { limit } }),
  failedRows: (id: number) => apiClient.get<FailedRow[]>(`/api/statements/${id}/failed-rows`),
  reprocess: (id: number, body: { password?: string; institution?: string }) =>
    apiClient.post<ReprocessResult>(`/api/statements/${id}/reprocess`, body),
  upload: (file: File, opts: { type?: StatementType | ''; institution?: string; accountLast4?: string; password?: string }) => {
    const f = new FormData();
    f.append('file', file);
    if (opts.type) f.append('type', opts.type);
    if (opts.institution) f.append('institution', opts.institution);
    if (opts.accountLast4) f.append('accountLast4', opts.accountLast4);
    if (opts.password) f.append('password', opts.password);
    return apiClient.post<UploadResult>('/api/statements/upload', f);
  },
  backfill: (fromGmail: boolean) =>
    apiClient.post<BackfillResult>('/api/statements/backfill', null, { params: { fromGmail } }),
};
