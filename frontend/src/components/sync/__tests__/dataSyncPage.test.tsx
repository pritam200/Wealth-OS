import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';

vi.mock('../../../api/review', () => ({
  reviewApi: { list: vi.fn(), kinds: vi.fn(), rules: vi.fn(), decide: vi.fn(), count: vi.fn(), forgetRule: vi.fn() },
  learningApi: { rules: vi.fn(), forget: vi.fn(), restore: vi.fn() },
}));
vi.mock('../../../api/gmail', () => {
  const empty = () => Promise.resolve({ data: [] });
  return {
    gmailApi: {
      getStatus: vi.fn(), getPendingPdfs: vi.fn(), unlockPdf: vi.fn(), dismissPdf: vi.fn(),
      retryFailed: vi.fn(), fullResync: vi.fn(), triggerSync: vi.fn(), getAuthUrl: vi.fn(), disconnect: vi.fn(),
      getHistory: vi.fn(empty), getSavedPasswords: vi.fn(empty), getLearnedTemplates: vi.fn(empty),
      getExcludedSenders: vi.fn(empty), getFinancialSenders: vi.fn(() => Promise.resolve({ data: { builtIn: ['hdfcbank.net'], added: [] } })),
      getReconciliationReport: vi.fn(() => Promise.reject(new Error('n/a'))), getContractNoteDebug: vi.fn(empty),
    },
    syncJobApi: { queueGmail: vi.fn(), get: vi.fn() },
  };
});
vi.mock('../../../api/portfolio', () => ({ portfolioApi: { recalculate: vi.fn(() => Promise.resolve({})) } }));

import { gmailApi, syncJobApi } from '../../../api/gmail';
import { learningApi, reviewApi } from '../../../api/review';
import { DataSyncPage } from '../../../pages/DataSyncPage';

const item = (id: number, reviewReason: string) => ({
  id, status: 'PENDING', proposedType: 'MF_SIP', confidence: 0.9, reviewReason, sender: 'CAMS <a@cams.in>', subject: `S${id}`, amount: 5000,
});

beforeEach(() => {
  vi.clearAllMocks();
  (gmailApi.getStatus as any).mockResolvedValue({ data: {
    connected: true, connectedEmail: 'me@example.com', lastSyncAt: '2026-12-08T14:12:00', importedCount: 76,
  } });
  (gmailApi.getPendingPdfs as any).mockResolvedValue({ data: [
    { id: 1, filename: 'a.pdf', sender: 'Zerodha <z@zerodha.com>', subject: 'CN', providerKey: null, status: 'NEEDS_PASSWORD',
      passwordHint: 'PAN_UPPERCASE', createdAt: '2026-03-01T10:00:00' },
  ] });
  (reviewApi.list as any).mockResolvedValue({ data: [
    item(1, 'Already recorded'), item(2, 'Amount could not be read'), item(3, 'The extractor was unavailable'),
  ] });
  (reviewApi.kinds as any).mockResolvedValue({ data: {} });
  (reviewApi.rules as any).mockResolvedValue({ data: [] });
  (learningApi.rules as any).mockResolvedValue({ data: [] });
});

describe('DataSyncPage', () => {
  it('shows a status header with IST time, and tabs with counts', async () => {
    render(<DataSyncPage />);
    expect(await screen.findByText(/76/)).toBeInTheDocument();
    expect(screen.getByText(/2:12 pm IST/i)).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /Sync now/ })).toBeInTheDocument();

    const toReview = await screen.findByRole('tab', { name: /To review/ });
    expect(within(toReview).getByText('2')).toBeInTheDocument();
    expect(within(screen.getByRole('tab', { name: /Locked statements/ })).getByText('1')).toBeInTheDocument();
    expect(within(screen.getByRole('tab', { name: /Waiting/ })).getByText('1')).toBeInTheDocument();
    expect(screen.getByRole('tab', { name: /Settings & diagnostics/ })).toBeInTheDocument();
    expect(toReview).toHaveAttribute('aria-selected', 'true');
  });

  it('switches tabs, including with the arrow keys', async () => {
    render(<DataSyncPage />);
    const toReview = await screen.findByRole('tab', { name: /To review/ });
    toReview.focus();
    await userEvent.keyboard('{ArrowRight}');
    expect(screen.getByRole('tab', { name: /Locked statements/ })).toHaveAttribute('aria-selected', 'true');
    expect(await screen.findByLabelText('Password for Zerodha')).toBeInTheDocument();
    await userEvent.click(screen.getByRole('tab', { name: /Waiting/ }));
    expect(await screen.findByRole('region', { name: 'Waiting to retry' })).toBeInTheDocument();
    await userEvent.click(screen.getByRole('tab', { name: /Settings & diagnostics/ }));
    expect(await screen.findByRole('button', { name: /Saved passwords/ })).toBeInTheDocument();
    expect(screen.getByRole('button', { name: /Contract note debug view/ })).toBeInTheDocument();
  });

  it('queues a background sync from the primary button', async () => {
    (syncJobApi.queueGmail as any).mockResolvedValue({ data: { id: 9, status: 'SUCCEEDED', type: 'GMAIL_INCREMENTAL_SYNC', trigger: 'MANUAL' } });
    (syncJobApi.get as any).mockResolvedValue({ data: { id: 9, status: 'SUCCEEDED', type: 'GMAIL_INCREMENTAL_SYNC', trigger: 'MANUAL' } });
    render(<DataSyncPage />);
    await userEvent.click(await screen.findByRole('button', { name: /Sync now/ }));
    expect(syncJobApi.queueGmail).toHaveBeenCalledWith(undefined);
  });

  it('keeps the rarer actions in the overflow menu and runs retry through the original endpoint', async () => {
    (gmailApi.retryFailed as any).mockResolvedValue({ data: { imported: 0, skipped: 0, failed: 0, summaries: [], logEntries: [], error: null, reconciliation: null, stats: null } });
    render(<DataSyncPage />);
    await userEvent.click(await screen.findByRole('button', { name: 'More sync actions' }));
    const menu = screen.getByRole('menu');
    for (const name of [/Retry failed/, /Re-scan/, /Full resync/, /Sync history/, /Reconnect Gmail/]) {
      expect(within(menu).getByRole('menuitem', { name })).toBeInTheDocument();
    }
    await userEvent.click(within(menu).getByRole('menuitem', { name: /Retry failed/ }));
    expect(gmailApi.retryFailed).toHaveBeenCalledTimes(1);
  });

  it('asks before a full resync', async () => {
    (gmailApi.fullResync as any).mockResolvedValue({ data: { imported: 0, skipped: 0, failed: 0, summaries: [], logEntries: [], error: null, reconciliation: null, stats: null } });
    render(<DataSyncPage />);
    await userEvent.click(await screen.findByRole('button', { name: 'More sync actions' }));
    await userEvent.click(screen.getByRole('menuitem', { name: /Full resync/ }));
    expect(gmailApi.fullResync).not.toHaveBeenCalled();
    await userEvent.click(screen.getByRole('button', { name: /Yes, run full resync/ }));
    expect(gmailApi.fullResync).toHaveBeenCalledTimes(1);
  });
});
