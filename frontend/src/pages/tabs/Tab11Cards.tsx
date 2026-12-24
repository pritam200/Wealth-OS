import { useState } from 'react';
import {
  CreditCard, Coins, CalendarClock, Gauge, Receipt, Wand2, Gift, CalendarCheck, ScrollText, Compass, Plus, ShieldCheck,
} from 'lucide-react';
import { CreditCardSection } from '../../components/wealth/CreditCardSection';
import type { CardSectionPart } from '../../components/wealth/CreditCardSection';
import { BestCardSearch } from '../../components/wealth/BestCardSearch';
import { PointsWalletPanel } from '../../components/wealth/PointsWalletPanel';
import { CardYearReview } from '../../components/wealth/CardYearReview';
import { CardTermsCatalog } from '../../components/wealth/CardTermsCatalog';
import { CardFace } from '../../components/wealth/CardFace';
import { cardApi } from '../../api/card';
import { useCachedQuery } from '../../data/useCachedQuery';
import type { CardResponse } from '../../api/card';
import { PageHeader } from '../../components/shared/PageHeader';
import { MetricCard } from '../../components/shared/MetricCard';
import { ProgressBar } from '../../components/shared/Progress';
import { Tabs } from '../../components/shared/Tabs';
import type { TabItem } from '../../components/shared/Tabs';
import { EmptyState } from '../../components/shared/EmptyState';
import { useMaskedText } from '../../hooks/useMasked';
import { daysUntil, relativeDay } from '../dashboard/dashboardData';

const fmt = (n: number | null | undefined) =>
  n == null ? '—' : new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR', maximumFractionDigits: 0 }).format(n);

type View = 'use' | 'points' | 'review' | 'terms' | 'mine' | 'explore';

/** Anchor ids match PAGE_ANCHORS[11], so palette links land on (and open) the right view. */
const VIEWS: readonly TabItem<View>[] = [
  { id: 'use', label: 'Best card', hint: 'Which card to pay with', Icon: Wand2, anchorId: 'cards-optimizer' },
  { id: 'points', label: 'Points', hint: 'What they are worth, how to redeem', Icon: Gift, anchorId: 'cards-points' },
  { id: 'review', label: 'Yearly review', hint: 'Keep, downgrade or cancel', Icon: CalendarCheck, anchorId: 'cards-review' },
  { id: 'terms', label: 'Card terms', hint: 'Perks, fees and what changed', Icon: ScrollText, anchorId: 'cards-terms' },
  { id: 'mine', label: 'My cards', hint: 'Cards, bills and statements', Icon: CreditCard, anchorId: 'cards-mine' },
  { id: 'explore', label: 'Explore', hint: 'Which card to get next', Icon: Compass, anchorId: 'cards-explore' },
];
const STORAGE_KEY = 'cards.view';

function initialView(): View {
  try {
    const saved = sessionStorage.getItem(STORAGE_KEY);
    if (VIEWS.some(v => v.id === saved)) return saved as View;
  } catch { /* storage blocked: fall back to the default view */ }
  return 'use';
}

/** One card in the hero: its face, then what is due and how much of the limit is used. */
function WalletCard({ card }: { card: CardResponse }) {
  const maskText = useMaskedText();
  const days = card.currentDue && card.currentDueDate ? daysUntil(card.currentDueDate) : null;
  const util = card.creditLimit && card.currentDue != null ? Math.round((card.currentDue / card.creditLimit) * 100) : null;
  return (
    <li className="shrink-0 w-[15.5rem] snap-start space-y-2">
      <CardFace name={card.name} issuer={card.issuer} network={card.network} lastFour={card.lastFour} />
      <div className="glass-tile rounded-lg border px-3 py-2 text-xs space-y-1.5">
        <div className="flex items-center justify-between gap-2">
          <span className="flex items-center gap-1.5 text-white/90">
            <CalendarClock size={16} aria-hidden />
            {card.currentDue ? relativeDay(days) : 'Nothing due'}
          </span>
          {card.currentDue ? <span className="num font-semibold">{maskText(fmt(card.currentDue))}</span> : null}
        </div>
        {util !== null && (
          <ProgressBar value={Math.min(util, 100)} tone={util > 30 ? 'neutral' : 'bull'} height="sm"
            label={`${card.name} uses ${util}% of its limit`} />
        )}
      </div>
    </li>
  );
}

