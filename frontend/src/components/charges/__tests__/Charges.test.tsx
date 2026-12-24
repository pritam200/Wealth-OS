import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, fireEvent, waitFor, within } from '@testing-library/react';
import type { Charge, ChargeSummary } from '../../../api/charges';
import { chargesApi } from '../../../api/charges';
import { usePrivacyStore } from '../../../store/privacyStore';
import { ChargeKpis } from '../ChargeKpis';
import { ChargeAlerts } from '../ChargeAlerts';
import { AnnualFeesCard } from '../ChargeInsights';
import { ChargesTable } from '../ChargesTable';
import { ChargesPage } from '../../../pages/charges/ChargesPage';

vi.mock('../../../api/charges', async () => {
  const actual = await vi.importActual<typeof import('../../../api/charges')>('../../../api/charges');
  return { ...actual, chargesApi: { list: vi.fn(), summary: vi.fn(), refresh: vi.fn(), confirm: vi.fn(), reject: vi.fn() } };
});
// recharts needs a measured container, which jsdom does not provide.
vi.mock('../ChargeCharts', () => ({ ChargeCharts: () => <div data-testid="charts" /> }));
vi.mock('../../statements/StatementDrawer', () => ({
  StatementDrawer: ({ statementId }: { statementId: number | null }) => (statementId ? <div data-testid="drawer">statement {statementId}</div> : null),
}));

const api = vi.mocked(chargesApi, true);

function charge(over: Partial<Charge> = {}): Charge {
  return {
    id: 1, institution: 'HDFC Bank', accountMask: '4321', accountLabel: 'Card •••• 4321',
    description: 'ANNUAL FEE', date: '2026-03-12', baseAmount: 500, gstAmount: 90, totalAmount: 590,
    category: 'CREDIT_CARD_ANNUAL_FEE', categoryLabel: 'Credit card annual fee', status: 'DETECTED', possible: false,
    counted: true, confidence: 0.95, ruleId: 'card-annual', evidence: 'ANNUAL FEE matched the annual-fee rule',
    recurring: false, expected: true, flags: [], statementId: 7, sourceType: 'CARD_LINE', ...over,
  };
}

function summary(over: Partial<ChargeSummary> = {}): ChargeSummary {
  const bucket = (total: number, count: number) => ({ key: 'k', label: 'l', total, base: total / 1.18, gst: total - total / 1.18, count });
  return {
    year: 2026, asOf: '2026-12-08', thisMonth: bucket(118, 1), thisYear: bucket(2360, 4),
    flaggedCount: 2, flaggedAmount: 700, avoidableCount: 1, avoidableAmount: 236,
    possibleCount: 0, possibleAmount: 0, byBank: [{ key: 'hdfc', label: 'HDFC Bank', total: 590, base: 500, gst: 90, count: 1 }],
    byCategory: [], byAccount: [], byMonth: [], yearly: [], annualFees: [], comparison: [],
    alerts: [], availableYears: [2026, 2025], ...over,
  };
}

beforeEach(() => {
  vi.clearAllMocks();
  usePrivacyStore.setState({ masked: false });
});

describe('ChargeKpis', () => {
  it('shows the four headline numbers', () => {
    render(<ChargeKpis summary={summary()} />);
    expect(screen.getByText('This month')).toBeInTheDocument();
    expect(screen.getByText('This year (2026)')).toBeInTheDocument();
    expect(screen.getByText('Needs a look')).toBeInTheDocument();
    expect(screen.getByText('Avoidable')).toBeInTheDocument();
    expect(screen.getByText(/₹2,360/)).toBeInTheDocument();
    expect(screen.getByText('1 charge you could avoid')).toBeInTheDocument();
  });

  it('masks money when privacy is on', () => {
    usePrivacyStore.setState({ masked: true });
    render(<ChargeKpis summary={summary()} />);
    expect(screen.queryByText(/₹2,360/)).not.toBeInTheDocument();
  });
});

