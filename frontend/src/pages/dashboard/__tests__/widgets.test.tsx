import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, fireEvent } from '@testing-library/react';
import { usePrivacyStore } from '../../../store/privacyStore';
import { AlertsCard, BankingChargesCard, CashFlowCard, UpcomingSipsCard } from '../widgets';
import type { LoadState } from '../useLoad';

const state = <T,>(o: Partial<LoadState<T>>): LoadState<T> => ({ data: null, loading: false, error: null, reload: () => {}, ...o });

beforeEach(() => { usePrivacyStore.setState({ masked: false }); });

describe('BankingChargesCard', () => {
  it('says the service is unavailable on a 404 instead of showing zero', () => {
    render(<BankingChargesCard state={state<unknown>({ error: 404 })} onNavigate={() => {}} />);
    expect(screen.getByText(/not available yet/i)).toBeInTheDocument();
    expect(screen.queryByText('₹0')).toBeNull();
  });

  it('reports a server error as a load failure with retry', () => {
    const reload = vi.fn();
    render(<BankingChargesCard state={state<unknown>({ error: 500, reload })} onNavigate={() => {}} />);
    fireEvent.click(screen.getByRole('button', { name: /retry/i }));
    expect(reload).toHaveBeenCalled();
  });

  it('shows totals, categories and the flagged count', () => {
    render(<BankingChargesCard onNavigate={() => {}} state={state<unknown>({ data: { totalThisMonth: 1450, totalThisYear: 9870, flaggedCount: 2, byCategory: [{ label: 'Annual fees', amount: 4500 }] } })} />);
    expect(screen.getByText('₹1,450')).toBeInTheDocument();
    expect(screen.getByText('₹9,870')).toBeInTheDocument();
    expect(screen.getByText('Annual fees')).toBeInTheDocument();
    expect(screen.getByText(/2 charges flagged/)).toBeInTheDocument();
  });

  it('masks amounts when privacy mode is on', () => {
    usePrivacyStore.setState({ masked: true });
    render(<BankingChargesCard onNavigate={() => {}} state={state<unknown>({ data: { totalThisMonth: 1450, totalThisYear: 9870 } })} />);
    expect(screen.queryByText('₹1,450')).toBeNull();
  });
});

describe('CashFlowCard', () => {
  it('shows an honest empty state when nothing is recorded', () => {
    render(<CashFlowCard monthLabel="December 2026" onNavigate={() => {}} state={state({ data: { income: { total: 0, bySource: {} }, expenses: { total: 0, byCategory: {}, transfers: 0 } } })} />);
    expect(screen.getByText(/nothing recorded this month/i)).toBeInTheDocument();
  });

  it('shows savings and top categories', () => {
    render(<CashFlowCard monthLabel="December 2026" onNavigate={() => {}} state={state({ data: { income: { total: 100000, bySource: {} }, expenses: { total: 25000, byCategory: { Food: 15000, Travel: 10000 }, transfers: 0 } } })} />);
    expect(screen.getByText(/75%/)).toBeInTheDocument();
    expect(screen.getByText('Food')).toBeInTheDocument();
  });
});

describe('UpcomingSipsCard', () => {
  it('asks the API-failure question, not the empty one, when loading fails', () => {
    render(<UpcomingSipsCard state={state({ error: 500 })} onNavigate={() => {}} />);
    expect(screen.getByRole('alert')).toHaveTextContent(/could not load/i);
  });
});

describe('AlertsCard', () => {
  it('shows an all-clear state and links alerts to their screen', () => {
    const onNavigate = vi.fn();
    const { rerender } = render(<AlertsCard dues={[]} flaggedCharges={0} reconciliationIssues={0} integrityIssues={0} stalePrices={0} loading={false} onNavigate={onNavigate} />);
    expect(screen.getByText('All clear')).toBeInTheDocument();
    rerender(<AlertsCard dues={[]} flaggedCharges={3} reconciliationIssues={0} integrityIssues={0} stalePrices={0} loading={false} onNavigate={onNavigate} />);
    fireEvent.click(screen.getByRole('button', { name: /3 flagged bank charges/i }));
    expect(onNavigate).toHaveBeenCalledWith(26);
  });

  it('never claims all-clear while a check could not run', () => {
    const retry = vi.fn();
    render(<AlertsCard dues={[]} flaggedCharges={0} reconciliationIssues={0} integrityIssues={0} stalePrices={0} loading={false} unchecked={[{ label: 'card due dates', retry }]} onNavigate={() => {}} />);
    expect(screen.queryByText('All clear')).toBeNull();
    fireEvent.click(screen.getByRole('button', { name: /retry/i }));
    expect(retry).toHaveBeenCalled();
  });
});