/** One-glance summary: every card as a card, then dues, utilisation, fees and reward value. */
function CardsHero({ cards, onAdd }: { cards: CardResponse[]; onAdd: () => void }) {
  const maskText = useMaskedText();
  if (cards.length === 0) {
    return (
      <section aria-label="Cards overview" className="card-hero">
        <div className="flex flex-col md:flex-row items-center gap-6">
          <div className="flex-1 min-w-0 space-y-3 text-center md:text-left">
            <p className="text-lg font-bold leading-tight">Put every card to work</p>
            <p className="text-body-sm text-white/90 max-w-prose">
              Add your credit cards to see which one pays most for each purchase, what your points are worth,
              and whether each annual fee pays for itself.
            </p>
            <ul className="flex flex-wrap justify-center md:justify-start gap-2 text-xs">
              {[[Wand2, 'Best card per purchase'], [Gift, 'Points value'], [ShieldCheck, 'Terms checked against bank documents']].map(([Icon, label]) => {
                const I = Icon as typeof Wand2;
                return <li key={label as string} className="glass-tile rounded-full border px-2.5 py-1 flex items-center gap-1.5"><I size={16} aria-hidden />{label as string}</li>;
              })}
            </ul>
            <button type="button" onClick={onAdd} style={{ color: 'rgb(var(--sec-from))' }}
              className="inline-flex items-center gap-1.5 rounded-lg bg-white px-3.5 min-h-[2.5rem] text-sm font-semibold shadow-md hover:bg-white/90">
              <Plus size={16} aria-hidden /> Add your first card
            </button>
          </div>
          <div className="relative w-64 h-44 shrink-0" aria-hidden>
            <div className="absolute inset-x-6 top-0 rotate-[-8deg] opacity-70">
              <CardFace name="Everyday RuPay" issuer="" network="RuPay" lastFour={null} />
            </div>
            <div className="absolute inset-x-0 top-8 rotate-[4deg]">
              <CardFace name="Travel Signature" issuer="" network="Visa" lastFour={null} />
            </div>
          </div>
        </div>
      </section>
    );
  }

  const due = cards.reduce((s, c) => s + (c.currentDue ?? 0), 0);
  const limit = cards.reduce((s, c) => s + (c.creditLimit ?? 0), 0);
  const limitedDue = cards.filter(c => c.creditLimit).reduce((s, c) => s + (c.currentDue ?? 0), 0);
  const util = limit > 0 ? Math.round((limitedDue / limit) * 100) : null;
  const fees = cards.reduce((s, c) => s + (c.annualFee ?? 0), 0);
  const points = cards.reduce((s, c) => s + (c.pointsCashValue ?? 0), 0);
  const next = cards
    .filter(c => (c.currentDue ?? 0) > 0 && c.currentDueDate)
    .sort((a, b) => (a.currentDueDate as string).localeCompare(b.currentDueDate as string))[0];
  const nextDays = next ? daysUntil(next.currentDueDate) : null;
  const issuers = [...new Set(cards.map(c => c.issuer).filter(Boolean))];

  return (
    <section aria-label="Cards overview" className="card-hero space-y-4">
      <div className="flex items-center justify-between gap-3 flex-wrap">
        <div className="flex items-center gap-3 min-w-0">
          <span className="inline-flex items-center justify-center w-10 h-10 rounded-xl bg-white/20 ring-1 ring-white/30" aria-hidden>
            <CreditCard size={20} />
          </span>
          <div className="min-w-0">
            <p className="text-base font-bold leading-tight">Your wallet</p>
            <p className="text-body-sm text-white/90 truncate">
              {cards.length} card{cards.length === 1 ? '' : 's'}{issuers.length > 0 && ` · ${issuers.slice(0, 3).join(', ')}`}
            </p>
          </div>
        </div>
        <button type="button" onClick={onAdd} className="btn-icon" aria-label="Add a card" title="Add a card">
          <Plus size={20} />
        </button>
      </div>

      <ul aria-label="Your cards" className="flex gap-4 overflow-x-auto snap-x snap-mandatory pb-1 -mx-1 px-1 scrollbar-none">
        {cards.map(c => <WalletCard key={c.id} card={c} />)}
      </ul>

      <div className="grid grid-cols-[repeat(auto-fit,minmax(min(100%,9.5rem),1fr))] gap-2 sm:gap-3">
        <MetricCard
          label="Outstanding due" Icon={CalendarClock} tone={nextDays !== null && nextDays <= 3 ? 'bear' : 'neutral'} value={fmt(due)}
          sub={next ? `${next.name} ${relativeDay(nextDays).toLowerCase()}` : 'Nothing due'}
        />
        <MetricCard
          label="Credit utilisation" Icon={Gauge} tone={util !== null && util > 30 ? 'neutral' : 'bull'} sensitive={false}
          value={util === null ? '—' : `${util}%`}
          sub={util === null ? 'Add credit limits to see this' : `${maskText(fmt(limitedDue))} of ${maskText(fmt(limit))}`}
          footer={util !== null ? <ProgressBar value={util} tone={util > 30 ? 'neutral' : 'bull'} label="Overall credit utilisation" height="sm" /> : undefined}
        />
        <MetricCard label="Annual fees" Icon={Receipt} tone="gold" value={fmt(fees)} sub="Before GST, across all cards" />
        <MetricCard label="Rewards worth" Icon={Coins} tone="bull" value={fmt(points)} sub="At current point values" />
      </div>
    </section>
  );
}

