import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, waitFor, within } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import type { EmailReviewItem } from '../../../api/review';
import type { PendingPdf } from '../../../api/gmail';

vi.mock('../../../api/review', () => ({
  reviewApi: {
    list: vi.fn(), kinds: vi.fn(), rules: vi.fn(), decide: vi.fn(), count: vi.fn(), forgetRule: vi.fn(),
  },
  learningApi: { rules: vi.fn(), forget: vi.fn(), restore: vi.fn() },
}));
vi.mock('../../../api/gmail', () => ({
  gmailApi: { getPendingPdfs: vi.fn(), unlockPdf: vi.fn(), dismissPdf: vi.fn(), retryFailed: vi.fn() },
}));
vi.mock('../../../api/portfolio', () => ({ portfolioApi: { recalculate: vi.fn(() => Promise.resolve({})) } }));

import { learningApi, reviewApi } from '../../../api/review';
import { gmailApi } from '../../../api/gmail';
import { ReviewQueueBody, WaitingRetryBody } from '../../ReviewQueue';
import { usePrivacyStore } from '../../../store/privacyStore';
import { useReviewQueue } from '../useReviewQueue';
import { LockedStatementsPanel } from '../LockedStatementsPanel';
import { usePendingPdfs } from '../usePendingPdfs';

const review = (id: number, over: Partial<EmailReviewItem> = {}): EmailReviewItem => ({
  id, status: 'PENDING', proposedType: 'OTHER_EXPENSE', confidence: 0.95, reviewReason: 'Already recorded',
  sender: 'HDFC Bank <alerts@hdfcbank.net>', subject: `Subject ${id}`, amount: 150000, transactionDate: '2026-03-10', ...over,
});

function Review() {
  const ctl = useReviewQueue();
  return <><ReviewQueueBody ctl={ctl} /><WaitingRetryBody ctl={ctl} /></>;
}

function Locked() {
  const ctl = usePendingPdfs();
  return <LockedStatementsPanel ctl={ctl} />;
}

beforeEach(() => {
  vi.clearAllMocks();
  usePrivacyStore.setState({ masked: false });
  (reviewApi.kinds as any).mockResolvedValue({ data: {} });
  (reviewApi.rules as any).mockResolvedValue({ data: [] });
  (learningApi.rules as any).mockResolvedValue({ data: [] });
  (reviewApi.decide as any).mockResolvedValue({ headers: {}, data: {} });
});

