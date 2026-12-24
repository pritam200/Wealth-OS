import { describe, it, expect, vi, beforeEach } from 'vitest';
import { render, screen, fireEvent, waitFor, act } from '@testing-library/react';
import { Tab11Cards } from '../Tab11Cards';
import { clearQueryCache } from '../../../data/queryCache';
import { PAGE_ANCHORS } from '../../../navigation/anchors';
import type { CardResponse } from '../../../api/card';

const list = vi.fn();

vi.mock('../../../api/card', () => ({ cardApi: { list: () => list() } }));
vi.mock('../../../components/wealth/BestCardSearch', () => ({ BestCardSearch: () => <p>best-card-view</p> }));
vi.mock('../../../components/wealth/PointsWalletPanel', () => ({ PointsWalletPanel: () => <p>points-view</p> }));
vi.mock('../../../components/wealth/CardYearReview', () => ({ CardYearReview: () => <p>review-view</p> }));
vi.mock('../../../components/wealth/CardTermsCatalog', () => ({ CardTermsCatalog: () => <p>terms-view</p> }));
vi.mock('../../../components/wealth/CreditCardSection', () => ({
  CreditCardSection: ({ parts, startAdding }: { parts: string[]; startAdding?: boolean }) =>
    <p>{`section:${parts.join(',')}${startAdding ? ':adding' : ''}`}</p>,
}));

const card: CardResponse = {
  id: 1, name: 'Regalia Gold', issuer: 'HDFC', network: 'Visa', lastFour: '4321', annualFee: 2500, pointValue: 0.15,
  pointsBalance: 1000, billingDay: 5, dueDay: 25, benefits: null, bestFor: null, rewardRates: {}, pointsCashValue: 150,
  currentDue: 12000, currentDueDate: null, creditLimit: 100000,
};

describe('Tab11Cards', () => {
  beforeEach(() => {
    clearQueryCache();
    sessionStorage.clear();
    list.mockReset();
  });

  it('shows one view at a time and switches with the view tabs', async () => {
    list.mockResolvedValue({ data: [card] });
    render(<Tab11Cards />);
    expect(screen.getByText('best-card-view')).toBeInTheDocument();
    expect(screen.queryByText('review-view')).not.toBeInTheDocument();

    await screen.findByText('Regalia Gold');
    fireEvent.click(screen.getByRole('tab', { name: /Yearly review/ }));
    expect(screen.getByText('review-view')).toBeInTheDocument();
    expect(screen.queryByText('best-card-view')).not.toBeInTheDocument();
    expect(screen.getByRole('tab', { name: /Yearly review/ })).toHaveAttribute('aria-selected', 'true');
  });

  it('opens the view a section link points at when its tab is focused', () => {
    list.mockResolvedValue({ data: [] });
    render(<Tab11Cards />);
    act(() => document.getElementById('cards-explore')!.focus());
    expect(screen.getByText('section:explore')).toBeInTheDocument();
  });

  it('gives every section anchor on the page an element to land on', () => {
    list.mockResolvedValue({ data: [] });
    render(<Tab11Cards />);
    for (const a of PAGE_ANCHORS[11]) expect(document.getElementById(a.id), a.id).not.toBeNull();
  });

  it('with no cards, the hero button opens My cards with the add form', async () => {
    list.mockResolvedValue({ data: [] });
    render(<Tab11Cards />);
    fireEvent.click(screen.getByRole('button', { name: /Add your first card/ }));
    await waitFor(() => expect(screen.getByText('section:cards,statements:adding')).toBeInTheDocument());
    expect(screen.getByRole('tab', { name: /My cards/ })).toHaveAttribute('aria-selected', 'true');
  });
});
