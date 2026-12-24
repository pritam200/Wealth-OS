import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, fireEvent, within, waitFor } from '@testing-library/react';
import { MemoryRouter, useLocation } from 'react-router-dom';
import { useAuthStore } from '../../../store/authStore';

vi.mock('../../../api/market', () => ({
  marketApi: { getOverview: () => Promise.reject(new Error('offline')), search: () => Promise.resolve({ data: [] }) },
}));
vi.mock('../../../api/auth', () => ({ authApi: { logout: () => Promise.resolve() } }));
vi.mock('../../../pages/tabs/Tab1MarketTrends', () => ({ Tab1MarketTrends: () => <div>Market trends page</div> }));
vi.mock('../../../pages/tabs/Tab8MyWealth', () => ({ Tab8MyWealth: () => <div id="wealth-liquid" className="scroll-mt-anchor"><p>My wealth page</p></div> }));
vi.mock('../../../pages/tabs/Tab11Cards', () => ({ Tab11Cards: () => <div>Cards page</div> }));
vi.mock('../../../pages/DashboardPage', () => ({ DashboardPage: () => <div>Dashboard page</div> }));
vi.mock('../../../pages/tabs/Tab10Expenses', () => ({ Tab10Expenses: () => <div>Expenses page</div> }));

import { AppShell } from '../AppShell';

const PALETTE = { name: /search pages and sections/i };

function Probe() {
  const loc = useLocation();
  return <output data-testid="loc">{loc.search}</output>;
}

function renderShell(url = '/?tab=1') {
  return render(
    <MemoryRouter initialEntries={[url]}>
      <AppShell />
      <Probe />
    </MemoryRouter>,
  );
}

beforeEach(() => {
  useAuthStore.setState({ user: { userId: 1, name: 'Priya Sharma', email: 'p@x.in', roles: ['USER'] }, isAuthenticated: true });
  Element.prototype.scrollIntoView = vi.fn();
});

describe('persistent navigation shell', () => {
  it('renders the skip link, header, primary sidebar and mobile bottom bar around a single <main>', async () => {
    renderShell();
    expect(screen.getByRole('link', { name: /skip to content/i })).toHaveAttribute('href', '#main-content');
    expect(screen.getAllByRole('banner')).toHaveLength(1);
    expect(screen.getByRole('complementary', { name: /primary navigation/i })).toBeInTheDocument();
    expect(screen.getByRole('navigation', { name: 'Primary' })).toBeInTheDocument();
    expect(screen.getAllByRole('main')).toHaveLength(1);
    expect(await screen.findByText('Market trends page')).toBeInTheDocument();
  });

  it('keeps the chrome sticky / fixed so navigation never scrolls away', () => {
    renderShell();
    expect(screen.getByRole('banner').className).toMatch(/sticky top-0 z-header/);
    expect(screen.getByRole('complementary', { name: /primary navigation/i }).className).toMatch(/h-screen sticky top-0/);
    expect(screen.getByRole('navigation', { name: 'Primary' }).className).toMatch(/fixed inset-x-0 bottom-0/);
    expect(screen.getByRole('main').className).toMatch(/overflow-y-auto/);
    expect(screen.getByRole('main').className).toMatch(/safe-area-inset-bottom/);
  });

  it('marks the current page with aria-current in the sidebar and the header', async () => {
    renderShell('/?tab=1');
    const side = screen.getByRole('navigation', { name: 'Sections' });
    expect(within(side).getByRole('link', { name: 'Market Trends' })).toHaveAttribute('aria-current', 'page');
    expect(screen.getByRole('heading', { level: 1 })).toHaveAttribute('aria-current', 'page');
  });
});

