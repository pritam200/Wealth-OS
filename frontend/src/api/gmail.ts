import { apiClient } from './client';

export interface GmailStatus {
  connected: boolean;
  connectedEmail: string | null;
  lastSyncAt: string | null;
  importedCount: number;
  /** Google rejected the stored token (expired/revoked) — the user must reconnect. */
  needsReconnect?: boolean;
}

export interface SyncLogEntry {
  gmailMessageId: string;
  sender: string;
  subject: string;
  matchedParser: string | null;
  status: string;
  type: string | null;
  detail: string;
  itemsImported: number;
  pipelineSteps: string[] | null;
}

export interface ReconciliationReport {
  emailsProcessed: number;
  attachmentsProcessed: number;
  transactionsFound: number;
  transactionsImported: number;
  duplicatesSkipped: number;
  failedImports: number;
  pdfsPending: number;
  status: 'OK' | 'ACTION_REQUIRED';
  /** "✓ Sync Complete" only when every financial event is accounted for. */
  headline?: string;
  /** Financial events read (or re-read) this run, from every email body and attachment. */
  eventsSeen?: number;
  eventsAccounted?: number;
  eventsUnresolved?: number;
  /** Unresolved events on record in total, including earlier runs. */
  outstandingUnresolved?: number;
  actionItems: string[];
}

export type EventState = 'IMPORTED' | 'DUPLICATE_OF_EXISTING' | 'RESOLVED' | 'REQUIRES_REVIEW'
  | 'RECONCILIATION_REQUIRED' | 'FAILED_WITH_REASON';

/** One financial event found in an email, and where it ended up. */
export interface EmailFinancialEvent {
  id: number;
  gmailMessageId: string;
  eventKey: string;
  itemIndex: number | null;
  sourceKind: 'BODY' | 'ATTACHMENT' | 'EMAIL';
  attachmentName: string | null;
  documentHash: string | null;
  statementProvider: string | null;
  llmProvider: string | null;
  llmModel: string | null;
  promptVersion: string | null;
  extractionMethod: string | null;
  extractedAt: string | null;
  confidence: number | null;
  eventType: string | null;
  eventStatus: string | null;
  amount: number | null;
  currency: string | null;
  eventDate: string | null;
  merchant: string | null;
  instrument: string | null;
  reference: string | null;
  evidence: string | null;
  state: EventState;
  reason: string | null;
  validationStatus: string | null;
  dedupStatus: string | null;
  resolvedBy: string | null;
  lastSeenAt: string | null;
}

export interface UnresolvedEventsView {
  byState: Record<EventState, number>;
  total: number;
  unresolved: number;
  emailsWithUnresolved: number;
  events: { event: EmailFinancialEvent; subject: string | null; sender: string | null }[];
}

export interface EmailManifest {
  gmailMessageId: string;
  subject: string | null;
  sender: string | null;
  emailStatus: string | null;
  status: 'COMPLETE' | 'RECONCILIATION_REQUIRED' | 'NO_FINANCIAL_EVENTS' | 'FAILED';
  attachmentsFound: number | null;
  attachmentsProcessed: number | null;
  attachmentNotes: string | null;
  documentsDetected: number;
  eventsDetected: number;
  eventsImported: number;
  eventsDuplicate: number;
  eventsResolved: number;
  eventsConflict: number;
  eventsUnresolved: number;
  openAttachments: string[];
  events: EmailFinancialEvent[];
}

/** The one shape describing what a sync actually did — previously these figures were split
 *  across the token's lastSyncAt and the nested reconciliation report. */
export interface GmailSyncSummary {
  lastSync: string | null;
  scanned: number;
  newlyImported: number;
  duplicatesSkipped: number;
  failed: number;
  extractedTransactions: number;
  queuedForReview: number;
}

export interface GmailSyncResult {
  imported: number;
  skipped: number;
  failed: number;
  summaries: string[];
  logEntries: SyncLogEntry[];
  error: string | null;
  reconciliation: ReconciliationReport | null;
  stats: GmailSyncSummary | null;
}

export interface ProcessedEmailEntry {
  id: number;
  gmailMessageId: string;
  processedAt: string;
  type: string;
  status: 'IMPORTED' | 'SKIPPED' | 'FAILED' | 'REVIEW_REQUIRED';
  matchedParser: string | null;
  sender: string | null;
  resultSummary: string | null;
}

export interface PipelineStep {
  step: string;
  status: 'OK' | 'FAIL' | 'EMPTY' | 'ERROR' | 'SKIP';
  detail: string;
}