describe('review list', () => {
  it('groups items under plain-language headers and shows labels and Indian amounts', async () => {
    (reviewApi.list as any).mockResolvedValue({ data: [
      review(1),
      review(2, { reviewReason: 'Cannot sell 10 — only 4 are held', proposedType: 'STOCK_SELL' }),
      review(3, { proposedType: 'UNKNOWN', confidence: 1, reviewReason: 'Amount could not be read', amount: undefined }),
    ] });
    render(<Review />);
    expect(await screen.findByRole('region', { name: 'Possible duplicates' })).toBeInTheDocument();
    expect(screen.getByRole('region', { name: 'Missing purchase history' })).toBeInTheDocument();
    expect(screen.getByRole('region', { name: 'Needs details' })).toBeInTheDocument();
    expect(screen.getByText('Stock sale')).toBeInTheDocument();
    expect(screen.getByText('Unclassified')).toBeInTheDocument();
    expect(screen.getAllByText(/1,50,000/).length).toBeGreaterThan(0);
    // UNKNOWN never advertises its confidence; real kinds do.
    expect(screen.getAllByTitle('How sure the reader was about the type')).toHaveLength(2);
  });

  it('keeps retry-pending items out of the to-review list and shows them as waiting', async () => {
    (reviewApi.list as any).mockResolvedValue({ data: [
      review(1, { reviewReason: 'Amount could not be read' }),
      review(2, { reviewReason: 'The extractor was unavailable' }),
    ] });
    render(<Review />);
    const waiting = await screen.findByRole('region', { name: 'Waiting to retry' });
    expect(within(waiting).getByText('Subject 2')).toBeInTheDocument();
    expect(screen.queryByRole('region', { name: 'Possible duplicates' })).not.toBeInTheDocument();
    expect(screen.getByRole('region', { name: 'Needs details' })).toBeInTheDocument();
  });

  it('shows the all-caught-up state when empty', async () => {
    (reviewApi.list as any).mockResolvedValue({ data: [] });
    render(<Review />);
    expect(await screen.findByText(/all caught up/i)).toBeInTheDocument();
  });

  it('shows a load failure rather than an empty list', async () => {
    (reviewApi.list as any).mockRejectedValue(new Error('boom'));
    render(<Review />);
    expect(await screen.findAllByText(/Could not load the review queue/)).not.toHaveLength(0);
    expect(screen.queryByText(/all caught up/i)).not.toBeInTheDocument();
  });

  it('shows "+N more like this" for items of the same kind and answers once for them', async () => {
    (reviewApi.list as any).mockResolvedValue({ data: [review(1), review(2), review(3)] });
    (reviewApi.kinds as any).mockResolvedValue({ data: { 1: 'k', 2: 'k', 3: 'k' } });
    render(<Review />);
    expect(await screen.findByText(/more like this/)).toBeInTheDocument();
    expect(screen.getAllByRole('article')).toHaveLength(1);
    await userEvent.click(screen.getByRole('button', { name: /^Accept/ }));
    await waitFor(() => expect(reviewApi.decide).toHaveBeenCalledWith(1, expect.objectContaining({ decision: 'ACCEPT', rememberForSimilar: true })));
  });

  it('rejects every selected item one request at a time after confirmation', async () => {
    (reviewApi.list as any).mockResolvedValue({ data: [review(1), review(2), review(3)] });
    render(<Review />);
    await screen.findByRole('region', { name: 'Possible duplicates' });
    await userEvent.click(screen.getByRole('checkbox', { name: 'Select all in Possible duplicates' }));
    await userEvent.click(screen.getByRole('button', { name: /Not a transaction \(3\)/ }));
    expect(reviewApi.decide).not.toHaveBeenCalled();
    await userEvent.click(screen.getByRole('button', { name: /Yes, mark them/ }));
    await waitFor(() => expect(reviewApi.decide).toHaveBeenCalledTimes(3));
    expect(reviewApi.decide).toHaveBeenCalledWith(1, { decision: 'REJECT', rememberForSimilar: true });
    expect(reviewApi.decide).toHaveBeenCalledWith(3, { decision: 'REJECT', rememberForSimilar: true });
  });

  it('reports items a bulk action could not save', async () => {
    (reviewApi.list as any).mockResolvedValue({ data: [review(1), review(2)] });
    (reviewApi.decide as any)
      .mockResolvedValueOnce({ headers: {}, data: {} })
      .mockRejectedValueOnce({ response: { data: { message: 'Locked by another decision' } } });
    render(<Review />);
    await screen.findByRole('region', { name: 'Possible duplicates' });
    await userEvent.click(screen.getByRole('checkbox', { name: 'Select all in Possible duplicates' }));
    await userEvent.click(screen.getByRole('button', { name: /Not a transaction \(2\)/ }));
    await userEvent.click(screen.getByRole('button', { name: /Yes, mark them/ }));
    expect(await screen.findByText((_, el) => el?.tagName === 'P' && !!el.textContent?.startsWith('1 of 2 could not be saved'))).toBeInTheDocument();
    expect(screen.getByText(/Locked by another decision/)).toBeInTheDocument();
  });

  it('shows a learned-from-your-earlier-answer badge with an Undo that forgets the rule', async () => {
    (reviewApi.list as any).mockResolvedValue({ data: [review(1, { extractedFields: '{"amount_inr":250,"learned_rules":[41]}' })] });
    (learningApi.forget as any).mockResolvedValue({ data: {} });
    render(<Review />);
    expect(await screen.findByText(/Learned from your earlier answer/)).toBeInTheDocument();
    await userEvent.click(screen.getByRole('button', { name: 'Undo' }));
    await waitFor(() => expect(learningApi.forget).toHaveBeenCalledWith('FIELD', 41));
    await waitFor(() => expect(screen.queryByText(/Learned from your earlier answer/)).not.toBeInTheDocument());
  });

  it('offers to remember a correction (on by default) and sends the choice with the edit', async () => {
    (reviewApi.list as any).mockResolvedValue({ data: [review(1)] });
    render(<Review />);
    await userEvent.click(await screen.findByRole('button', { name: /^Edit/ }));
    const box = screen.getByRole('checkbox', { name: /Remember this correction for similar emails/ });
    expect(box).toBeChecked();
    await userEvent.click(box);
    await userEvent.click(screen.getByRole('button', { name: /Save/ }));
    await waitFor(() => expect(reviewApi.decide).toHaveBeenCalledWith(1, expect.objectContaining({ decision: 'EDIT', rememberCorrection: false })));
  });

  it('lists what was learned among the remembered decisions, and forgetting one calls the learning API', async () => {
    (reviewApi.list as any).mockResolvedValue({ data: [review(1)] });
    (learningApi.rules as any).mockResolvedValue({ data: [
      { type: 'ALIAS', id: 5, summary: '"SBI Focused" is SBI Focused Fund - Direct Plan - Growth', status: 'ACTIVE', confirmCount: 1, appliesNow: true },
      { type: 'FIELD', id: 6, summary: 'Amount is read from the second figure on the line', status: 'ACTIVE', confirmCount: 1, appliesNow: false },
      { type: 'DOC_KIND', id: 7, summary: 'Old rule', status: 'REVOKED', confirmCount: 2, appliesNow: false },
    ] });
    (learningApi.forget as any).mockResolvedValue({ data: {} });
    render(<Review />);
    await userEvent.click(await screen.findByRole('button', { name: /Remembered decisions \(2\)/ }));
    expect(screen.getByText(/waiting for one more confirmation/)).toBeInTheDocument();
    expect(screen.queryByText('Old rule')).not.toBeInTheDocument();
    await userEvent.click(screen.getAllByRole('button', { name: 'Forget' })[0]);
    await waitFor(() => expect(learningApi.forget).toHaveBeenCalledWith('ALIAS', 5));
  });

  it('filters by search text', async () => {
    (reviewApi.list as any).mockResolvedValue({ data: [review(1, { subject: 'Zomato order' }), review(2, { subject: 'Rent' })] });
    render(<Review />);
    await screen.findByText('Zomato order');
    await userEvent.type(screen.getByRole('searchbox'), 'zomato');
    expect(screen.queryByText('Rent')).not.toBeInTheDocument();
    expect(screen.getByText('Zomato order')).toBeInTheDocument();
  });
});

