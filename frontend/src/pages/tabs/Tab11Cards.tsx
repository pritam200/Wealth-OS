import { CreditCard, Wallet, Coins, CalendarClock, Gauge, Receipt } from 'lucide-react';
import { CreditCardSection } from '../../components/wealth/CreditCardSection';
import { BestCardSearch } from '../../components/wealth/BestCardSearch';
import { PointsWalletPanel } from '../../components/wealth/PointsWalletPanel';
import { CardBreakEven } from '../../components/wealth/CardBreakEven';
import { cardApi } from '../../api/card';
import { useCachedQuery } from '../../data/useCachedQuery';
import type { CardResponse } from '../../api/card';
import { PageHeader } from '../../components/shared/PageHeader';
import { MetricCard } from '../../components/shared/MetricCard';
import { ProgressBar } from '../../components/shared/Progress';
import { daysUntil, relativeDay } from '../dashboard/dashboardData';
import { SectionNav } from '../../components/shared/SectionNav';
import { PAGE_ANCHORS } from '../../navigation/anchors';

const fmt = (n: number | null | undefined) =>
  n == null ? '—' : new Intl.NumberFormat('en-IN', { style: 'currency', currency: 'INR', maximumFractionDigits: 0 }).format(n);

// Basis for the fee break-even verdict. Stated in the UI rather than hidden, because the
// verdict depends entirely on it and per-card annual spend isn't tracked yet.
const ASSUMED_ANNUAL_SPEND = 300000;

/** One-glance summary of the cards on file: dues, utilisation, fees and reward value. */
function CardsOverview({ cards }: { cards: CardResponse[] }) {
  if (cards.length === 0) return null;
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
    <section aria-label="Cards overview" className="card-hero">
      <div className="flex items-center justify-between gap-3 flex-wrap mb-4">
        <div className="flex items-center gap-3 min-w-0">
          <span className="inline-flex items-center justify-center w-10 h-10 rounded-xl bg-white/20 ring-1 ring-white/30" aria-hidden>
            <CreditCard size={20} />
          </span>
          <div className="min-w-0">
            <p className="text-base font-bold leading-tight">Your cards at a glance</p>
            <p className="text-body-sm text-white/90 truncate">
              {cards.length} card{cards.length === 1 ? '' : 's'}{issuers.length > 0 && ` · ${issuers.slice(0, 3).join(', ')}`}
            </p>
          </div>
        </div>
        <div className="flex -space-x-3" aria-hidden>
          {cards.slice(0, 4).map((c, i) => (
            <span
              key={c.id}
              className="w-12 h-8 rounded-md ring-2 ring-white/40 shadow-md bg-gradient-to-br from-white/40 to-white/10 backdrop-blur-sm flex items-end justify-end p-1 text-[0.625rem] font-semibold num"
              style={{ zIndex: 10 - i }}
            >
              {c.lastFour ?? ''}
            </span>
          ))}
        </div>
      </div>
      <div className="grid grid-cols-[repeat(auto-fit,minmax(min(100%,12rem),1fr))] gap-3">
      <MetricCard label="Cards" Icon={CreditCard} tone="brand" sensitive={false} value={String(cards.length)} sub={issuers.slice(0, 3).join(', ')} />
      <MetricCard
        label="Outstanding due" Icon={CalendarClock} tone={nextDays !== null && nextDays <= 3 ? 'bear' : 'neutral'} value={fmt(due)}
        sub={next ? `${next.name} ${relativeDay(nextDays).toLowerCase()}` : 'Nothing due'}
      />
      <MetricCard
        label="Credit utilisation" Icon={Gauge} tone={util !== null && util > 30 ? 'neutral' : 'bull'} sensitive={false}
        value={util === null ? '—' : `${util}%`}
        sub={util === null ? 'Add credit limits to see this' : `${fmt(limitedDue)} of ${fmt(limit)}`}
        footer={util !== null ? <ProgressBar value={util} tone={util > 30 ? 'neutral' : 'bull'} label="Overall credit utilisation" height="sm" /> : undefined}
      />
      <MetricCard label="Annual fees" Icon={Receipt} tone="gold" value={fmt(fees)} sub="Across all cards" />
      <MetricCard label="Rewards worth" Icon={Coins} tone="bull" value={fmt(points)} sub="At current point values" />
      </div>
    </section>
  );
}

export function Tab11Cards() {
  const cards: CardResponse[] = useCachedQuery('/api/cards', () => cardApi.list().then(r => r.data)).data ?? [];

  return (
    <div className="space-y-4">
      <PageHeader art="cards" Icon={CreditCard} title="Cards &amp; Rewards" subtitle="Which card to use, what your points are worth, and whether each fee pays for itself" />

      <SectionNav items={PAGE_ANCHORS[11]} />

      <div id="cards-overview" className="scroll-mt-anchor empty:hidden">
        <CardsOverview cards={cards} />
      </div>

      {/* The decision first. */}
      <div id="cards-optimizer" className="scroll-mt-anchor">
        <BestCardSearch />
      </div>

      <div id="cards-rewards" className="scroll-mt-anchor grid grid-cols-1 lg:grid-cols-2 gap-4">
        <div className="space-y-4">
          <PointsWalletPanel />
        </div>

        {cards.length > 0 && (
          <div className="card card-accent tone-amber">
            <h3 className="section-title"><span className="icon-badge icon-badge-sm" aria-hidden><Wallet size={16} /></span> Fee Viability</h3>
            <p className="text-2xs text-gray-600 mb-3">
              Assuming <span className="font-mono tabular-nums text-gray-400">{fmt(ASSUMED_ANNUAL_SPEND)}</span> of
              annual spend on each card's best-earning category.
            </p>
            <div className="space-y-3">
              {cards.map(c => (
                <div key={c.id} className="tint-surface p-3">
                  <div className="text-xs text-ink font-semibold mb-2 truncate">{c.name}</div>
                  <CardBreakEven card={c} assumedAnnualSpend={ASSUMED_ANNUAL_SPEND} />
                </div>
              ))}
            </div>
          </div>
        )}
      </div>

      <div id="cards-mine" className="scroll-mt-anchor">
        <CreditCardSection showAdvisor={false} />
      </div>
    </div>
  );
}
