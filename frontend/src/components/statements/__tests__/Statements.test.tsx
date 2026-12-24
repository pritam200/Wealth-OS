import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, fireEvent, waitFor, within } from '@testing-library/react';
import type { StatementDetail, StatementSummary } from '../../../api/statements';
import { statementsApi } from '../../../api/statements';
import { StatementsTable } from '../StatementsTable';
import { StatementDrawer } from '../StatementDrawer';
import { StatementUploadDialog } from '../StatementUploadDialog';
import { StatementsPage } from '../../../pages/statements/StatementsPage';
import { fmtIST } from '../statementFormat';

vi.mock('../../../api/statements', async () => {
  const actual = await vi.importActual<typeof import('../../../api/statements')>('../../../api/statements');
  return {
    ...actual,
    statementsApi: {
      list: vi.fn(), institutions: vi.fn(), detail: vi.fn(), file: vi.fn(), download: vi.fn(), preview: vi.fn(),
      transactions: vi.fn(), failedRows: vi.fn(), reprocess: vi.fn(), upload: vi.fn(), backfill: vi.fn(),
    },
  };
});

const api = vi.mocked(statementsApi, true);

function statement(over: Partial<StatementSummary> = {}): StatementSummary {
  return {
    id: 1, type: 'CREDIT_CARD', typeLabel: 'Credit card', institution: 'HDFC Bank', accountMask: '4321',
    periodStart: '2026-03-01', periodEnd: '2026-03-31', statementDate: '2026-04-02', importedAt: '2026-04-03T04:30:00Z',
    originalFilename: 'hdfc-mar.pdf', format: 'PDF', source: 'GMAIL', processingStatus: 'PROCESSED',
    reconciliationStatus: 'RECONCILED', processingNote: null, extractedCount: 42, importedCount: 40, duplicateCount: 2,
    failedCount: 0, passwordProtected: false, sizeBytes: 20480, arrivalCount: 1, exactDuplicate: false,
    probableDuplicate: false, probableDuplicateOfId: null, lastProcessedAt: '2026-04-03T04:31:00Z', ...over,
  };
}

function detailOf(st: StatementSummary): StatementDetail {
  return {
    statement: st, sha256: 'a'.repeat(64), linkedCount: 3, linkedByType: { CARD_TRANSACTION: 3 }, duplicates: [],
    arrivals: [{
      id: 9, source: 'GMAIL', gmailMessageId: 'msg-1234567890', originalFilename: 'hdfc-mar.pdf', sender: 'alerts@hdfcbank.net',
      subject: 'Your statement', receivedAt: '2026-04-03T04:30:00Z', importedAt: '2026-04-03T04:30:30Z',
    }],
  };
}

beforeEach(() => {
  vi.clearAllMocks();
  api.institutions.mockResolvedValue({ data: { institutions: ['HDFC Bank'] } } as never);
  api.transactions.mockResolvedValue({ data: { total: 0, items: [] } } as never);
  api.failedRows.mockResolvedValue({ data: [] } as never);
});