const pdf = (id: number, over: Partial<PendingPdf> = {}): PendingPdf => ({
  id, filename: `statement-${id}.pdf`, sender: 'Zerodha <cn@zerodha.com>', subject: 'Contract note', providerKey: null,
  status: 'NEEDS_PASSWORD', resultSummary: null, passwordHint: 'PAN_UPPERCASE', pipelineSteps: null, tradesExtracted: null,
  tradesImported: null, textSnippet: null, createdAt: '2026-03-01T10:00:00', unlockedAt: null, ...over,
});

describe('locked statements', () => {
  it('shows one password box per sender and a friendly hint', async () => {
    (gmailApi.getPendingPdfs as any).mockResolvedValue({ data: [pdf(1), pdf(2), pdf(3), pdf(4, { sender: 'Other <x@other.in>', passwordHint: null })] });
    render(<Locked />);
    expect(await screen.findByText(/Your PAN in capitals, e.g. ABCDE1234F/)).toBeInTheDocument();
    expect(screen.getAllByPlaceholderText('Password')).toHaveLength(2);
    expect(screen.getByRole('button', { name: /Unlock all 3/ })).toBeInTheDocument();
    expect(screen.getByText(/Password format unknown/)).toBeInTheDocument();
  });

  it('unlocks every file in the group with the one password and shows each result', async () => {
    (gmailApi.getPendingPdfs as any)
      .mockResolvedValueOnce({ data: [pdf(1), pdf(2), pdf(3)] })
      .mockResolvedValue({ data: [pdf(1)] });
    (gmailApi.unlockPdf as any).mockImplementation(async (id: number) => ({
      data: { unlocked: id !== 1, message: id === 1 ? 'Wrong password for this file' : `Imported ${id}` },
    }));
    render(<Locked />);
    await userEvent.type(await screen.findByLabelText('Password for Zerodha'), 'ABCDE1234F');
    await userEvent.click(screen.getByRole('button', { name: /Unlock all 3/ }));
    await waitFor(() => expect(gmailApi.unlockPdf).toHaveBeenCalledTimes(3));
    expect(gmailApi.unlockPdf).toHaveBeenCalledWith(1, 'ABCDE1234F');
    expect(gmailApi.unlockPdf).toHaveBeenCalledWith(2, 'ABCDE1234F');
    expect(gmailApi.unlockPdf).toHaveBeenCalledWith(3, 'ABCDE1234F');
    expect((await screen.findAllByText(/2 of 3 unlocked, 1 failed/)).length).toBeGreaterThan(0);
    expect(screen.getAllByText(/Wrong password for this file/).length).toBeGreaterThan(0);
  });

  it('shows the empty state', async () => {
    (gmailApi.getPendingPdfs as any).mockResolvedValue({ data: [] });
    render(<Locked />);
    expect(await screen.findByText('No locked statements')).toBeInTheDocument();
  });

  it('shows a load failure', async () => {
    (gmailApi.getPendingPdfs as any).mockRejectedValue(new Error('x'));
    render(<Locked />);
    expect(await screen.findByText(/Could not load locked statements/)).toBeInTheDocument();
  });

  it('lists family members\' statements apart, with first names and no password box', async () => {
    const family = [
      pdf(7, { sender: 'Axis Bank <statements@axis.bank.in>', status: 'FAMILY_HELD', holderRole: 'FAMILY', holderFirstName: 'Uma' }),
      pdf(8, { sender: 'CAMS <donotreply@camsonline.com>', status: 'FAMILY_HELD', holderRole: 'FAMILY', holderFirstName: 'Rupesh' }),
    ];
    (gmailApi.getPendingPdfs as any).mockResolvedValue({ data: [pdf(1, {
      sender: 'HDFC Bank <corporatenetbanking@hdfcbank.bank.in>', holderRole: 'SELF', passwordRule: 'ACCOUNT_FIRST6',
      passwordRuleHint: 'First 6 digits of your HDFC Bank account number ending 9546',
    })] });
    (gmailApi as any).getFamilyPdfs = vi.fn().mockResolvedValue({ data: family });
    let seen: ReturnType<typeof usePendingPdfs> | null = null;
    function Probe() { const ctl = usePendingPdfs(); seen = ctl; return <LockedStatementsPanel ctl={ctl} />; }
    render(<Probe />);
    expect(await screen.findByText(/First 6 digits of your HDFC Bank account number ending 9546/)).toBeInTheDocument();
    expect(screen.getAllByPlaceholderText('Password')).toHaveLength(1);
    const section = screen.getByRole('region', { name: "Family members' statements" });
    expect(within(section).getByText(/not imported/)).toBeInTheDocument();
    await userEvent.click(within(section).getByRole('button'));
    expect(within(section).getByText('Uma')).toBeInTheDocument();
    expect(within(section).getByText('Rupesh')).toBeInTheDocument();
    expect(within(section).getByText(/CAMS \(mailback\)/)).toBeInTheDocument();
    expect(seen!.items).toHaveLength(1);
    delete (gmailApi as any).getFamilyPdfs;
  });
});
