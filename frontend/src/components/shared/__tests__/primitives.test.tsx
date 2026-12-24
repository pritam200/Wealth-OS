import { describe, it, expect, vi, beforeEach, afterEach } from 'vitest';
import { render, screen, fireEvent, act } from '@testing-library/react';
import { Wallet } from 'lucide-react';
import {
  Alert, Avatar, AmountInput, Badge, DeltaChip, EmptyState, HeroCard, ListRow, MetricCard, Money,
  SkeletonKpi, SortableTh, StatTile, Toast, ToastProvider, TableGroupRow, useToast,
} from '..';
import { usePrivacyStore } from '../../../store/privacyStore';

beforeEach(() => { usePrivacyStore.setState({ masked: false }); });

describe('Money / DeltaChip', () => {
  it('groups lakh/crore digits, uses a true minus and a quiet rupee sign', () => {
    const { container } = render(<><Money value={2007700} /><Money value={-12400} signed /></>);
    expect(container.textContent).toContain('₹20,07,700');
    expect(container.textContent).toContain('\u2212₹12,400');
    expect(container.querySelector('.num-sym')).not.toBeNull();
  });

  it('renders no digits at all while masked, and a dash for unknown values', () => {
    usePrivacyStore.setState({ masked: true });
    const { container, rerender } = render(<Money value={2007700} />);
    expect(container.textContent).not.toMatch(/\d/);
    expect(screen.getByLabelText('Amount hidden')).toBeInTheDocument();
    usePrivacyStore.setState({ masked: false });
    rerender(<Money value={null} dashIfNull />);
    expect(container.textContent).toBe('—');
  });

  it('pairs colour with an arrow glyph and a screen-reader word', () => {
    const { container } = render(<><DeltaChip value={1.2} text="+1.20%" /><DeltaChip value={-4.6} text={'\u22124.60%'} /><DeltaChip value={0} text="0.00%" /></>);
    expect(container.textContent).toContain('▲');
    expect(container.textContent).toContain('▼');
    expect(screen.getByText('Up')).toHaveClass('sr-only');
    expect(screen.getByText('Down')).toHaveClass('sr-only');
  });
});