export interface PendingPdf {
  id: number;
  filename: string;
  sender: string;
  subject: string;
  providerKey: string | null;
  status: 'NEEDS_PASSWORD' | 'PASSWORD_FAILED' | 'IMPORTED' | 'IN_REVIEW' | 'NO_TRANSACTION' | 'FAILED' | 'DISMISSED' | 'FAMILY_HELD';
  resultSummary: string | null;
  passwordHint: string | null;
  /** Whose statement it is: the user's, a family member's (never unlocked or imported), or not known. */
  holderRole?: 'SELF' | 'FAMILY' | 'UNKNOWN' | null;
  holderFirstName?: string | null;
  holderAccountTail?: string | null;
  /** The password rule the email states (PAN_UPPER, ACCOUNT_FIRST6, MAILBACK_CUSTOM, …), and a second one it allows. */
  passwordRule?: string | null;
  passwordRuleAlt?: string | null;
  /** That rule in words, worded for the holder ("First 6 digits of your HDFC Bank account number ending 9546"). */
  passwordRuleHint?: string | null;
  pipelineSteps: string | null;
  tradesExtracted: number | null;
  tradesImported: number | null;
  textSnippet: string | null;
  createdAt: string;
  unlockedAt: string | null;
}

export interface PdfUnlockResult {
  unlocked: boolean;
  message: string;
}

export interface SavedPassword {
  id: number;
  providerKey: string;
  passwordHint: string | null;
  createdAt: string;
  updatedAt: string | null;
  lastUsedAt: string | null;
}

/** A sender domain the user added to the banks, brokers and fund houses a sync reads. */
export interface LearnedTemplate {
  id: number;
  senderDomain: string;
  subjectShape: string;
  sample: string | null;
  timesUsed: number;
  lastUsedAt: string | null;
  createdAt: string;
}

export interface FinancialSender {
  id: number;
  domain: string;
  createdAt?: string;
}

export interface ExcludedSender {
  id: number;
  pattern: string;
  label: string | null;
  createdAt: string;
}

// The persistent, queryable counterpart to ReconciliationReport above (which is only a
// one-shot snapshot from the last sync run). This is built from the full ProcessedEmail +
// PendingPdf history for the user, so it survives across page loads. `duplicates` and
// `reconciled` are `null` (not `0`) whenever the backend can't honestly compute them from
// what's persisted — see their *Note fields for exactly why — so treat null and 0 as
// different claims: null means "unknown", 0 means "confirmed zero".
export interface ReconciliationDetailRow {
  gmailMessageId: string;
  subject: string | null;
  sender: string | null;
  matchedParser: string | null;
  status: 'Failed' | 'Unparsed';
  reason: string | null;
  processedAt: string | null;
  source: 'EMAIL' | 'PDF';
}

export interface ReconciliationReportDto {
  imported: number;
  updatedNote: string;
  duplicates: number | null;
  duplicatesNote: string;
  failed: number;
  unparsed: number;
  reconciled: number | null;
  reconciledNote: string;
  excluded: number;
  /** Read in full, no transaction in them — not a gap. */
  notFinancial?: number;
  pdfsAwaitingPassword: number;
  details: ReconciliationDetailRow[];
  generatedAt: string;
}