function NeedsCards({ onAdd, what }: { onAdd: () => void; what: string }) {
  return (
    <EmptyState variant="card" illustration="cards" title="Add a card first"
      description={`Add a card to see its ${what}.`}
      action={<button type="button" onClick={onAdd} className="btn-primary btn-sm inline-flex items-center gap-1"><Plus size={16} /> Add a card</button>} />
  );
}

export function Tab11Cards() {
  const query = useCachedQuery('/api/cards', () => cardApi.list().then(r => r.data));
  const cards: CardResponse[] = query.data ?? [];
  const [view, setViewState] = useState<View>(initialView);
  const [adding, setAdding] = useState(false);

  const setView = (v: View) => {
    setViewState(v);
    setAdding(false);
    try { sessionStorage.setItem(STORAGE_KEY, v); } catch { /* not persisted; the view still switches */ }
  };
  const startAdding = () => { setView('mine'); setAdding(true); };
  const current = VIEWS.find(v => v.id === view) ?? VIEWS[0];
  const parts: Partial<Record<View, readonly CardSectionPart[]>> = {
    mine: ['cards', 'statements'], explore: ['explore'], points: ['rewards'],
  };

  return (
    <div className="space-y-4">
      <PageHeader art="cards" Icon={CreditCard} title="Cards &amp; Rewards" subtitle="Which card to use, what your points are worth, and whether each fee pays for itself" />

      <div id="cards-overview" className="scroll-mt-anchor">
        <CardsHero cards={cards} onAdd={startAdding} />
      </div>

      <Tabs variant="tiles" ariaLabel="Cards views" items={VIEWS} value={view} onChange={setView} idPrefix="cards-view" />

      <div role="tabpanel" id="cards-view-panel" aria-labelledby={current.anchorId} className="animate-fade-in">
        {view === 'use' && <BestCardSearch />}

        {view === 'points' && (
          <div className="grid grid-cols-1 lg:grid-cols-2 gap-4 items-start">
            <PointsWalletPanel />
            <CreditCardSection parts={parts.points} onCardsChanged={query.reload} />
          </div>
        )}

        {view === 'review' && (cards.length > 0 ? <CardYearReview /> : <NeedsCards onAdd={startAdding} what="yearly review: keep, downgrade or cancel" />)}

        {view === 'terms' && (cards.length > 0 ? <CardTermsCatalog cards={cards} /> : <NeedsCards onAdd={startAdding} what="perks, fees and milestones, checked against bank documents" />)}

        {(view === 'mine' || view === 'explore') && (
          <CreditCardSection key={`${view}-${adding}`} parts={parts[view]} startAdding={adding} onCardsChanged={query.reload} />
        )}
      </div>
    </div>
  );
}