describe('KPI tiles', () => {
  it('StatTile keeps the legacy delta shape and hides it while masked', () => {
    const { rerender } = render(<StatTile label="Stocks" value="₹9,69,580" Icon={Wallet} delta={{ text: '+2.4%', positive: true }} />);
    expect(screen.getByText('+2.4%')).toBeInTheDocument();
    usePrivacyStore.setState({ masked: true });
    rerender(<StatTile label="Stocks" value="₹9,69,580" Icon={Wallet} delta={{ text: '+2.4%', positive: true }} />);
    expect(screen.queryByText('+2.4%')).not.toBeInTheDocument();
  });

  it('StatTile numeric delta, sparkline and link', () => {
    const { container } = render(<StatTile label="Funds" value="₹8,01,454" Icon={Wallet} delta={41.35} spark={[1, 2, 3, 5]} href="/?tab=6" />);
    expect(screen.getByText('+41.35%')).toBeInTheDocument();
    expect(container.querySelector('svg.kpi-spark')).not.toBeNull();
    expect(screen.getByRole('link')).toHaveAttribute('href', '/?tab=6');
  });

  it('shows a dash with retry on error, never a rupee zero', () => {
    const onRetry = vi.fn();
    render(<MetricCard label="Net worth" value="₹0" error onRetry={onRetry} />);
    expect(screen.queryByText('₹0')).not.toBeInTheDocument();
    expect(screen.getByText('—')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Retry Net worth' }));
    expect(onRetry).toHaveBeenCalled();
  });

  it('MetricCard click handler still works and loading renders a skeleton', () => {
    const onClick = vi.fn();
    const { rerender, container } = render(<MetricCard label="A" value="1" onClick={onClick} sensitive={false} />);
    fireEvent.click(screen.getByRole('button'));
    expect(onClick).toHaveBeenCalled();
    rerender(<MetricCard label="A" value="1" loading />);
    expect(container.querySelector('.skeleton')).not.toBeNull();
    expect(container.querySelector('.kpi')).not.toBeNull();
  });

  it('SkeletonKpi keeps the KPI frame', () => {
    const { container } = render(<SkeletonKpi />);
    expect(container.firstElementChild).toHaveClass('kpi');
  });
});

describe('Badge, Alert, EmptyState', () => {
  it('Badge takes a glyph and a dashed outline', () => {
    render(<Badge tone="bull" glyph="✓" dashed>Verified</Badge>);
    const el = screen.getByText('Verified');
    expect(el).toHaveClass('badge', 'border-dashed');
    expect(el).toHaveTextContent('✓');
  });

  it('Alert announces danger, stays polite for info and can be dismissed', () => {
    const onDismiss = vi.fn();
    const { rerender } = render(<Alert tone="danger" title="Failed" onDismiss={onDismiss}>why</Alert>);
    expect(screen.getByRole('alert')).toHaveTextContent('Failed');
    fireEvent.click(screen.getByRole('button', { name: 'Dismiss' }));
    expect(onDismiss).toHaveBeenCalled();
    rerender(<Alert tone="info">fyi</Alert>);
    expect(screen.getByRole('status')).toBeInTheDocument();
  });

  it('EmptyState swaps the icon tile for a decorative illustration and takes a secondary action', () => {
    const { container } = render(<EmptyState illustration="ledger" title="No transactions" action={<button>Add</button>} secondary={<button>Import</button>} />);
    const svg = container.querySelector('svg[viewBox="0 0 160 120"]')!;
    expect(svg).toHaveAttribute('aria-hidden', 'true');
    expect(container.querySelector('.icon-badge-muted')).toBeNull();
    expect(screen.getByRole('button', { name: 'Import' })).toBeInTheDocument();
  });
});

describe('ListRow, HeroCard, Avatar', () => {
  it('ListRow renders title, subtitle, value and is one button when clickable', () => {
    const onClick = vi.fn();
    render(<ListRow title="Swiggy" subtitle="Food · 9 Dec" value="−₹649" onClick={onClick} avatar={{ name: 'Swiggy', kind: 'merchant' }} />);
    const row = screen.getByRole('button');
    expect(row).toHaveTextContent('Swiggy');
    expect(row).toHaveTextContent('−₹649');
    fireEvent.click(row);
    expect(onClick).toHaveBeenCalled();
  });

  it('Avatar with a kind gives a stable monogram at the same size and no logo request', () => {
    const { container } = render(<Avatar name="HDFC Bank Ltd" kind="bank" size="compact" shape="square" decorative />);
    const fb = screen.getByTestId('img-fallback');
    expect(fb).toHaveTextContent('HD');
    expect(fb).toHaveStyle({ width: '32px', height: '32px' });
    expect(container.querySelector('img')).toBeNull();
  });

  it('HeroCard is the single gradient surface with figure, meta and footer', () => {
    const { container } = render(<HeroCard label="Net worth" value="₹20,07,700" meta={<span>since Jan</span>} footer={<div>f</div>} />);
    expect(container.firstElementChild).toHaveClass('card-hero');
    expect(screen.getByText('₹20,07,700')).toHaveClass('stat-value-hero');
  });
});

describe('Table helpers', () => {
  it('TableGroupRow spans the table and SortableTh exposes aria-sort', () => {
    const onSort = vi.fn();
    render(
      <table><thead><tr><SortableTh direction="desc" onSort={onSort}>Value</SortableTh></tr></thead>
        <tbody><TableGroupRow colSpan={4} label="Zerodha" summary="2 · ₹6,58,264" /></tbody></table>,
    );
    expect(screen.getByRole('columnheader')).toHaveAttribute('aria-sort', 'descending');
    fireEvent.click(screen.getByRole('button', { name: /Value/ }));
    expect(onSort).toHaveBeenCalled();
    expect(document.querySelector('td')).toHaveAttribute('colspan', '4');
  });
});

describe('AmountInput', () => {
  it('prefixes a rupee sign, uses the decimal keypad and reads the amount in words as you type', () => {
    render(<AmountInput label="Amount" />);
    const input = screen.getByLabelText('Amount');
    expect(input).toHaveAttribute('inputmode', 'decimal');
    fireEvent.change(input, { target: { value: '1250000' } });
    expect(screen.getByText('12.5 lakh')).toBeInTheDocument();
    expect(input).toHaveAttribute('aria-describedby');
  });
});

describe('Toast', () => {
  beforeEach(() => { vi.useFakeTimers(); });
  afterEach(() => { vi.useRealTimers(); });

  function Fire({ tone }: { tone: 'success' | 'error' }) {
    const toast = useToast();
    return <button onClick={() => toast({ title: 'Synced 14 transactions', detail: 'Gmail', tone })}>fire</button>;
  }

  it('success toasts are polite and auto-dismiss; error toasts alert and persist', () => {
    const { rerender } = render(<ToastProvider><Fire tone="success" /></ToastProvider>);
    fireEvent.click(screen.getByText('fire'));
    expect(screen.getByRole('status')).toHaveTextContent('Synced 14 transactions');
    act(() => { vi.advanceTimersByTime(5100); });
    expect(screen.queryByRole('status')).toBeNull();

    rerender(<ToastProvider><Fire tone="error" /></ToastProvider>);
    fireEvent.click(screen.getByText('fire'));
    act(() => { vi.advanceTimersByTime(60_000); });
    expect(screen.getByRole('alert')).toBeInTheDocument();
    fireEvent.click(screen.getByRole('button', { name: 'Dismiss notification' }));
    expect(screen.queryByRole('alert')).toBeNull();
  });

  it('pauses its dismiss timer while hovered', () => {
    render(<Toast title="Hold" tone="info" onDismiss={vi.fn()} />);
    const t = screen.getByRole('status');
    fireEvent.mouseEnter(t);
    act(() => { vi.advanceTimersByTime(20_000); });
    expect(t).toBeInTheDocument();
  });
});