describe('ChargesTable', () => {
  it('prints GST and total separately and the reason under every flag', () => {
    render(<ChargesTable busyId={null} onOpenStatement={() => {}} onDecide={() => {}} items={[
      charge({ flags: [{ flag: 'INCREASED', reason: 'Was ₹500, now ₹590 — a 18% rise' }] }),
    ]} />);
    const row = screen.getByText('Credit card annual fee').closest('tr') as HTMLElement;
    expect(within(row).getByText('₹500.00')).toBeInTheDocument();
    expect(within(row).getByText('₹90.00')).toBeInTheDocument();
    expect(within(row).getByText('₹590.00')).toBeInTheDocument();
    expect(within(row).getByText('Increased')).toBeInTheDocument();
    expect(within(row).getByText(/a 18% rise/)).toBeInTheDocument();
  });

  it('does not flag a plain expected charge', () => {
    render(<ChargesTable busyId={null} onOpenStatement={() => {}} onDecide={() => {}} items={[charge()]} />);
    const row = screen.getByText('Credit card annual fee').closest('tr') as HTMLElement;
    expect(within(row).queryByText('Avoidable')).not.toBeInTheDocument();
    expect(within(row).queryByText('Possible dispute')).not.toBeInTheDocument();
    expect(within(row).getByText('Expected')).toBeInTheDocument();
  });

  it('offers confirm and reject for a possible charge, and links to the statement', () => {
    const onDecide = vi.fn();
    const onOpen = vi.fn();
    const c = charge({ id: 5, status: 'POSSIBLE', possible: true, counted: false, description: 'MISC CHRG 4411' });
    render(<ChargesTable busyId={null} onOpenStatement={onOpen} onDecide={onDecide} items={[c]} />);

    expect(screen.getByText('Possible charge')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /Confirm MISC CHRG 4411/ }));
    expect(onDecide).toHaveBeenLastCalledWith(c, true);
    fireEvent.click(screen.getByRole('button', { name: /Reject MISC CHRG 4411/ }));
    expect(onDecide).toHaveBeenLastCalledWith(c, false);
    fireEvent.click(screen.getByRole('button', { name: /Open source statement/ }));
    expect(onOpen).toHaveBeenCalledWith(7);
  });

  it('shows that no file is linked when there is no source statement', () => {
    render(<ChargesTable busyId={null} onOpenStatement={() => {}} onDecide={() => {}} items={[charge({ statementId: null })]} />);
    expect(screen.getByText('No file')).toBeInTheDocument();
  });
});

describe('ChargeAlerts and annual fees', () => {
  it('lists alerts with their reasons and opens the statement', () => {
    const onOpen = vi.fn();
    render(<ChargeAlerts onOpenStatement={onOpen} alerts={[{
      chargeId: 3, flag: 'DISPUTE', message: 'Late fee charged but a payment was made before the due date',
      institution: 'ICICI Bank', accountLabel: 'Card •••• 9988', category: 'LATE_PAYMENT_FEE', categoryLabel: 'Late payment fee',
      date: '2026-02-20', amount: 590, statementId: 11,
    }]} />);
    expect(screen.getByText('Possible dispute')).toBeInTheDocument();
    expect(screen.getByText(/payment was made before the due date/)).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: /View statement for Late payment fee/ }));
    expect(onOpen).toHaveBeenCalledWith(11);
  });

  it('says there is nothing to act on when there are no alerts', () => {
    render(<ChargeAlerts onOpenStatement={() => {}} alerts={[]} />);
    expect(screen.getByText('Nothing needs attention')).toBeInTheDocument();
  });

  it('marks a guessed renewal date as estimated', () => {
    render(<AnnualFeesCard fees={[
      { institution: 'HDFC Bank', accountLabel: 'Card •••• 4321', category: 'CREDIT_CARD_ANNUAL_FEE', categoryLabel: 'Credit card annual fee',
        lastChargeDate: '2026-03-12', lastAmount: 590, nextRenewal: '2027-03-12', estimated: true, renewalNote: 'One year after the last fee.' },
    ]} />);
    expect(screen.getByText('Estimated')).toBeInTheDocument();
    expect(screen.getByText(/Next 12 Mar 2027/)).toBeInTheDocument();
  });
});

