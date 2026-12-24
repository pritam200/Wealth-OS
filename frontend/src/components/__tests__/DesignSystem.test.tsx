import { describe, it, expect, vi } from 'vitest';
import { render, screen, fireEvent } from '@testing-library/react';
import { Wallet, Plus, TrendingUp, Activity } from 'lucide-react';
import { Sidebar } from '../layout/Sidebar';
import type { NavSection } from '../../navigation/types';
import { Tabs, IconButton, EmptyState, StatTile, PageHeader, Badge } from '../shared';
import { usePrivacyStore } from '../../store/privacyStore';

describe('grouped sidebar', () => {
  const sections: NavSection[] = [
    { id: 'a', group: 'Overview', label: 'Dashboard', Icon: Wallet, tabs: [{ id: 0, label: 'Dashboard' }] },
    { id: 'b', group: 'Investments', label: 'Stocks', Icon: TrendingUp, tabs: [{ id: 13, label: 'Holdings & Signals' }, { id: 2, label: 'Stock Insights' }] },
    { id: 'c', group: 'Investments', label: 'Funds', Icon: Activity, tabs: [{ id: 6, label: 'Funds' }] },
  ];

  it('renders group headings once per group and marks the active page', () => {
    render(<Sidebar sections={sections} activeTab={13} onSelect={() => {}} />);
    expect(screen.getAllByText('Investments')).toHaveLength(1);
    // A group with a single section is shown as that page's link, with no heading to open first.
    expect(screen.queryByText('Overview')).toBeNull();
    expect(screen.getByRole('link', { name: 'Dashboard' })).toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Holdings & Signals' })).toHaveAttribute('aria-current', 'page');
    expect(screen.getByRole('link', { name: 'Stock Insights' })).toBeInTheDocument();
  });

  it('opens a multi-tab section on its first tab', () => {
    const onSelect = vi.fn();
    render(<Sidebar sections={sections} activeTab={0} onSelect={onSelect} />);
    fireEvent.click(screen.getByRole('button', { name: 'Investments' }));
    fireEvent.click(screen.getByRole('button', { name: /Stocks/ }));
    expect(onSelect).toHaveBeenCalledWith(13);
  });

  it('pins utility groups below the everyday ones', () => {
    render(<Sidebar sections={[...sections,
      { id: 'd', group: 'data', label: 'Settings', Icon: Wallet, tabs: [{ id: 18, label: 'Settings' }] },
      { id: 'e', group: 'data', label: 'Statements', Icon: Wallet, tabs: [{ id: 25, label: 'Statements' }] }]}
      groups={[{ id: 'data', label: 'Data & Settings', Icon: Wallet, utility: true }]}
      activeTab={0} onSelect={() => {}} />);
    const buttons = screen.getAllByRole('button').map(b => b.textContent ?? '');
    expect(buttons.findIndex(t => t.includes('Data & Settings'))).toBeGreaterThan(buttons.findIndex(t => t.includes('Investments')));
  });
});

describe('shared primitives', () => {
  it('Tabs moves selection with arrow keys', () => {
    const onChange = vi.fn();
    render(<Tabs ariaLabel="demo" value="a" onChange={onChange} items={[{ id: 'a', label: 'A' }, { id: 'b', label: 'B' }]} />);
    fireEvent.keyDown(screen.getByRole('tablist'), { key: 'ArrowRight' });
    expect(onChange).toHaveBeenCalledWith('b');
    expect(screen.getByRole('tab', { name: 'A' })).toHaveAttribute('aria-selected', 'true');
  });

  it('IconButton exposes its label as the accessible name', () => {
    render(<IconButton Icon={Plus} label="Add holding" />);
    expect(screen.getByRole('button', { name: 'Add holding' })).toBeInTheDocument();
  });

  it('EmptyState and PageHeader render their copy and actions', () => {
    render(<>
      <PageHeader title="My Wealth" subtitle="What you own" actions={<button>Import</button>} />
      <EmptyState title="Nothing yet" description="Add one to begin" action={<button>Add</button>} />
      <Badge tone="bull">Verified</Badge>
    </>);
    expect(screen.getByRole('heading', { name: 'My Wealth' })).toBeInTheDocument();
    expect(screen.getByText('Nothing yet')).toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Add' })).toBeInTheDocument();
    expect(screen.getByText('Verified')).toBeInTheDocument();
  });

  it('StatTile masks sensitive values but not counts', () => {
    usePrivacyStore.setState({ masked: true });
    render(<>
      <StatTile label="Assets" value="₹1,50,000" Icon={Wallet} />
      <StatTile label="Holdings" value="12" Icon={Wallet} sensitive={false} />
    </>);
    expect(screen.queryByText('₹1,50,000')).not.toBeInTheDocument();
    expect(screen.getByText('12')).toBeInTheDocument();
    usePrivacyStore.setState({ masked: false });
  });
});