describe('StatementsTable', () => {
  it('shows status, reconciliation and duplicate badges and opens a row', () => {
    const onOpen = vi.fn();
    render(<StatementsTable onOpen={onOpen} items={[
      statement(),
      statement({ id: 2, processingStatus: 'LOCKED', passwordProtected: true, reconciliationStatus: 'NOT_RECONCILED', exactDuplicate: true, arrivalCount: 2, originalFilename: 'locked.pdf' }),
      statement({ id: 3, processingStatus: 'PARTIAL', reconciliationStatus: 'DIFFERENCES', probableDuplicate: true, probableDuplicateOfId: 1, failedCount: 4, originalFilename: 'dup.pdf' }),
    ]} />);

    expect(screen.getByText('Processed')).toBeInTheDocument();
    expect(screen.getByText('Reconciled')).toBeInTheDocument();
    expect(screen.getByText('Locked')).toBeInTheDocument();
    expect(screen.getByText('Password needed')).toBeInTheDocument();
    expect(screen.getByText(/Exact duplicate ×2/)).toBeInTheDocument();
    expect(screen.getByText('Differences found')).toBeInTheDocument();
    expect(screen.getByText(/Probable duplicate of #1/)).toBeInTheDocument();
    expect(screen.getByText('4 failed')).toBeInTheDocument();
    // the masked account never shows more than the last four
    expect(screen.getAllByText(/•••• 4321/).length).toBeGreaterThan(0);

    fireEvent.click(screen.getByRole('button', { name: /Open locked\.pdf/ }));
    expect(onOpen).toHaveBeenCalledWith(2);
  });

  it('prints import times in IST', () => {
    expect(fmtIST('2026-04-03T04:30:00Z')).toContain('10:00');
    expect(fmtIST('2026-04-03T04:30:00Z')).toContain('IST');
  });
});

describe('StatementsPage', () => {
  it('requests with the chosen filters and shows an empty state when nothing matches', async () => {
    api.list.mockResolvedValue({ data: { items: [statement()], page: 0, size: 20, total: 1, totalPages: 1 } } as never);
    render(<StatementsPage />);
    expect(await screen.findByText('hdfc-mar.pdf · PDF')).toBeInTheDocument();

    api.list.mockResolvedValue({ data: { items: [], page: 0, size: 20, total: 0, totalPages: 0 } } as never);
    fireEvent.change(screen.getByLabelText('Type'), { target: { value: 'BANK' } });
    fireEvent.change(screen.getByLabelText('Year'), { target: { value: String(new Date().getFullYear()) } });

    await waitFor(() => expect(api.list).toHaveBeenLastCalledWith(expect.objectContaining({
      type: 'BANK', year: new Date().getFullYear(), page: 0,
    })));
    expect(await screen.findByText('No statements match these filters')).toBeInTheDocument();
  });

  it('says so when the list fails to load instead of showing an empty list', async () => {
    api.list.mockRejectedValue(new Error('boom'));
    render(<StatementsPage />);
    expect(await screen.findByText(/Could not load your statements/)).toBeInTheDocument();
  });

  it('searches after a short pause', async () => {
    api.list.mockResolvedValue({ data: { items: [], page: 0, size: 20, total: 0, totalPages: 0 } } as never);
    render(<StatementsPage />);
    await waitFor(() => expect(api.list).toHaveBeenCalled());
    fireEvent.change(screen.getByPlaceholderText('Search file, bank or account'), { target: { value: 'icici' } });
    await waitFor(() => expect(api.list).toHaveBeenLastCalledWith(expect.objectContaining({ q: 'icici' })));
  });
});

describe('StatementDrawer', () => {
  it('shows details and the arrivals, and reprocess reports its result', async () => {
    const st = statement({ processingStatus: 'FAILED', processingNote: 'Parser found no rows' });
    api.detail.mockResolvedValue({ data: detailOf(st) } as never);
    api.reprocess.mockResolvedValue({ data: {
      statementId: 1, processingStatus: 'PROCESSED', reconciliationStatus: 'RECONCILED',
      extracted: 10, imported: 3, duplicates: 7, failed: 0, message: null,
    } } as never);
    const onChanged = vi.fn();

    render(<StatementDrawer statementId={1} onClose={() => {}} onChanged={onChanged} />);
    expect(await screen.findByText('Parser found no rows')).toBeInTheDocument();
    expect(screen.getByText(/alerts@hdfcbank\.net/)).toBeInTheDocument();

    fireEvent.click(screen.getByRole('button', { name: 'Reprocess' }));
    expect(await screen.findByText(/10 extracted · 3 newly booked · 7 already recorded · 0 failed/)).toBeInTheDocument();
    expect(api.reprocess).toHaveBeenCalledWith(1, { password: undefined, institution: undefined });
    expect(onChanged).toHaveBeenCalled();
  });

  it('asks for the password of a locked file and sends it with the reprocess', async () => {
    const st = statement({ processingStatus: 'LOCKED', passwordProtected: true });
    api.detail.mockResolvedValue({ data: detailOf(st) } as never);
    api.reprocess.mockResolvedValue({ data: {
      statementId: 1, processingStatus: 'LOCKED', reconciliationStatus: 'NOT_RECONCILED',
      extracted: 0, imported: 0, duplicates: 0, failed: 0, message: 'The password did not open the file.',
    } } as never);

    render(<StatementDrawer statementId={1} onClose={() => {}} />);
    const pw = await screen.findByLabelText('PDF password');
    fireEvent.change(pw, { target: { value: 'secret1' } });
    fireEvent.click(screen.getByRole('button', { name: 'Reprocess' }));

    await waitFor(() => expect(api.reprocess).toHaveBeenCalledWith(1, { password: 'secret1', institution: undefined }));
    expect(await screen.findByText(/The password did not open the file/)).toBeInTheDocument();
  });

  it('previews a PDF from a blob URL and releases it on close', async () => {
    const create = vi.fn(() => 'blob:preview-1');
    const revoke = vi.fn();
    Object.assign(URL, { createObjectURL: create, revokeObjectURL: revoke });
    api.detail.mockResolvedValue({ data: detailOf(statement()) } as never);
    api.file.mockResolvedValue({ data: new Blob(['%PDF-1.4'], { type: 'application/pdf' }) } as never);

    const { unmount } = render(<StatementDrawer statementId={1} onClose={() => {}} />);
    fireEvent.click(await screen.findByRole('tab', { name: /Original/ }));
    const obj = await screen.findByLabelText('Statement PDF');
    expect(obj).toHaveAttribute('data', 'blob:preview-1');
    unmount();
    expect(revoke).toHaveBeenCalledWith('blob:preview-1');
  });

  it('renders a CSV preview as a table', async () => {
    api.detail.mockResolvedValue({ data: detailOf(statement({ format: 'CSV', originalFilename: 'a.csv' })) } as never);
    api.preview.mockResolvedValue({ data: { kind: 'TABLE', truncated: true, rows: [['Date', 'Narration'], ['01/03/2026', 'SALARY']] } } as never);

    render(<StatementDrawer statementId={1} onClose={() => {}} />);
    fireEvent.click(await screen.findByRole('tab', { name: /Original/ }));
    const table = await screen.findByRole('table', { name: 'File preview' });
    expect(within(table).getByText('SALARY')).toBeInTheDocument();
    expect(screen.getByText(/Showing the first 2 rows/)).toBeInTheDocument();
  });

  it('lists failed rows with their reasons', async () => {
    api.detail.mockResolvedValue({ data: detailOf(statement({ failedCount: 1 })) } as never);
    api.failedRows.mockResolvedValue({ data: [{ rowIndex: 7, rawText: '??/?? bad', reason: 'Could not read the date' }] } as never);

    render(<StatementDrawer statementId={1} onClose={() => {}} />);
    fireEvent.click(await screen.findByRole('tab', { name: /Failed rows/ }));
    expect(await screen.findByText('Could not read the date')).toBeInTheDocument();
  });
});

describe('StatementUploadDialog', () => {
  it('will not upload without a file, then uploads with the chosen type', async () => {
    api.upload.mockResolvedValue({ data: { statement: detailOf(statement()), newStatement: true, exactDuplicate: false, message: 'Stored', processing: null } } as never);
    const onUploaded = vi.fn();
    render(<StatementUploadDialog open onClose={() => {}} onUploaded={onUploaded} />);

    fireEvent.click(screen.getByRole('button', { name: 'Upload' }));
    expect(await screen.findByText(/Choose a PDF, CSV or Excel file first/)).toBeInTheDocument();
    expect(api.upload).not.toHaveBeenCalled();

    const file = new File(['x'], 'stmt.pdf', { type: 'application/pdf' });
    fireEvent.change(screen.getByLabelText('File'), { target: { files: [file] } });
    fireEvent.change(screen.getByLabelText('Statement type'), { target: { value: 'BANK' } });
    fireEvent.click(screen.getByRole('button', { name: 'Upload' }));

    await waitFor(() => expect(onUploaded).toHaveBeenCalled());
    expect(api.upload).toHaveBeenCalledWith(file, expect.objectContaining({ type: 'BANK' }));
  });
});