describe('command palette (Cmd/Ctrl+K)', () => {
  it('opens with Ctrl+K, filters, and Enter navigates to the highlighted page', async () => {
    renderShell();
    expect(screen.queryByRole('combobox', PALETTE)).not.toBeInTheDocument();

    fireEvent.keyDown(window, { key: 'k', ctrlKey: true });
    const input = await screen.findByRole('combobox', PALETTE);
    expect(input).toHaveFocus();
    expect(screen.getByRole('listbox')).toBeInTheDocument();

    fireEvent.change(input, { target: { value: 'cards' } });
    const options = screen.getAllByRole('option');
    expect(options[0]).toHaveTextContent('Cards & Rewards');
    expect(options[0]).toHaveAttribute('aria-selected', 'true');
    expect(input).toHaveAttribute('aria-activedescendant', options[0].id);

    fireEvent.keyDown(input, { key: 'Enter' });
    await waitFor(() => expect(screen.getByTestId('loc')).toHaveTextContent('tab=11'));
    expect(screen.queryByRole('combobox', PALETTE)).not.toBeInTheDocument();
    expect(await screen.findByText('Cards page')).toBeInTheDocument();
  });

  it('also opens with Cmd+K and from the visible header trigger', async () => {
    renderShell();
    fireEvent.keyDown(window, { key: 'K', metaKey: true });
    expect(await screen.findByRole('combobox', PALETTE)).toBeInTheDocument();
    fireEvent.keyDown(screen.getByRole('combobox', PALETTE), { key: 'Escape' });
    await waitFor(() => expect(screen.queryByRole('combobox', PALETTE)).not.toBeInTheDocument());

    fireEvent.click(screen.getByRole('button', { name: /open quick navigation/i }));
    expect(await screen.findByRole('combobox', PALETTE)).toBeInTheDocument();
  });

  it('Esc closes the palette and returns focus to the trigger', async () => {
    renderShell();
    const trigger = screen.getByRole('button', { name: /open quick navigation/i });
    trigger.focus();
    fireEvent.click(trigger);
    const input = await screen.findByRole('combobox', PALETTE);
    fireEvent.keyDown(input, { key: 'Escape' });
    await waitFor(() => expect(screen.queryByRole('combobox', PALETTE)).not.toBeInTheDocument());
    expect(trigger).toHaveFocus();
  });

  it('arrow keys move the highlight and can jump to a section inside a page', async () => {
    renderShell('/?tab=8');
    await screen.findByText('My wealth page');
    fireEvent.keyDown(window, { key: 'k', ctrlKey: true });
    const input = await screen.findByRole('combobox', PALETTE);
    fireEvent.change(input, { target: { value: 'liquid' } });
    const first = screen.getAllByRole('option')[0];
    expect(first).toHaveTextContent('Liquid assets');
    expect(first).toHaveTextContent('section');

    fireEvent.change(input, { target: { value: 'wealth' } });
    const opts = screen.getAllByRole('option');
    expect(opts.length).toBeGreaterThan(1);
    fireEvent.keyDown(input, { key: 'ArrowDown' });
    expect(screen.getAllByRole('option')[1]).toHaveAttribute('aria-selected', 'true');
    fireEvent.keyDown(input, { key: 'ArrowUp' });
    expect(screen.getAllByRole('option')[0]).toHaveAttribute('aria-selected', 'true');

    fireEvent.change(input, { target: { value: 'liquid' } });
    fireEvent.keyDown(input, { key: 'Enter' });
    await waitFor(() => expect(Element.prototype.scrollIntoView).toHaveBeenCalled());
  });

  it('shows an empty state for a query nothing matches', async () => {
    renderShell();
    fireEvent.keyDown(window, { key: 'k', ctrlKey: true });
    fireEvent.change(await screen.findByRole('combobox', PALETTE), { target: { value: 'zzzzqq' } });
    expect(screen.queryAllByRole('option')).toHaveLength(0);
    expect(screen.getByText(/no pages or sections match/i)).toBeInTheDocument();
  });
});

describe('mobile bottom bar and More sheet', () => {
  it('lists four pinned routes plus More, and More opens the sheet with the rest', async () => {
    renderShell();
    const bar = screen.getByRole('navigation', { name: 'Primary' });
    const links = within(bar).getAllByRole('link');
    expect(links.map(l => l.textContent)).toEqual(['Home', 'Wealth', 'Spend', 'Cards']);
    const more = within(bar).getByRole('button', { name: /more pages/i });

    fireEvent.click(more);
    const sheet = await screen.findByRole('dialog', { name: /all pages/i });
    expect(within(sheet).getByRole('link', { name: 'Subscriptions' })).toBeInTheDocument();
    expect(within(sheet).queryByRole('link', { name: 'Dashboard' })).not.toBeInTheDocument();

    fireEvent.click(within(sheet).getByRole('link', { name: 'Subscriptions' }));
    await waitFor(() => expect(screen.getByTestId('loc')).toHaveTextContent('tab=21'));
    expect(screen.queryByRole('dialog', { name: /all pages/i })).not.toBeInTheDocument();
  });

  it('Esc closes the sheet and returns focus to More', async () => {
    renderShell();
    const more = screen.getByRole('button', { name: /more pages/i });
    more.focus();
    fireEvent.click(more);
    const sheet = await screen.findByRole('dialog', { name: /all pages/i });
    fireEvent.keyDown(sheet, { key: 'Escape' });
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument());
    expect(more).toHaveFocus();
  });
});