export const gmailApi = {
  // Returns {error} instead of {url} when Gmail OAuth credentials aren't configured.
  getAuthUrl: () => apiClient.get<{ url: string; error?: string }>('/api/gmail/auth-url'),
  getStatus:  () => apiClient.get<GmailStatus>('/api/gmail/status'),
  triggerSync: () => apiClient.post<GmailSyncResult>('/api/gmail/sync', {}),
  fullResync: () => apiClient.post<GmailSyncResult>('/api/gmail/resync', {}),
  retryFailed: () => apiClient.post<GmailSyncResult>('/api/gmail/retry-failed', {}),
  // Reads the card statement emails of the last ~2½ months that the 14-day sync never reached.
  backfillCardStatements: () => apiClient.post<GmailSyncResult>('/api/gmail/backfill-card-statements', {}, { timeout: 900_000 }),
  disconnect: () => apiClient.delete('/api/gmail/disconnect'),
  getHistory: (limit = 100) => apiClient.get<ProcessedEmailEntry[]>('/api/gmail/history', { params: { limit } }),
  // "Locked statements" — financial emails whose PDF attachment (contract note, margin
  // statement) couldn't be read automatically and no saved password (see below) unlocked
  // it yet. A successful manual unlock saves the password (encrypted) for this sender's
  // provider, so future statements from the same institution unlock automatically.
  getPendingPdfs: () => apiClient.get<PendingPdf[]>('/api/gmail/pending-pdfs'),
  getFamilyPdfs: () => apiClient.get<PendingPdf[]>('/api/gmail/pending-pdfs/family'),
  unlockPdf: (id: number, password: string) =>
    apiClient.post<PdfUnlockResult>(`/api/gmail/pending-pdfs/${id}/unlock`, { password }),
  dismissPdf: (id: number) => apiClient.delete(`/api/gmail/pending-pdfs/${id}`),
  // "Manage Saved Passwords" — view/update/delete the encrypted per-provider passwords
  // saved from past unlocks. The password value itself is never returned by the API.
  getSavedPasswords: () => apiClient.get<SavedPassword[]>('/api/gmail/saved-passwords'),
  updateSavedPassword: (id: number, password: string) =>
    apiClient.put(`/api/gmail/saved-passwords/${id}`, { password }),
  deleteSavedPassword: (id: number) => apiClient.delete(`/api/gmail/saved-passwords/${id}`),
  // Patterns (sender address, client code, folio number, or account-holder name) that should
  // never be auto-imported — e.g. a shared inbox that also receives a parent's account emails.
  getFinancialSenders: () =>
    apiClient.get<{ builtIn: string[]; added: FinancialSender[] }>('/api/gmail/financial-senders'),
  addFinancialSender: (domain: string) => apiClient.post<FinancialSender>('/api/gmail/financial-senders', { domain }),
  removeFinancialSender: (id: number) => apiClient.delete(`/api/gmail/financial-senders/${id}`),
  getLearnedTemplates: () => apiClient.get<LearnedTemplate[]>('/api/gmail/learned-templates'),
  forgetLearnedTemplate: (id: number) => apiClient.delete(`/api/gmail/learned-templates/${id}`),
  getExcludedSenders: () => apiClient.get<ExcludedSender[]>('/api/gmail/excluded-senders'),
  addExcludedSender: (pattern: string, label?: string) =>
    apiClient.post<ExcludedSender>('/api/gmail/excluded-senders', { pattern, label }),
  removeExcludedSender: (id: number) => apiClient.delete(`/api/gmail/excluded-senders/${id}`),
  getContractNoteDebug: () => apiClient.get<PendingPdf[]>('/api/gmail/contract-note-debug'),
  // Persistent, queryable reconciliation report — see ReconciliationReportDto for why
  // `duplicates`/`reconciled` are nullable rather than defaulting to 0.
  getReconciliationReport: () => apiClient.get<ReconciliationReportDto>('/api/gmail/reconciliation-report'),
  // Zero-missed ledger: every financial event found in email, and where it ended up.
  getUnresolvedEvents: () => apiClient.get<UnresolvedEventsView>('/api/gmail/events/unresolved'),
  getEmailManifest: (gmailMessageId: string) =>
    apiClient.get<EmailManifest>(`/api/gmail/emails/${encodeURIComponent(gmailMessageId)}/manifest`),
  resolveEvent: (id: number, note?: string) =>
    apiClient.post<EmailFinancialEvent>(`/api/gmail/events/${id}/resolve`, { note }),
};

/* ── Async sync jobs ──────────────────────────────────────────────────────────────────────
   A full scan is minutes of work and outlives an HTTP request, so syncing now queues a job
   and the UI polls it. The old blocking POST /api/gmail/sync is kept for compatibility but
   should not be used for large windows.                                                   */

export type SyncJobStatus = 'QUEUED' | 'RUNNING' | 'SUCCEEDED' | 'PARTIAL_SUCCESS' | 'RECONCILIATION_REQUIRED' | 'FAILED' | 'CANCELLED';

export interface SyncJob {
  id: number;
  type: 'GMAIL_FULL_SYNC' | 'GMAIL_INCREMENTAL_SYNC' | 'GMAIL_RETRY_FAILED';
  status: SyncJobStatus;
  trigger: 'MANUAL' | 'SCHEDULED' | 'PUSH' | 'RECOVERY';
  itemsTotal?: number | null;
  itemsProcessed?: number | null;
  attempts?: number;
  resultSummary?: string | null;
  lastError?: string | null;
  createdAt?: string;
  startedAt?: string | null;
  finishedAt?: string | null;
}

export const syncJobApi = {
  /** Queues a sync. Returns 202 with the job; incremental unless `full` is set. */
  queueGmail: (opts?: { full?: boolean; lookback?: string }) =>
    apiClient.post<SyncJob>('/api/sync/gmail', {}, {
      params: { full: opts?.full ?? false, lookback: opts?.lookback },
    }),
  get: (id: number) => apiClient.get<SyncJob>(`/api/sync/jobs/${id}`),
  recent: (limit = 10) => apiClient.get<SyncJob[]>('/api/sync/jobs', { params: { limit } }),
};