describe('ChargesPage', () => {
  it('loads the dashboard, and confirming a possible charge calls the API and reloads', async () => {
    const possible = charge({ id: 5, status: 'POSSIBLE', possible: true, counted: false, description: 'MISC CHRG 4411', flags: [] });
    api.summary.mockResolvedValue({ data: summary({ possibleCount: 1, possibleAmount: 100, alerts: [{
      chargeId: 9, flag: 'NEW', message: 'First time this charge appears', institution: 'HDFC Bank', accountLabel: 'Card •••• 4321',
      category: 'SMS_ALERT_CHARGE', categoryLabel: 'SMS alert charge', date: '2026-03-01', amount: 15, statementId: null,
    }] }) } as never);
    api.list.mockResolvedValue({ data: { items: [possible], page: 0, size: 50, totalItems: 1, countedTotal: 0, possibleTotal: 100 } } as never);
    api.confirm.mockResolvedValue({ data: { ...possible, status: 'USER_CONFIRMED', possible: false, counted: true } } as never);

    render(<ChargesPage />);
    expect(await screen.findByText('1 possible charge needs your answer')).toBeInTheDocument();
    expect(screen.getByText('First time this charge appears')).toBeInTheDocument();
    expect(screen.getByTestId('charts')).toBeInTheDocument();

    fireEvent.click(await screen.findByRole('button', { name: /Confirm MISC CHRG 4411/ }));
    await waitFor(() => expect(api.confirm).toHaveBeenCalledWith(5, true));
    expect(await screen.findByText(/Counted “MISC CHRG 4411”/)).toBeInTheDocument();
    await waitFor(() => expect(api.summary.mock.calls.length).toBeGreaterThan(1));
  });

  it('applies a decision to just one charge when the box is cleared', async () => {
    const possible = charge({ id: 5, status: 'POSSIBLE', possible: true, counted: false, description: 'MISC CHRG 4411' });
    api.summary.mockResolvedValue({ data: summary() } as never);
    api.list.mockResolvedValue({ data: { items: [possible], page: 0, size: 50, totalItems: 1, countedTotal: 0, possibleTotal: 0 } } as never);
    api.reject.mockResolvedValue({ data: possible } as never);

    render(<ChargesPage />);
    fireEvent.click(await screen.findByLabelText('Remember my answer for similar charges'));
    fireEvent.click(await screen.findByRole('button', { name: /Reject MISC CHRG 4411/ }));
    await waitFor(() => expect(api.reject).toHaveBeenCalledWith(5, false));
  });

  it('filters the list server-side and opens the source statement', async () => {
    api.summary.mockResolvedValue({ data: summary() } as never);
    api.list.mockResolvedValue({ data: { items: [charge()], page: 0, size: 50, totalItems: 1, countedTotal: 590, possibleTotal: 0 } } as never);

    render(<ChargesPage />);
    await screen.findByText('Credit card annual fee', { selector: 'span' });
    fireEvent.change(screen.getByLabelText('Category'), { target: { value: 'LATE_PAYMENT_FEE' } });
    await waitFor(() => expect(api.list).toHaveBeenLastCalledWith(expect.objectContaining({ category: 'LATE_PAYMENT_FEE', year: 2026 })));

    fireEvent.click(screen.getByRole('button', { name: /Open source statement/ }));
    expect(screen.getByTestId('drawer')).toHaveTextContent('statement 7');
  });

  it('reports a failed load instead of showing zero charges', async () => {
    api.summary.mockRejectedValue(new Error('down'));
    api.list.mockRejectedValue(new Error('down'));
    render(<ChargesPage />);
    expect(await screen.findByText(/Could not load your banking charges/)).toBeInTheDocument();
  });
});
